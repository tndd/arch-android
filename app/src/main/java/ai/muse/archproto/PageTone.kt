package ai.muse.archproto

import android.content.Context
import android.view.ContextThemeWrapper
import org.json.JSONObject
import kotlin.math.roundToInt

/** ページの明暗の選択肢。[key] は保存名。 */
enum class PageToneMode(val key: String, val label: String) {
    LIGHT("light", "ライト"),
    DARK("dark", "ダーク"),
    DEVICE("device", "デバイス");

    companion object {
        fun fromKey(key: String?): PageToneMode = entries.firstOrNull { it.key == key } ?: DARK
    }
}

/** 全体またはサイト別に保存する、ページの明暗の設定。 */
data class PageTone(val mode: PageToneMode = PageToneMode.DARK, val enabled: Boolean = false) {

    /** OFF は端末の明暗をサイトに伝えるだけで、ページには手を加えない。 */
    fun look(deviceDark: Boolean): PageLook {
        if (!enabled) return PageLook(dark = deviceDark, adjust = false)
        val dark = when (mode) {
            PageToneMode.LIGHT -> false
            PageToneMode.DARK -> true
            PageToneMode.DEVICE -> deviceDark
        }
        return PageLook(dark = dark, adjust = true)
    }

    fun toJson(): JSONObject = JSONObject().put("mode", mode.key).put("enabled", enabled)

    companion object {
        fun fromJson(json: JSONObject): PageTone =
            PageTone(PageToneMode.fromKey(json.optString("mode")), json.optBoolean("enabled", false))
    }
}

/**
 * 実際の見せ方。[dark] は `prefers-color-scheme` としてサイトに伝わる。
 * [adjust] のときだけ、暗い側は Android 標準の暗色化、明るい側は減光をかける。
 */
data class PageLook(
    val dark: Boolean,
    val adjust: Boolean,
    val dimPercent: Int = DEFAULT_DIM_PERCENT,
    val sepiaPercent: Int = 0
) {
    val darkens: Boolean get() = dark && adjust
    val dims: Boolean get() = !dark && adjust

    /** ページ上の色 [argb] に合わせるシステムバーの色。暗くしたページの横でバーだけが明るく残らないようにする。 */
    fun barColor(argb: Int): Int = when {
        darkens && brightness(argb) > DARK_MAX_BRIGHTNESS -> DARK_PAGE_COLOR
        dims -> tinted(argb)
        else -> argb
    }

    /** ライトのページに乗算で重ねる色。[amount] は切り替えの進み具合（0〜1）。 */
    fun overlayColor(amount: Float): Int {
        val a = amount.coerceIn(0f, 1f)
        val white = 255 * (1f - dimPercent / 100f * a)
        val sepia = sepiaPercent / 100f * a
        val r = white.roundToInt()
        val g = (white * (1f - SEPIA_GREEN * sepia)).roundToInt()
        val b = (white * (1f - SEPIA_BLUE * sepia)).roundToInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun tinted(argb: Int): Int {
        val over = overlayColor(1f)
        fun channel(shift: Int) = ((argb ushr shift) and 0xFF) * ((over ushr shift) and 0xFF) / 255
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    companion object {
        /** 減光の強さ。白の明るさを下げる割合（%）。 */
        const val DEFAULT_DIM_PERCENT = 15
        const val MIN_DIM_PERCENT = 0
        const val MAX_DIM_PERCENT = 50
        const val MAX_SEPIA_PERCENT = 100
        const val PERCENT_STEP = 5

        /** セピア 100% で白から引く割合。青を多く、緑を少なめに引いてクリーム色にする。 */
        private const val SEPIA_GREEN = 0.08f
        private const val SEPIA_BLUE = 0.42f

        /** 標準の暗色化で白い背景が変わる色。 */
        const val DARK_PAGE_COLOR = 0xFF121212.toInt()
        const val DARK_MAX_BRIGHTNESS = 110

        private fun brightness(argb: Int): Int =
            (((argb ushr 16) and 0xFF) * 299 + ((argb ushr 8) and 0xFF) * 587 + (argb and 0xFF) * 114) / 1000
    }
}

/**
 * WebView に渡す Context。WebView はテーマの `isLightTheme` から `prefers-color-scheme` と
 * 暗色化の可否を決めるため、サイトごとに変えられるよう WebView ごとに専用のテーマを持たせる。
 */
internal class PageToneContext(base: Context) : ContextThemeWrapper(base, LIGHT_THEME) {
    fun setDark(dark: Boolean) = setTheme(if (dark) DARK_THEME else LIGHT_THEME)

    private companion object {
        const val LIGHT_THEME = android.R.style.Theme_Material_Light_NoActionBar
        const val DARK_THEME = android.R.style.Theme_Material_NoActionBar
    }
}
