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

    val PROBE_JS: String = """
        (function() {
          try {
            function normalizeCssColor(raw) {
              if (!raw) return null;
              var el = document.createElement('span');
              el.style.color = '';
              el.style.color = raw;
              if (!el.style.color) return null;
              var host = document.body || document.documentElement;
              if (!host) return raw;
              el.style.display = 'none';
              host.appendChild(el);
              var resolved = getComputedStyle(el).color;
              host.removeChild(el);
              return resolved || raw;
            }
            function visibleBg(el) {
              var cur = el;
              while (cur && cur.nodeType === 1) {
                var cs = getComputedStyle(cur);
                if (cs && cs.backgroundColor && cs.backgroundColor !== 'transparent' && cs.backgroundColor !== 'rgba(0, 0, 0, 0)') {
                  var m = cs.backgroundColor.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([0-9.]+))?\)/);
                  if (m && (m[4] === undefined || parseFloat(m[4]) >= 0.25)) {
                    return cs.backgroundColor;
                  }
                }
                cur = cur.parentElement;
              }
              return null;
            }
            var metaTop = null;
            var metas = document.querySelectorAll('meta[name="theme-color" i]');
            for (var i = 0; i < metas.length; i++) {
              var media = metas[i].getAttribute('media');
              if (!media || (window.matchMedia && window.matchMedia(media).matches)) {
                var c = metas[i].getAttribute('content');
                if (c && c.trim()) {
                  var norm = normalizeCssColor(c.trim());
                  if (norm) { metaTop = norm; break; }
                }
              }
            }
            var w = Math.max(1, window.innerWidth || 360);
            var h = Math.max(1, window.innerHeight || 640);
            var topEl = document.elementFromPoint(w * 0.5, 4);
            var bottomEl = document.elementFromPoint(w * 0.5, Math.max(4, h - 6));
            var docBg = visibleBg(document.body) || visibleBg(document.documentElement);
            var top = metaTop || visibleBg(topEl) || docBg;
            var bottom = visibleBg(bottomEl) || docBg || top;
            var darkened = document.documentElement.getAttribute('data-arch-dark') === '1';
            return JSON.stringify({ top: top || '', bottom: bottom || '', darkened: darkened });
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
            // 暗色化フィルタの適用中は、読んだ色ではなく画面に見える色に合わせる。
            val darkened = obj.optBoolean("darkened", false)
            fun visible(key: String): Int? {
                val color = parseCssColor(obj.optString(key, "")) ?: return null
                return if (darkened) WebDarkModeEngine.filteredColor(color) else color
            }
            val top = visible("top")
            val bottom = visible("bottom")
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
