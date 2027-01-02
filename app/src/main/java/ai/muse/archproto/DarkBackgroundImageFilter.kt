package ai.muse.archproto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 標準の暗色化（`ALGORITHMIC_DARKENING` / `FORCE_DARK`）で取りこぼされる白い背景画像を
 * 判定・暗色化するための純粋 Kotlin ロジックと JS スニペット生成（JVM 単体テスト可能）。
 */
internal object DarkBackgroundImageClassifier {

    sealed class Decision {
        data object Keep : Decision()
        data object Remove : Decision()
        data class DarkenedPixels(val width: Int, val height: Int, val pixels: IntArray) : Decision()
    }

    const val MAX_URLS_PER_PAGE = 8
    const val MAX_IMAGE_BYTES = 256 * 1024
    const val MAX_DATA_URI_BYTES = 48 * 1024
    const val MAX_IMAGE_DIM = 2048
    const val MAX_DECODE_PIXELS = 1_048_576L
    const val MAX_REENCODE_PIXELS = 262_144L
    /** Blink のアイコン分類器が暗色画像を再反転し得るサイズ上限。 */
    const val BLINK_ICON_MAX_PX = 100

    private const val MAX_SAMPLE_PIXELS = 16_384
    /** 標準暗色化の白背景変換先 `#121212`（18/255）。 */
    private const val DARK_BG_LUM = 18f / 255f
    private const val MAX_INVERTED_LUM = 0.78f
    private const val CHROMA_KEEP_RATIO = 0.7f

    /**
     * 画像が「白い／非常に明るい、色数や彩度の低い背景画像」かどうかを判定する。
     * 写真・鮮やかなイラスト・ほぼ透過の装飾・既に暗い画像は false を返す。
     */
    fun classify(pixels: IntArray, width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return false
        val total = pixels.size
        val step = max(1, total / MAX_SAMPLE_PIXELS)
        var sampled = 0
        var opaque = 0
        var bright = 0
        var veryBrightNeutral = 0
        var highChroma = 0
        var sumLum = 0L
        val colorBuckets = HashSet<Int>(32)

        var idx = 0
        while (idx < total) {
            val argb = pixels[idx]
            sampled++
            val a = (argb ushr 24) and 0xFF
            if (a >= 128) {
                opaque++
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val lum = (299 * r + 587 * g + 114 * b) / 1000
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                sumLum += lum
                if (lum >= 200) bright++
                if (lum >= 210 && chroma <= 35) veryBrightNeutral++
                if (chroma >= 60) highChroma++
                if (colorBuckets.size <= 32) {
                    val bucket = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)
                    colorBuckets.add(bucket)
                }
            }
            idx += step
        }

        if (sampled == 0 || opaque == 0) return false
        val opaqueRatio = opaque.toFloat() / sampled
        if (opaqueRatio < 0.50f) return false

        val brightRatio = bright.toFloat() / opaque
        val meanLum = sumLum.toFloat() / opaque
        val highChromaRatio = highChroma.toFloat() / opaque
        val veryBrightNeutralRatio = veryBrightNeutral.toFloat() / opaque

