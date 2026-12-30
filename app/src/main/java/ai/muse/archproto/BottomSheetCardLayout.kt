package ai.muse.archproto

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs

/**
 * Bottom-sheet card container that supports reliable downward drag-to-dismiss:
 * - Touching anywhere in [handleArea] always initiates downward dismissal.
 * - Touching anywhere else on the card initiates downward dismissal whenever
 *   [nestedScrollView] is null or scrolled to the top (`scrollY <= 0`).
 * - Intercepts only after vertical movement exceeds touchSlop so child taps
 *   and horizontal gestures remain responsive.
 * - Supports both distance threshold and downward fling velocity dismissal.
 */
internal class BottomSheetCardLayout(context: Context) : LinearLayout(context) {
    var onDismiss: (() -> Unit)? = null
    var handleArea: View? = null
    var nestedScrollView: ScrollView? = null
    var canStartDrag: (() -> Boolean)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = context.resources.displayMetrics.density
    private var velocityTracker: VelocityTracker? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragStartRawY = 0f
    private var startedOnHandle = false
    private var dragging = false

    init {
        orientation = VERTICAL
    }

    private fun canDragDown(): Boolean {
        if (startedOnHandle) return true
        canStartDrag?.let { return it() }
        val sv = nestedScrollView ?: return true
        return sv.scrollY <= 0
    }

    private fun isPointInHandle(rawX: Float, rawY: Float): Boolean {
        val h = handleArea ?: return false
        val loc = IntArray(2)
        h.getLocationOnScreen(loc)
        // Treat the top padding above the handle and the handle itself as drag zone.
        val top = loc[1] - (16f * density)
        val bottom = loc[1] + h.height + (8f * density)
        return rawY in top..bottom &&
            rawX >= loc[0] - (24f * density) &&
            rawX <= loc[0] + h.width + (24f * density)
    }

    private fun obtainTracker(ev: MotionEvent) {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        velocityTracker?.addMovement(copy)
        copy.recycle()
    }

    private fun releaseTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        releaseTracker()
        super.onDetachedFromWindow()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragStartRawY = ev.rawY
                dragging = false
                startedOnHandle = isPointInHandle(ev.rawX, ev.rawY)
                releaseTracker()
                obtainTracker(ev)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                obtainTracker(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (canDragDown() && dy > touchSlop && dy > abs(dx) * 1.15f) {
                    dragging = true
                    dragStartRawY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                startedOnHandle = false
                releaseTracker()
                return false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragStartRawY = ev.rawY
                dragging = false
                startedOnHandle = isPointInHandle(ev.rawX, ev.rawY)
                releaseTracker()
                obtainTracker(ev)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                obtainTracker(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!dragging && canDragDown() && dy > touchSlop && dy > abs(dx) * 1.15f) {
                    dragging = true
                    dragStartRawY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    translationY = (ev.rawY - dragStartRawY).coerceAtLeast(0f)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                obtainTracker(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                val shouldDismiss = ev.actionMasked == MotionEvent.ACTION_UP && dragging && (
                    translationY > 70f * density ||
                        (vy > 600f * density && translationY > 14f * density)
                )
                releaseTracker()
                dragging = false
                startedOnHandle = false
                if (shouldDismiss) {
                    onDismiss?.invoke()
                } else if (translationY > 0f) {
                    animate().translationY(0f).setDuration(160)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                return true
            }
        }
        return true
    }
}
