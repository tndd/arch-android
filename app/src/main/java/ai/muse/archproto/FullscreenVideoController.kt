package ai.muse.archproto

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.WebChromeClient
import android.widget.FrameLayout

/** ページの全画面動画の表示と、システムバーの出し入れを管理する。 */
internal class FullscreenVideoController(private val activity: MainActivity) {
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    val isShown: Boolean get() = fullscreenView != null

    fun enterFullscreenVideo(view: View, callback: WebChromeClient.CustomViewCallback) {
        with(activity) {
            exitFullscreenVideo()
            fullscreenView = view
            fullscreenCallback = callback
            view.setBackgroundColor(Color.BLACK)
            view.elevation = dpF(30)
            root.addView(view, FrameLayout.LayoutParams(-1, -1))
            setImmersiveSystemBars(hidden = true)
            updatePipParams()
        }
    }

    fun exitFullscreenVideo() {
        with(activity) {
            val v = fullscreenView ?: return
            fullscreenView = null
            root.removeView(v)
            fullscreenCallback?.onCustomViewHidden()
            fullscreenCallback = null
            setImmersiveSystemBars(hidden = false)
            updatePipParams()
        }
    }

    private fun setImmersiveSystemBars(hidden: Boolean) {
        with(activity) {
            if (Build.VERSION.SDK_INT >= 30) {
                val controller = window.insetsController ?: return
                if (hidden) {
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsets.Type.systemBars())
                } else {
                    controller.show(WindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (hidden) {
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                } else {
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                }
                if (!hidden) syncSystemBarAppearance(animate = false)
            }
        }
    }
}