        return brightRatio >= 0.72f &&
            meanLum >= 205f &&
            highChromaRatio <= 0.12f &&
            (veryBrightNeutralRatio >= 0.65f || colorBuckets.size <= 16)
    }

    /**
     * 1 画素をダークモード向けに暗色化する。
     * 純白 `#FFFFFF` は `#121212` に写り、灰色の枠線や区切り線は背景から視認できる明るさを保つ。
     */
    fun darkenPixel(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        if (a == 0) return 0
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val lum = (299 * r + 587 * g + 114 * b) / 255_000f
        val targetLum = DARK_BG_LUM + (1f - lum) * (MAX_INVERTED_LUM - DARK_BG_LUM)
        val dr = r / 255f - lum
        val dg = g / 255f - lum
        val db = b / 255f - lum
        val nr = ((targetLum + dr * CHROMA_KEEP_RATIO).coerceIn(0f, 1f) * 255f).roundToInt()
        val ng = ((targetLum + dg * CHROMA_KEEP_RATIO).coerceIn(0f, 1f) * 255f).roundToInt()
        val nb = ((targetLum + db * CHROMA_KEEP_RATIO).coerceIn(0f, 1f) * 255f).roundToInt()
        return (a shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    /**
     * 画素配列から最終処置を決める。
     * [downsampled] の場合や解像度が大きすぎる・小さすぎる（Blink のアイコン再反転域）場合は
     * 画像差し替えではなく背景画像の除去にフォールバックする。
     */
    fun decide(
        pixels: IntArray,
        width: Int,
        height: Int,
        downsampled: Boolean = false
    ): Decision {
        if (!classify(pixels, width, height)) return Decision.Keep
        if (downsampled ||
            max(width, height) <= BLINK_ICON_MAX_PX ||
            width.toLong() * height > MAX_REENCODE_PIXELS
        ) {
            return Decision.Remove
        }
        val out = IntArray(pixels.size) { darkenPixel(pixels[it]) }
        return Decision.DarkenedPixels(width, height, out)
    }

    /** `data:image/...;base64,...` をバイト列へ復号する。対象外・上限超過時は null。 */
    fun decodeDataImageUri(url: String, maxBytes: Int = MAX_IMAGE_BYTES): ByteArray? {
        if (!url.startsWith("data:image/", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val header = url.substring(0, comma).lowercase()
        if (!header.endsWith(";base64")) return null
        val mime = header.removePrefix("data:").removeSuffix(";base64").trim()
        if (mime !in ALLOWED_DATA_MIMES) return null
        val payload = url.substring(comma + 1).trim()
        // Base64 は元の約 4/3 倍。復号前に上限を大まかに弾く。
        if (payload.isEmpty() || payload.length > (maxBytes / 3 + 2) * 4) return null
        return try {
            val decoded = Base64.getMimeDecoder().decode(payload)
            if (decoded.size <= maxBytes) decoded else null
        } catch (_: Exception) {
            null
        }
    }

    private val ALLOWED_DATA_MIMES = setOf("image/png", "image/gif", "image/jpeg", "image/jpg", "image/webp")

    /** `evaluateJavascript` の戻り値（JSON 文字列化された URL 配列）を安全に展開する。 */
    fun parseScanResult(rawEvalResult: String?): List<String> {
        if (rawEvalResult.isNullOrBlank() || rawEvalResult == "null") return emptyList()
        val unquoted = try {
            val trimmed = rawEvalResult.trim()
            if (trimmed.startsWith("\"")) {
                JSONTokener(trimmed).nextValue() as? String ?: return emptyList()
            } else {
                trimmed
            }
        } catch (_: Exception) {
            return emptyList()
        }
        if (unquoted.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(unquoted)
            val result = ArrayList<String>(min(arr.length(), MAX_URLS_PER_PAGE))
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val url = arr.optString(i, "").trim()
                if (url.isEmpty() || url in seen) continue
                if (!url.startsWith("https://", ignoreCase = true) &&
                    !url.startsWith("data:image/", ignoreCase = true)
                ) {
                    continue
                }
                seen.add(url)
                result.add(url)
                if (result.size >= MAX_URLS_PER_PAGE) break
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * ダークモード中に「白い背景画像が残りやすい広い要素」を抽出し、候補 URL 配列を JSON で返す。
     * ネイティブダーク対応サイト（`color-scheme: dark` や暗いルート背景）では空配列を返す。
     */
    fun scanJs(generation: Int): String = """
        (function() {
          try {
            var metas = document.querySelectorAll('meta[name="color-scheme" i]');
            for (var m = 0; m < metas.length; m++) {
              if (/\bdark\b/i.test(metas[m].getAttribute('content') || '')) return '[]';
            }
            var root = document.documentElement;
            if (!root) return '[]';
            var rootCs = getComputedStyle(root);
            if (/\bdark\b/i.test(rootCs.colorScheme || '')) return '[]';
            function isDarkPlainBg(el) {
              if (!el) return false;
              var cs = getComputedStyle(el);
              if (cs.backgroundImage && cs.backgroundImage !== 'none') return false;
              var match = (cs.backgroundColor || '').match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([0-9.]+))?\s*\)/);
              if (!match) return false;
              if (match[4] !== undefined && parseFloat(match[4]) < 0.8) return false;
              return (+match[1] * 299 + +match[2] * 587 + +match[3] * 114) / 1000 < 90;
            }
            if (isDarkPlainBg(document.body) || isDarkPlainBg(root)) return '[]';

            var state = window.__archDarkBgState || (window.__archDarkBgState = { nextId: 0, rules: {}, pending: null });
            var items = [];
            var urls = [];
            var seen = Object.create(null);
            var skipTags = {
              SCRIPT: 1, STYLE: 1, LINK: 1, META: 1, NOSCRIPT: 1, IMG: 1, SVG: 1, PATH: 1,
              VIDEO: 1, AUDIO: 1, CANVAS: 1, IFRAME: 1, BR: 1, HR: 1, INPUT: 1, TEXTAREA: 1,
              SELECT: 1, OPTION: 1, SOURCE: 1, TRACK: 1, HEAD: 1, TITLE: 1
            };
            var urlRe = /url\(\s*(?:"([^"]+)"|'([^']+)'|([^)"'\s]+))\s*\)/gi;

            function inspect(el, isRootLike) {
              if (!el || el.nodeType !== 1) return;
              if (el.hasAttribute('data-arch-dark-bg')) return;
              if (!isRootLike) {
                if (skipTags[el.tagName]) return;
                var rect = el.getBoundingClientRect();
                if (rect.width < 160 || rect.height < 80 || rect.width * rect.height < 24000) return;
              }
              var cs = getComputedStyle(el);
              var bgImg = cs.backgroundImage;
              if (!bgImg || bgImg === 'none' || bgImg.indexOf('url(') === -1) return;
              var rep = (cs.backgroundRepeat || '').toLowerCase();
              var isRepeat = /(^|[,\s])(repeat|repeat-x|repeat-y|space|round)($|[,\s])/.test(rep);
              if (!isRootLike) {
                var textLen = (el.textContent || '').trim().length;
                if (isRepeat) {
                  if (textLen < 16) return;
                } else {
                  var r = el.getBoundingClientRect();
                  if (r.width < 260 || r.height < 180 || textLen < 60) return;
                }
              }
              var matched = [];
              urlRe.lastIndex = 0;
              var hit;
              while ((hit = urlRe.exec(bgImg)) !== null) {
                var u = (hit[1] || hit[2] || hit[3] || '').trim();
                if (!u) continue;
                if (!/^https:\/\//i.test(u) && !/^data:image\//i.test(u)) continue;
                matched.push(u);
                if (!seen[u] && urls.length < $MAX_URLS_PER_PAGE) {
                  seen[u] = true;
                  urls.push(u);
                }
              }
              if (matched.length > 0) {
                items.push({ el: el, bgImg: bgImg });
              }
            }

            inspect(root, true);
            if (document.body) {
              inspect(document.body, true);
              var all = document.body.getElementsByTagName('*');
              for (var i = 0; i < all.length; i++) {
                inspect(all[i], false);
              }
            }
            state.pending = { gen: $generation, items: items };
            return JSON.stringify(urls);
          } catch (e) {
            return '[]';
          }
        })();
    """.trimIndent()

    /**
     * ネイティブ側で生成した差し替えマップ（`元URL -> "data:image/png;base64,..."` または除去用の `""`）を
     * 専用 `<style id="__arch_dark_bg_fix">` で適用する。元要素の inline style は汚さない。
     */
    fun applyJs(generation: Int, replacements: Map<String, String>): String {
        val json = JSONObject()
        for ((k, v) in replacements) {
            json.put(k, v)
        }
        return """
            (function() {
              try {
                var state = window.__archDarkBgState;
                if (!state || !state.pending || state.pending.gen !== $generation) return;
                var map = $json;
                var urlRe = /url\(\s*(?:"([^"]+)"|'([^']+)'|([^)"'\s]+))\s*\)/i;
                function splitLayers(str) {
                  var out = [];
                  var cur = '';
                  var depth = 0;
                  var quote = '';
                  for (var i = 0; i < str.length; i++) {
                    var ch = str[i];
                    if (quote) {
                      cur += ch;
                      if (ch === '\\' && i + 1 < str.length) { cur += str[++i]; continue; }
                      if (ch === quote) quote = '';
                      continue;
                    }
                    if (ch === '"' || ch === "'") { quote = ch; cur += ch; continue; }
                    if (ch === '(') { depth++; cur += ch; continue; }
                    if (ch === ')' && depth > 0) { depth--; cur += ch; continue; }
                    if (ch === ',' && depth === 0) { out.push(cur.trim()); cur = ''; continue; }
                    cur += ch;
                  }
                  if (cur.trim()) out.push(cur.trim());
                  return out;
                }
                function rewriteBg(bg) {
                  var layers = splitLayers(bg);
                  var changed = false;
                  var next = [];
                  for (var i = 0; i < layers.length; i++) {
                    var layer = layers[i];
                    var m = urlRe.exec(layer);
                    if (m) {
                      var u = (m[1] || m[2] || m[3] || '').trim();
                      if (Object.prototype.hasOwnProperty.call(map, u)) {
                        changed = true;
                        var rep = map[u];
                        if (rep) {
                          next.push(layer.replace(urlRe, 'url("' + rep + '")'));
                        }
                        continue;
                      }
                    }
                    next.push(layer);
                  }
                  if (!changed) return null;
                  return next.length > 0 ? next.join(', ') : 'none';
                }
                var items = state.pending.items;
                var updated = false;
                for (var i = 0; i < items.length; i++) {
                  var el = items[i].el;
                  if (!el || !el.isConnected) continue;
                  var rewritten = rewriteBg(items[i].bgImg);
                  if (rewritten === null) continue;
                  var id = el.getAttribute('data-arch-dark-bg');
                  if (!id) {
                    id = String(state.nextId++);
                    el.setAttribute('data-arch-dark-bg', id);
                  }
                  state.rules[id] = '[data-arch-dark-bg="' + id + '"] { background-image: ' + rewritten + ' !important; }';
                  updated = true;
                }
                if (!updated) return;
                var style = document.getElementById('__arch_dark_bg_fix');
                if (!style) {
                  style = document.createElement('style');
                  style.id = '__arch_dark_bg_fix';
                  (document.head || document.documentElement).appendChild(style);
                }
                var css = [];
                for (var key in state.rules) {
                  if (Object.prototype.hasOwnProperty.call(state.rules, key)) css.push(state.rules[key]);
                }
                style.textContent = css.join('\n');
              } catch (e) {}
            })();
        """.trimIndent()
    }

    /** 適用済みの暗色化スタイルと属性を即座に取り除き、元の表示へ戻す。 */
    fun clearJs(): String = """
        (function() {
          try {
            var style = document.getElementById('__arch_dark_bg_fix');
            if (style && style.parentNode) style.parentNode.removeChild(style);
            var nodes = document.querySelectorAll('[data-arch-dark-bg]');
            for (var i = 0; i < nodes.length; i++) nodes[i].removeAttribute('data-arch-dark-bg');
            delete window.__archDarkBgState;
          } catch (e) {}
        })();
    """.trimIndent()
}

/**
 * WebView ごとの背景画像スキャン・ネイティブ輝度判定・暗色化 PNG 生成を統括する。
 * 候補が見つからない通常のサイトではバックグラウンド通信や画像デコードを一切行わない。
 */
internal class DarkBackgroundImageController(
    private val isWebViewAlive: (WebView) -> Boolean
) {
    private sealed class CachedAction {
        data object Keep : CachedAction()
        data object Remove : CachedAction()
        data class Replace(val dataUri: String) : CachedAction()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val threadSeq = AtomicInteger(1)
    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "arch-dark-bg-${threadSeq.getAndIncrement()}").apply { isDaemon = true }
    }
    private val cacheLock = Any()
    private val urlCache = object : LinkedHashMap<String, CachedAction>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAction>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val generations = IdentityHashMap<WebView, Int>()
    private val pendingFollowUps = IdentityHashMap<WebView, Runnable>()

    fun scheduleApply(wv: WebView, withFollowUp: Boolean = true) {
        val arch = wv as? ArchWebView ?: return
        if (arch.pageLook?.darkens != true || !arch.isDarkeningSupported) return
        cancelFollowUp(wv)
        val gen = bumpGeneration(wv)
        runScan(wv, gen)
        if (withFollowUp) {
            val followUp = Runnable {
                pendingFollowUps.remove(wv)
                if (!isWebViewAlive(wv)) return@Runnable
                if (generations[wv] != gen) return@Runnable
                if ((wv as? ArchWebView)?.pageLook?.darkens != true) return@Runnable
                runScan(wv, gen)
            }
            pendingFollowUps[wv] = followUp
            mainHandler.postDelayed(followUp, FOLLOW_UP_DELAY_MS)
        }
    }

    fun clear(wv: WebView) {
        cancelFollowUp(wv)
        bumpGeneration(wv)
        try {
            wv.evaluateJavascript(DarkBackgroundImageClassifier.clearJs(), null)
        } catch (_: Exception) {
        }
    }

    fun onPageStarted(wv: WebView) {
        cancelFollowUp(wv)
        bumpGeneration(wv)
    }

    fun onWebViewDisposed(wv: WebView) {
        cancelFollowUp(wv)
        generations.remove(wv)
    }

    fun shutdown() {
        for (r in pendingFollowUps.values) mainHandler.removeCallbacks(r)
        pendingFollowUps.clear()
        generations.clear()
        executor.shutdownNow()
    }

    private fun cancelFollowUp(wv: WebView) {
        pendingFollowUps.remove(wv)?.let(mainHandler::removeCallbacks)
    }

    private fun bumpGeneration(wv: WebView): Int {
        val next = (generations[wv] ?: 0) + 1
        generations[wv] = next
        return next
    }

    private fun runScan(wv: WebView, gen: Int) {
        try {
            wv.evaluateJavascript(DarkBackgroundImageClassifier.scanJs(gen)) { raw ->
                if (!isWebViewAlive(wv) || generations[wv] != gen) return@evaluateJavascript
                if ((wv as? ArchWebView)?.pageLook?.darkens != true) return@evaluateJavascript
                val urls = DarkBackgroundImageClassifier.parseScanResult(raw)
                if (urls.isEmpty()) return@evaluateJavascript
                resolveAndApply(wv, gen, urls)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveAndApply(wv: WebView, gen: Int, urls: List<String>) {
        // すべてキャッシュ済みならスレッドを跨がず即座に反映する。
        val immediate = LinkedHashMap<String, CachedAction>(urls.size)
        var allCached = true
        synchronized(cacheLock) {
            for (url in urls) {
                val cached = urlCache[url]
                if (cached != null) immediate[url] = cached else allCached = false
            }
        }
        if (allCached) {
            applyResolved(wv, gen, immediate)
            return
        }
        try {
            executor.execute {
                val resolved = LinkedHashMap<String, CachedAction>(urls.size)
                for (url in urls) {
                    resolved[url] = resolveUrl(url)
                }
                mainHandler.post {
                    if (!isWebViewAlive(wv) || generations[wv] != gen) return@post
                    if ((wv as? ArchWebView)?.pageLook?.darkens != true) return@post
                    applyResolved(wv, gen, resolved)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun applyResolved(wv: WebView, gen: Int, resolved: Map<String, CachedAction>) {
        val replacements = LinkedHashMap<String, String>()
        for ((url, action) in resolved) {
            when (action) {
                CachedAction.Keep -> Unit
                CachedAction.Remove -> replacements[url] = ""
                is CachedAction.Replace -> replacements[url] = action.dataUri
            }
        }
        if (replacements.isEmpty()) return
        try {
            wv.evaluateJavascript(DarkBackgroundImageClassifier.applyJs(gen, replacements), null)
        } catch (_: Exception) {
        }
    }

    private fun resolveUrl(url: String): CachedAction {
        synchronized(cacheLock) {
            urlCache[url]?.let { return it }
        }
        val bytes = when {
            url.startsWith("data:image/", ignoreCase = true) ->
                DarkBackgroundImageClassifier.decodeDataImageUri(url, DarkBackgroundImageClassifier.MAX_IMAGE_BYTES)
            url.startsWith("https://", ignoreCase = true) ->
                SafeHttpClient.getBytes(
                    urlString = url,
                    maxBytes = DarkBackgroundImageClassifier.MAX_IMAGE_BYTES,
                    connectTimeoutMs = 3_000,
                    readTimeoutMs = 3_000
                )
            else -> null
        }
        val action = if (bytes == null) CachedAction.Keep else decodeAndDecide(bytes)
        synchronized(cacheLock) {
            urlCache[url] = action
        }
        return action
    }

    private fun decodeAndDecide(bytes: ByteArray): CachedAction {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0 ||
            rawW > DarkBackgroundImageClassifier.MAX_IMAGE_DIM ||
            rawH > DarkBackgroundImageClassifier.MAX_IMAGE_DIM
        ) {
            return CachedAction.Keep
        }
        var sampleSize = 1
        while ((rawW / sampleSize).toLong() * (rawH / sampleSize) > DarkBackgroundImageClassifier.MAX_DECODE_PIXELS) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return CachedAction.Keep
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        try {
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            bitmap.recycle()
        }
        return when (val decision = DarkBackgroundImageClassifier.decide(pixels, w, h, downsampled = sampleSize > 1)) {
            DarkBackgroundImageClassifier.Decision.Keep -> CachedAction.Keep
            DarkBackgroundImageClassifier.Decision.Remove -> CachedAction.Remove
            is DarkBackgroundImageClassifier.Decision.DarkenedPixels -> encodeDarkenedPng(decision)
        }
    }

    private fun encodeDarkenedPng(decision: DarkBackgroundImageClassifier.Decision.DarkenedPixels): CachedAction {
        val outBitmap = Bitmap.createBitmap(decision.pixels, decision.width, decision.height, Bitmap.Config.ARGB_8888)
        val baos = ByteArrayOutputStream()
        val ok = try {
            outBitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        } finally {
            outBitmap.recycle()
        }
        if (!ok || baos.size() == 0 || baos.size() > DarkBackgroundImageClassifier.MAX_DATA_URI_BYTES) {
            return CachedAction.Remove
        }
        val b64 = Base64.getEncoder().encodeToString(baos.toByteArray())
        return CachedAction.Replace("data:image/png;base64,$b64")
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 64
        const val FOLLOW_UP_DELAY_MS = 450L
    }
}
