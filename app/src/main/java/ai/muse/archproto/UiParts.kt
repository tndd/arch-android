package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

// ---- 画面をまたいで使う寸法と部品 ---------------------------------------------

/** 指で押す要素の最小の大きさ。アイコンや文字が小さくても、反応する範囲はこれを下回らない。 */
internal const val TOUCH_TARGET_DP = 48

/** サイドバーの行の高さ。タブ一覧の行数を減らさないよう、幅は [TOUCH_TARGET_DP] のまま高さだけ抑える。 */
internal const val COMPACT_TOUCH_HEIGHT_DP = 44

/** 文字サイズ（sp）。新しい画面でもこの段階から選ぶ。 */
internal object TextSize {
    const val CAPTION = 11f
    const val SMALL = 12f
    const val LABEL = 13f
    const val BODY = 14.5f
    const val ITEM = 15f
    const val TITLE = 17f
    const val PAGE_TITLE = 20f
}

internal enum class DialogButtonStyle { PRIMARY, DANGER, SECONDARY, DANGER_TEXT }

internal fun MainActivity.dialogTitle(title: String): TextView = TextView(this).apply {
    text = title
    textSize = TextSize.TITLE
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(textMain)
    maxLines = 2
    ellipsize = TextUtils.TruncateAt.END
    setPadding(0, 0, 0, dp(14))
}

internal fun MainActivity.dialogMessage(message: String, color: Int = muted): TextView = TextView(this).apply {
    text = message
    textSize = TextSize.BODY
    setTextColor(color)
}

internal fun MainActivity.dialogButton(
    label: String,
    style: DialogButtonStyle,
    horizontalPaddingDp: Int = 18,
    onClick: () -> Unit
): TextView = TextView(this).apply {
    val palette = themePalette
    text = label
    textSize = TextSize.BODY
    gravity = Gravity.CENTER
    minHeight = dp(TOUCH_TARGET_DP)
    setPadding(dp(horizontalPaddingDp), 0, dp(horizontalPaddingDp), 0)
    if (style != DialogButtonStyle.SECONDARY) typeface = Typeface.DEFAULT_BOLD
    when (style) {
        DialogButtonStyle.PRIMARY -> {
            setTextColor(Color.WHITE)
            background = rippleRounded(palette.accentColor, 11)
        }
        DialogButtonStyle.DANGER -> {
            setTextColor(Color.WHITE)
            background = rippleRounded(ThemePaletteFactory.DANGER_FILL, 11)
        }
        DialogButtonStyle.SECONDARY -> {
            setTextColor(muted)
            background = rippleRounded(ThemePaletteFactory.withAlpha(palette.tileBg, 0x58), 11)
        }
        DialogButtonStyle.DANGER_TEXT -> {
            setTextColor(palette.dangerText)
            background = rippleRounded(ThemePaletteFactory.withAlpha(ThemePaletteFactory.DANGER_FILL, 0x1F), 11)
        }
    }
    setOnClickListener { onClick() }
}

/** 下端に右寄せで並ぶボタン列。[leading] だけは左端に置く。 */
internal fun MainActivity.dialogButtonRow(buttons: List<View>, leading: View? = null): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(18), 0, 0)
        if (leading != null) addView(leading)
        addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        for ((index, button) in buttons.withIndex()) {
            addView(button, LinearLayout.LayoutParams(-2, -2).apply { if (index > 0) leftMargin = dp(8) })
        }
    }
