package ai.muse.archproto

import android.content.Context
import android.view.ContextThemeWrapper
import org.json.JSONObject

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
data class PageLook(val dark: Boolean, val adjust: Boolean, val dimPercent: Int = DEFAULT_DIM_PERCENT) {
    val darkens: Boolean get() = dark && adjust
    val dims: Boolean get() = !dark && adjust

    /** ページ上の色 [argb] に合わせるシステムバーの色。暗くしたページの横でバーだけが明るく残らないようにする。 */
    fun barColor(argb: Int): Int = when {
        darkens && brightness(argb) > DARK_MAX_BRIGHTNESS -> DARK_PAGE_COLOR
        dims -> dimmed(argb)
        else -> argb
    }

    private fun dimmed(argb: Int): Int {
        val v = dimColor(dimPercent, 1f) and 0xFF
        fun channel(shift: Int) = ((argb ushr shift) and 0xFF) * v / 255
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    companion object {
        /** 減光の強さ。白の明るさを下げる割合（%）。 */
        const val DEFAULT_DIM_PERCENT = 15
        const val MIN_DIM_PERCENT = 5
        const val MAX_DIM_PERCENT = 50
        const val DIM_PERCENT_STEP = 5

        /** 標準の暗色化で白い背景が変わる色。 */
        const val DARK_PAGE_COLOR = 0xFF121212.toInt()
        const val DARK_MAX_BRIGHTNESS = 110

        /** 乗算で重ねる色。[amount] は減光の進み具合（0〜1）。 */
        fun dimColor(percent: Int, amount: Float): Int {
            val v = 255 - (255 * percent / 100f * amount.coerceIn(0f, 1f)).toInt()
            return (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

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
