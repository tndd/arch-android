package ai.muse.archproto

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * 左右のスワイプを行で処理して、左端の削除ボタンか右端のアーカイブボタンを露出する。縦はリストに渡す。
 * 子は順に、アーカイブボタン、削除ボタン、行の本体。
 */
internal class HistorySwipeRow(context: Context) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var initial = 0f
    private var ignored = false
    private var swiping = false
    private val archive get() = getChildAt(0)
    private val delete get() = getChildAt(1)
    private val content get() = getChildAt(2)
    private fun distance(button: View) = button.width.toFloat() + 8 * resources.displayMetrics.density

    /** false の行は左スワイプを受けない（画面を閉じる操作に譲る）。 */
    var archiveEnabled: Boolean = true
    var onReveal: () -> Unit = {}

    fun reset() {
        content.animate().cancel()
        content.translationX = 0f
        archive.translationX = 0f
        archive.visibility = View.INVISIBLE
        delete.translationX = 0f
        delete.visibility = View.INVISIBLE
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                initial = content.translationX
                ignored = false
                swiping = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> ignored = true
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - startX
                val dy = abs(ev.y - startY)
                if (dy > slop && dy >= abs(dx)) ignored = true
                val horizontal = abs(dx) > slop && abs(dx) > dy * 1.5f
                val left = dx < 0 && (archiveEnabled || initial > 0f)
                if (!ignored && horizontal && (left || dx > 0)) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    content.animate().cancel()
                    onReveal()
                    swiping = true
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!swiping) return false
        // 開いている側から反対側へは一度閉じてから。1回の指の動きで両方は出さない。
        val min = if (initial > 0f || !archiveEnabled) 0f else -distance(archive)
        val max = if (initial < 0f) 0f else distance(delete)
        val offset = (initial + ev.x - startX).coerceIn(min, max)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> show(offset)
            MotionEvent.ACTION_UP -> {
                swiping = false
                when {
                    offset <= -distance(archive) / 2f -> settle(-distance(archive))
                    offset >= distance(delete) / 2f -> settle(distance(delete))
                    else -> reset()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                swiping = false
                reset()
            }
        }
        return true
    }

    private fun show(offset: Float) {
        content.translationX = offset
        archive.visibility = if (offset < 0f) View.VISIBLE else View.INVISIBLE
        archive.translationX = offset + distance(archive)
        delete.visibility = if (offset > 0f) View.VISIBLE else View.INVISIBLE
        delete.translationX = offset - distance(delete)
    }

    private fun settle(target: Float) {
        show(target)
        content.translationX = initial
        content.animate().translationX(target).setDuration(120).start()
    }
}
