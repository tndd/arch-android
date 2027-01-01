package ai.muse.archproto

import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * 依存ゼロの軽量 Dark Reader 風ダークモードエンジン（API 26〜34 全対応・JVM単体テスト可能）。
 *
 * - `document-start` で注入し、読み込み開始前の白フラッシュを抑止する。
 * - 既にダーク配色（`color-scheme: dark` または低輝度背景）のサイトは自動検知して
 *   二重反転を避ける。
 * - ライト専用サイトは目に優しいコントラストに暗色化しつつ、写真・動画・canvas・
 *   iframe・`background-image` 画像を再反転で保護する。
 * - `window.__archDarkModeApply(enabled)` によりリロードなしで即時 ON/OFF 切替が可能。
 */
internal object WebDarkModeEngine {

    // `<html>` にかけるフィルタ。システムバーの色も [filteredColor] で同じ変換をする。
    private const val INVERT = 0.92f
    private const val BRIGHTNESS = 0.98f
    private const val CONTRAST = 0.96f

    /**
     * ページ上の色 [argb] が、暗色化フィルタを通して画面に出る色を返す。
     * `getComputedStyle` はフィルタ前の色を返すため、バーの色にはこの変換が要る。
     */
    fun filteredColor(argb: Int): Int {
        fun invert(channel: Int): Float = INVERT + (channel / 255f) * (1f - 2f * INVERT)
        val r = invert((argb ushr 16) and 0xFF)
        val g = invert((argb ushr 8) and 0xFF)
        val b = invert(argb and 0xFF)
        fun finish(channel: Float): Int {
            val lit = channel.coerceIn(0f, 1f) * BRIGHTNESS
            return ((lit * CONTRAST + 0.5f * (1f - CONTRAST)).coerceIn(0f, 1f) * 255f).roundToInt()
        }
        // hue-rotate(180deg) の行列（CSS Filter Effects の定義）。
        val red = finish(-0.574f * r + 1.430f * g + 0.144f * b)
        val green = finish(0.426f * r + 0.430f * g + 0.144f * b)
        val blue = finish(0.426f * r + 1.430f * g - 0.856f * b)
        return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
    }

    internal fun serializeOverridesJson(domainOverrides: Map<String, Boolean>): String {
        val obj = JSONObject()
        for ((domain, enabled) in domainOverrides) {
            obj.put(domain, enabled)
        }
        return obj.toString()
    }

    /**
     * `WebViewCompat.addDocumentStartJavaScript` 用スクリプト。
     * 全体設定 [defaultEnabled] とドメイン別上書き [domainOverrides] を埋め込み、
     * ページ読み込み開始時にホスト名から有効/無効を判定して即座に適用する。
     */
    fun buildDocumentStartScript(
        defaultEnabled: Boolean,
        domainOverrides: Map<String, Boolean>
    ): String {
        val overridesJson = serializeOverridesJson(domainOverrides)
        return buildCoreScript(
            initialEnabledExpr = """
                (function() {
                  var ov = $overridesJson;
                  var host = (location && location.hostname ? location.hostname : '').toLowerCase().replace(/^www\./, '');
                  if (host && Object.prototype.hasOwnProperty.call(ov, host)) return !!ov[host];
                  return $defaultEnabled;
                })()
            """.trimIndent()
        )
    }

    /** 開いているページに対してリロード不要で即時 ON/OFF を切り替えるスクリプト。 */
    fun buildApplyJs(enabled: Boolean): String = """
        (function() {
          if (typeof window.__archDarkModeApply === 'function') {
            window.__archDarkModeApply($enabled);
            return;
          }
          ${buildCoreScript(enabled.toString())}
        })();
    """.trimIndent()

