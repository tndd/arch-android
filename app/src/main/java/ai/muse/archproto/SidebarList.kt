package ai.muse.archproto

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Rect
import android.view.MotionEvent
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

    fun containsPointer(x: Float, y: Float): Boolean = screenRect(this).contains(x.toInt(), y.toInt())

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
        // 再利用された行は View の同一性ではなく、現在の表示内容で判別する。
        if (ownsDrag) {
            val drag = activity.drag
            when (val holder = child.tag) {
                is TabRowHolder -> holder.tab?.let {
                    if (it === drag.dragTab || (drag.dragFolder != null && it.folderId == drag.dragFolder?.id)) return false
                }
                is FolderRowHolder -> if (drag.dragFolder != null && holder.folder === drag.dragFolder) return false
            }
        }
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

    // 行が再利用されても指を追えるよう、端に達した時点で一覧が操作を引き継ぐ。
    var takingOverDrag = false
        private set
    private var ownsDrag = false
    private var downX = 0f
    private var downY = 0f
    private var pointerX = 0f
    private var pointerY = 0f
    private var scrolling = false
    private var lastFrame = 0L
    // 端の近くで持ち上げただけではスクロールしない。端の帯の外を通るか、端へ向かって動かすと有効になる。
    private var topArmed = false
    private var bottomArmed = false
    private var highestY = 0f
    private var lowestY = 0f

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (ownsDrag) finishScrollDrag(null)
            downX = event.rawX
            downY = event.rawY
            topArmed = false
            bottomArmed = false
            highestY = downY
            lowestY = downY
        }
        if (!ownsDrag) {
            val handled = super.dispatchTouchEvent(event)
            if (event.actionMasked != MotionEvent.ACTION_MOVE || !activity.dragInProgress) return handled
            pointerX = event.rawX
            pointerY = event.rawY
            if (edgeSpeed() == 0f) return handled
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            takingOverDrag = true
            try {
                super.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
                takingOverDrag = false
            }
            ownsDrag = true
            parent.requestDisallowInterceptTouchEvent(true)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                pointerX = event.rawX
                pointerY = event.rawY
                if (edgeSpeed() == 0f) {
                    stopScrolling()
                    activity.dragMove(pointerX, pointerY)
                } else {
                    activity.positionDragGhost(pointerX, pointerY)
                    if (!scrolling) {
                        activity.releaseDragTargets()
                        // グリッドとストックは固定のビューを保持する。
                        val drag = activity.drag
                        if (drag.dragFav != null || drag.dragTab?.pinned == true || drag.dragFolder?.pinned == true) {
                            drag.dragSource?.alpha = 0f
                        } else {
                            drag.dragSource = null
                        }
                        scrolling = true
                        lastFrame = android.os.SystemClock.uptimeMillis()
                        postOnAnimation(scrollFrame)
                    }
                }
            }
            MotionEvent.ACTION_UP -> finishScrollDrag(event)
            MotionEvent.ACTION_CANCEL -> finishScrollDrag(null)
        }
        return true
    }

    private fun edgeSpeed(): Float {
        val bounds = screenRect(this)
        if (pointerX.toInt() !in bounds.left until bounds.right) return 0f
        val edge = minOf(activity.dpF(56), height / 3f)
        highestY = minOf(highestY, pointerY)
        lowestY = maxOf(lowestY, pointerY)
        val towardEdge = activity.dpF(12)
        if (pointerY > bounds.top + edge || lowestY - pointerY >= towardEdge) topArmed = true
        if (pointerY < bounds.bottom - edge || pointerY - highestY >= towardEdge) bottomArmed = true
        // 指が一覧の上下へはみ出しても、端にあるときと同じ最大の速さで送り続ける。
        val distance = (pointerY - pointerY.coerceIn(bounds.top + edge, bounds.bottom - edge)).coerceIn(-edge, edge)
        if (distance < 0 && !topArmed || distance > 0 && !bottomArmed) return 0f
        if (distance == 0f || !canScrollVertically(if (distance < 0) -1 else 1)) return 0f
        return activity.dpF(1100) * distance / edge
    }

    private val scrollFrame = object : Runnable {
        override fun run() {
            if (!scrolling) return
            val speed = edgeSpeed()
            if (speed == 0f) {
                stopScrolling()
                activity.dragMove(pointerX, pointerY)
                return
            }
            val now = android.os.SystemClock.uptimeMillis()
            val elapsed = (now - lastFrame).coerceIn(1L, 32L)
            lastFrame = now
            val step = (speed * elapsed / 1000f).toInt()
            scrollBy(0, if (step != 0) step else if (speed < 0) -1 else 1)
            postOnAnimation(this)
        }
    }

    private fun stopScrolling() {
        if (!scrolling) return
        removeCallbacks(scrollFrame)
        scrolling = false
        activity.captureDragTargets()
    }

    private fun finishScrollDrag(event: MotionEvent?) {
        ownsDrag = false
        invalidate()
        stopScrolling()
        if (event != null) {
            activity.endDrag(event.rawX, event.rawY, downX, downY)
        } else {
            activity.cancelDrag()
        }
        if (!activity.sidebarInteractionBusy && activity.sidebarRefreshDeferred) {
            activity.sidebarRefreshDeferred = false
            activity.refreshSidebarDynamic()
        }
    }

    override fun onDetachedFromWindow() {
        slide?.cancel()
        if (ownsDrag) finishScrollDrag(null)
        super.onDetachedFromWindow()
    }
}
