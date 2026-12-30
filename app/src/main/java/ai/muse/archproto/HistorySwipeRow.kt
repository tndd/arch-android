package ai.muse.archproto

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** 左方向を行で処理して右端のアーカイブボタンを露出する。縦はリストに渡す。 */
internal class HistorySwipeRow(context: Context) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var initial = 0f
    private var ignored = false
    private val action get() = getChildAt(0)
    private val content get() = getChildAt(1)
    private val distance get() = action.width.toFloat() + 8 * resources.displayMetrics.density
    var swipeEnabled: Boolean = true
    var onReveal: () -> Unit = {}

    fun reset() {
        content.animate().cancel()
        content.translationX = 0f
        action.translationX = 0f
        action.visibility = View.INVISIBLE
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!swipeEnabled) return false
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
                val openingLeft = dx < -slop && abs(dx) > dy * 1.5f
                val closingRight = initial < 0f && dx > slop && abs(dx) > dy * 1.5f
                if (!ignored && (openingLeft || closingRight)) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    content.animate().cancel()
                    if (openingLeft) onReveal()
                    action.visibility = View.VISIBLE
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!swipeEnabled || action.visibility != View.VISIBLE) return false
        val offset = (initial + ev.x - startX).coerceIn(-distance, 0f)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                content.translationX = offset
                action.translationX = offset + distance
            }
            MotionEvent.ACTION_UP -> {
                if (offset > -distance / 2f) reset()
                else {
                    action.translationX = 0f
                    content.animate().translationX(-distance).setDuration(120).start()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> reset()
        }
        return true
    }
}
