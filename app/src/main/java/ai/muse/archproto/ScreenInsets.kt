package ai.muse.archproto

import android.os.Build
import android.view.WindowInsets

/** システムバー・切り欠き・キーボードが占める幅（px）。 */
internal data class ScreenInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val ime: Int = 0
) {
    /** キーボードの高さはナビゲーションバーの分を含むため、足さずに大きい方を使う。 */
    fun pageBottom(typingInPage: Boolean): Int = if (typingInPage) maxOf(bottom, ime) else bottom

    companion object {
        fun from(insets: WindowInsets): ScreenInsets {
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                return ScreenInsets(
                    bars.left, bars.top, bars.right, bars.bottom,
                    ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                )
            }
            // API 29 以前の下の余白は、キーボード表示中はその高さを含む。
            @Suppress("DEPRECATION")
            return ScreenInsets(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom
            )
        }
    }
}
