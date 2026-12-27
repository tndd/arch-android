package ai.muse.archproto

import android.animation.ValueAnimator
import android.webkit.WebView
import kotlin.math.abs

/** 指を離しても続くアニメーションと更新表示はWebViewごとに管理する。 */
internal class PageOverscrollMotion(
    private val activity: MainActivity,
    private val view: WebView
) {
    private var animation: ValueAnimator? = null
    private var momentumBusy = false
    private var dismissTask: Runnable? = null
    val holding get() = dismissTask != null
    val dimension get() = view.height.toFloat().coerceAtLeast(activity.dpF(640))

    private fun cancelAnimation() {
        animation?.cancel()
        animation = null
        momentumBusy = false
    }

    fun interrupt() {
        cancelAnimation()
        dismissTask?.let { view.removeCallbacks(it) }
        dismissTask = null
    }

    fun bounce(speed: Float, atBottom: Boolean) {
        if (momentumBusy || holding || activity.sidebarOpen || activity.commandBarVisible ||
            abs(view.translationY) >= 1f
        ) return
        val peak = SpringMotion.momentumPeakOffset(speed, dimension, maxFractionOfViewport = 0.16f)
        if (peak < activity.dpF(4)) return
        momentumBusy = true
        animation = SpringMotion.animateEdgeImpact(
            view, if (atBottom) -peak else peak,
            onEnd = {
                animation = null
                momentumBusy = false
            }
        )
    }

    fun settleIfDisplaced(restart: Boolean = false) {
        if (abs(view.translationY) > 0.5f && (restart || animation == null)) {
            activity.hidePullRefreshIndicator(triggerReload = false)
            settle()
        }
    }

    fun settle(releaseVelocity: Float = 0f) {
        // 指の速度をゴムの抵抗に合わせて減衰させる。
        springTo(0f, releaseVelocity * 0.35f, SpringMotion.OVERSCROLL_OMEGA)
    }

    private fun springTo(target: Float, velocity: Float, omega: Float) {
        cancelAnimation()
        if (abs(view.translationY - target) < 0.5f && abs(velocity) < 20f) {
            view.translationY = target
            return
        }
        animation = SpringMotion.animateTranslationYTo(
            view, target, velocity, omega, onEnd = { animation = null }
        )
    }

    fun refresh() {
        val generation = activity.startPullRefreshSpinning()
        val task = Runnable {
            dismissTask = null
            activity.dismissPullRefreshIndicator(expectedGeneration = generation)
            settle()
        }
        dismissTask = task
        springTo(activity.dpF(56), 0f, SpringMotion.REFRESH_DOCK_OMEGA)
        view.postDelayed(task, 640L)
        view.reload()
    }
}