    private fun buildCoreScript(initialEnabledExpr: String): String = """
        (function() {
          if (window !== window.top) return;
          var BOOT_ID = 'arch-dark-boot-style';
          var STYLE_ID = 'arch-dark-reader-style';
          var desiredEnabled = $initialEnabledExpr;
          var installed = !!window.__archDarkModeInstalled;

          function removeNode(id) {
            var el = document.getElementById(id);
            if (el && el.parentNode) el.parentNode.removeChild(el);
          }

          function ensureBootStyle() {
            if (document.getElementById(BOOT_ID)) return;
            var root = document.head || document.documentElement;
            if (!root) return;
            var st = document.createElement('style');
            st.id = BOOT_ID;
            st.textContent = 'html { background-color: #14161e !important; color-scheme: dark !important; }';
            root.appendChild(st);
          }

          function parseRgb(str) {
            if (!str || str === 'transparent') return null;
            var m = /rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([0-9.]+))?\s*\)/.exec(str);
            if (!m) return null;
            var a = m[4] !== undefined ? parseFloat(m[4]) : 1;
            if (a < 0.35) return null;
            return [parseInt(m[1], 10), parseInt(m[2], 10), parseInt(m[3], 10)];
          }

          function relLuminance(rgb) {
            var r = rgb[0] / 255, g = rgb[1] / 255, b = rgb[2] / 255;
            return 0.2126 * r + 0.7152 * g + 0.0722 * b;
          }

          function isAlreadyDarkPage() {
            try {
              var meta = document.querySelector('meta[name="color-scheme" i]');
              if (meta) {
                var c = (meta.getAttribute('content') || '').trim().toLowerCase();
                if (c === 'dark' || c === 'only dark') return true;
              }
              var rootCs = document.documentElement ? getComputedStyle(document.documentElement) : null;
              var bodyCs = document.body ? getComputedStyle(document.body) : null;
              var bodyRgb = bodyCs ? parseRgb(bodyCs.backgroundColor) : null;
              var rootRgb = rootCs ? parseRgb(rootCs.backgroundColor) : null;
              var bgRgb = bodyRgb || rootRgb;
              if (bgRgb && relLuminance(bgRgb) < 0.28) return true;
              var fgRgb = bodyCs ? parseRgb(bodyCs.color) : null;
              if (!bgRgb && fgRgb && relLuminance(fgRgb) > 0.72) return true;
            } catch (e) {}
            return false;
          }

          function markBackgroundImages() {
            try {
              var nodes = document.querySelectorAll('[style*="background"], header, section, figure, article, main, div, a');
              var max = Math.min(nodes.length, 260);
              for (var i = 0; i < max; i++) {
                var el = nodes[i];
                if (el.getAttribute('data-arch-dark-bg') === '1') continue;
                var cs = getComputedStyle(el);
                if (cs && cs.backgroundImage && cs.backgroundImage.indexOf('url(') !== -1) {
                  var r = el.getBoundingClientRect();
                  if (r.width >= 24 && r.height >= 24) {
                    el.setAttribute('data-arch-dark-bg', '1');
                  }
                }
              }
            } catch (e) {}
          }

          function ensureReaderStyle() {
            if (document.getElementById(STYLE_ID)) return;
            var root = document.head || document.documentElement;
            if (!root) return;
            var st = document.createElement('style');
            st.id = STYLE_ID;
            st.textContent = [
              'html[data-arch-dark="1"] {',
              '  filter: invert($INVERT) hue-rotate(180deg) brightness($BRIGHTNESS) contrast($CONTRAST) !important;',
              '  background-color: #ffffff !important;',
              '  color-scheme: dark !important;',
              '  min-height: 100vh;',
              '}',
              'html[data-arch-dark="1"] img,',
              'html[data-arch-dark="1"] video,',
              'html[data-arch-dark="1"] picture,',
              'html[data-arch-dark="1"] canvas,',
              'html[data-arch-dark="1"] iframe,',
              'html[data-arch-dark="1"] embed,',
              'html[data-arch-dark="1"] object,',
              'html[data-arch-dark="1"] [data-arch-dark-bg="1"] {',
              '  filter: invert(1) hue-rotate(180deg) !important;',
              '}',
              'html[data-arch-dark="1"] picture img,',
              'html[data-arch-dark="1"] video img,',
              'html[data-arch-dark="1"] iframe img,',
              'html[data-arch-dark="1"] [data-arch-dark-bg="1"] img,',
              'html[data-arch-dark="1"] [data-arch-dark-bg="1"] video,',
              'html[data-arch-dark="1"] [data-arch-dark-bg="1"] picture,',
              'html[data-arch-dark="1"] [data-arch-dark-bg="1"] canvas,',
              'html[data-arch-dark="1"] [data-arch-dark-bg="1"] [data-arch-dark-bg="1"] {',
              '  filter: none !important;',
              '}'
            ].join('\n');
            root.appendChild(st);
          }

          function applyNow() {
            var docEl = document.documentElement;
            if (!docEl) return;
            if (!desiredEnabled) {
              docEl.removeAttribute('data-arch-dark');
              removeNode(BOOT_ID);
              removeNode(STYLE_ID);
              return;
            }
            if (!document.body) {
              ensureBootStyle();
              return;
            }
            // 一旦自前スタイルを外してサイト本来の背景色を正確に判定する。
            var wasApplied = docEl.getAttribute('data-arch-dark') === '1';
            if (wasApplied) docEl.removeAttribute('data-arch-dark');
            removeNode(BOOT_ID);
            if (isAlreadyDarkPage()) {
              removeNode(STYLE_ID);
              return;
            }
            ensureReaderStyle();
            docEl.setAttribute('data-arch-dark', '1');
            markBackgroundImages();
          }

          window.__archDarkModeApply = function(nextEnabled) {
            desiredEnabled = !!nextEnabled;
            applyNow();
          };

          if (!installed) {
            window.__archDarkModeInstalled = true;
            if (desiredEnabled) {
              ensureBootStyle();
            }
            if (document.readyState === 'loading') {
              document.addEventListener('DOMContentLoaded', applyNow, { once: true });
            } else {
              applyNow();
            }
            window.addEventListener('load', function() { if (desiredEnabled) applyNow(); });
            window.addEventListener('popstate', function() { if (desiredEnabled) setTimeout(applyNow, 120); });
            window.addEventListener('yt-navigate-finish', function() { if (desiredEnabled) setTimeout(applyNow, 120); });
          } else {
            applyNow();
          }
        })();
    """.trimIndent()
}
