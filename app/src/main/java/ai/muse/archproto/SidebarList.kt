package ai.muse.archproto

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/** 縦方向は一覧全体、横方向のスペース切替はストックとタブだけを動かす。 */
internal class SidebarList(
    private val activity: MainActivity,
    private val grid: View,
    private val header: View,
    private val footer: View
) : RecyclerView(activity) {
    private var slide: ValueAnimator? = null
    private var offset = 0f
    private var opacity = 1f

    fun flowViewport(): Rect = screenRect(this).apply {
        if (header.isAttachedToWindow) top = maxOf(top, screenRect(header).bottom)
        if (footer.isAttachedToWindow) bottom = minOf(bottom, screenRect(footer).top)
    }

    fun slideTo(x: Float, alpha: Float = 1f) {
        slide?.cancel()
        offset = x
        opacity = alpha
        invalidate()
    }

    fun animateSpace(x: Float, alpha: Float, durationMs: Long, finished: (() -> Unit)? = null) {
        slide?.cancel()
        val fromX = offset
        val fromAlpha = opacity
        val animator = ValueAnimator.ofFloat(0f, 1f)
        slide = animator
        animator.duration = durationMs
        animator.addUpdateListener {
            offset = fromX + (x - fromX) * it.animatedFraction
            opacity = fromAlpha + (alpha - fromAlpha) * it.animatedFraction
            invalidate()
        }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) { slide = null }
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (slide !== animation) return
                slide = null
                finished?.invoke()
            }
        })
        animator.start()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === grid || child === footer || (offset == 0f && opacity == 1f)) {
            return super.drawChild(canvas, child, drawingTime)
        }
        val save = canvas.save()
        canvas.translate(offset, 0f)
        if (opacity < 1f) canvas.saveLayerAlpha(
            0f, child.top.toFloat(), width.toFloat(), child.bottom.toFloat(), (255 * opacity).toInt()
        )
        val result = super.drawChild(canvas, child, drawingTime)
        canvas.restoreToCount(save)
        return result
    }
}
