package ai.muse.archproto

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** 右方向だけを行で処理する。左はページを閉じる操作、縦はリストに渡す。 */
internal class HistorySwipeRow(context: Context) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var initial = 0f
    private var ignored = false
    private val action get() = getChildAt(0)
    private val content get() = getChildAt(1)
    private val distance get() = action.width.toFloat() + 8 * resources.displayMetrics.density
    var onReveal: () -> Unit = {}

    fun reset() {
        content.animate().cancel()
        content.translationX = 0f
        action.translationX = 0f
        action.visibility = View.INVISIBLE
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                initial = content.translationX
                ignored = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> ignored = true
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - startX
                val dy = abs(ev.y - startY)
                if (dy > slop && dy >= abs(dx)) ignored = true
                if (!ignored && dx > slop && dx > dy * 1.5f) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    content.animate().cancel()
                    onReveal()
                    action.visibility = View.VISIBLE
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (action.visibility != View.VISIBLE) return false
        val offset = (initial + ev.x - startX).coerceIn(0f, distance)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                content.translationX = offset
                action.translationX = offset - distance
            }
            MotionEvent.ACTION_UP -> {
                if (offset < distance / 2) reset()
                else {
                    action.translationX = 0f
                    content.animate().translationX(distance).setDuration(120).start()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> reset()
        }
        return true
    }
}
