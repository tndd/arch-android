package ai.muse.archproto

import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Webページの `<meta name="theme-color">` や上下端の背景色を解析し、
 * システムバー背景色とアイコン明暗（ライトバー判定）を決定する純粋Kotlinロジック。
 */
internal object SystemBarTintParser {

    data class PageBarColors(
        val topColor: Int?,
        val bottomColor: Int?
    )

    private val RGB_CSS_REGEX = Regex("""^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([0-9.]+))?\s*\)$""")

    /**
     * ページの上端と下端に見えている色を読む。半透明の幕は下の背景と重ねた色にする。
     * 読めるのは暗色化前の色なので、[darkens] のときは重ねる前に明るい色を暗色化後の色へ直す。
     */
    fun probeJs(darkens: Boolean): String = """
        (function() {
          try {
            var ctx = document.createElement('canvas').getContext('2d', { willReadFrequently: true });
            function rgba(raw) {
              if (!raw || raw === 'transparent' || !CSS.supports('color', raw)) return null;
              ctx.clearRect(0, 0, 1, 1);
              ctx.fillStyle = raw;
              ctx.fillRect(0, 0, 1, 1);
              var d = ctx.getImageData(0, 0, 1, 1).data;
              if (d[3] === 0) return null;
              var c = [d[0], d[1], d[2], d[3] / 255];
              if ($darkens && (c[0] * 299 + c[1] * 587 + c[2] * 114) / 1000 > ${PageLook.DARK_MAX_BRIGHTNESS}) {
                c[0] = c[1] = c[2] = 18;
              }
              return c;
            }
            function over(top, base) {
              var a = top[3];
              return [0, 1, 2].map(function(i) { return Math.round(top[i] * a + base[i] * (1 - a)); }).concat(1);
            }
            function visibleBg(el, base) {
              var layers = [];
              for (var cur = el; cur && cur.nodeType === 1; cur = cur.parentElement) {
                var c = rgba(getComputedStyle(cur).backgroundColor);
                if (c) layers.push(c);
                if (c && c[3] >= 1) break;
              }
              return layers.reduceRight(function(under, c) { return over(c, under); }, base);
            }
            function css(c) { return 'rgb(' + c[0] + ', ' + c[1] + ', ' + c[2] + ')'; }
            var metaTop = null;
            var metas = document.querySelectorAll('meta[name="theme-color" i]');
            for (var i = 0; i < metas.length && !metaTop; i++) {
              var media = metas[i].getAttribute('media');
              if (!media || window.matchMedia(media).matches) metaTop = rgba((metas[i].getAttribute('content') || '').trim());
            }
            var w = Math.max(1, window.innerWidth || 360);
            var h = Math.max(1, window.innerHeight || 640);
            var docBg = visibleBg(document.body || document.documentElement, rgba('white'));
            var top = metaTop ? over(metaTop, docBg) : visibleBg(document.elementFromPoint(w * 0.5, 4), docBg);
            var bottom = visibleBg(document.elementFromPoint(w * 0.5, Math.max(4, h - 6)), docBg);
            return JSON.stringify({ top: css(top), bottom: css(bottom) });
          } catch (e) {
            return '';
          }
        })();
    """.trimIndent()

    fun parseCssColor(raw: String?): Int? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s.isEmpty() || s == "transparent") return null
        if (s.startsWith("#")) {
            val hex = s.substring(1)
            return when (hex.length) {
                3 -> {
                    val r = hex[0].digitToIntOrNull(16)?.let { it * 17 } ?: return null
                    val g = hex[1].digitToIntOrNull(16)?.let { it * 17 } ?: return null
                    val b = hex[2].digitToIntOrNull(16)?.let { it * 17 } ?: return null
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                6 -> {
                    val rgb = hex.toIntOrNull(16) ?: return null
                    (0xFF shl 24) or rgb
                }
                8 -> {
                    // CSS #RRGGBBAA
                    val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
                    val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
                    val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
                    val a = hex.substring(6, 8).toIntOrNull(16) ?: return null
                    if (a < 64) return null
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                else -> null
            }
        }
        val rgbMatch = RGB_CSS_REGEX.matchEntire(s)
        if (rgbMatch != null) {
            val r = rgbMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val g = rgbMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val b = rgbMatch.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val alphaStr = rgbMatch.groupValues[4]
            if (alphaStr.isNotEmpty()) {
                val a = alphaStr.toFloatOrNull() ?: return null
                if (a < 0.25f) return null
            }
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return when (s) {
            "white" -> 0xFFFFFFFF.toInt()
            "black" -> 0xFF000000.toInt()
            else -> null
        }
    }

    fun parseProbeJson(rawEvalResult: String?): PageBarColors? {
        if (rawEvalResult.isNullOrBlank() || rawEvalResult == "null") return null
        val unquoted = try {
            val trimmed = rawEvalResult.trim()
            if (trimmed.startsWith("\"")) {
                org.json.JSONTokener(trimmed).nextValue() as? String ?: return null
            } else {
                trimmed
            }
        } catch (_: Exception) {
            return null
        }
        if (unquoted.isBlank()) return null
        return try {
            val obj = JSONObject(unquoted)
            val top = parseCssColor(obj.optString("top", ""))
            val bottom = parseCssColor(obj.optString("bottom", ""))
            if (top == null && bottom == null) null else PageBarColors(top ?: bottom, bottom ?: top)
        } catch (_: Exception) {
            null
        }
    }

    /** WCAG 相対輝度からシステムバーアイコンを暗色（黒）にすべきかを判定する。 */
    fun shouldUseLightBarIcons(bgColor: Int): Boolean {
        val opaque = (0xFF shl 24) or (bgColor and 0x00FFFFFF)
        return ThemePaletteFactory.relativeLuminance(opaque) > 0.42
    }

    fun blendAlphaOver(fgColor: Int, bgColor: Int, alpha: Float): Int {
        val a = alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        val r = (((fgColor ushr 16) and 0xFF) * a + ((bgColor ushr 16) and 0xFF) * inv).roundToInt().coerceIn(0, 255)
        val g = (((fgColor ushr 8) and 0xFF) * a + ((bgColor ushr 8) and 0xFF) * inv).roundToInt().coerceIn(0, 255)
        val b = ((fgColor and 0xFF) * a + (bgColor and 0xFF) * inv).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
