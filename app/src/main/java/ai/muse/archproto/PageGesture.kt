package ai.muse.archproto

import kotlin.math.abs

/** 引き下げ距離は先頭での DOWN を基準にし、DOM 判定の待ち時間に依存させない。 */
internal class PageGesture(private val density: Float, startedAtTop: Boolean, blocked: Boolean) {
    var mode = if (blocked) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
        private set
    private var eligible = startedAtTop
    private var sidebarOpened = false
    private val slop = GestureThresholds.SWIPE_SLOP_DP * density
    private val trigger = 104 * density
    var progress = 0f
        private set
    val pulling get() = mode == PageSwipeMode.PULL_TO_REFRESH
    val armed get() = pulling && progress >= 1f

    fun ignore() {
        mode = PageSwipeMode.IGNORED
    }

    fun shouldOpenSidebar(dx: Float): Boolean {
        if (mode != PageSwipeMode.OPEN_SIDEBAR || sidebarOpened ||
            dx <= GestureThresholds.PAGE_SIDEBAR_TRIGGER_DP * density
        ) return false
        sidebarOpened = true
        return true
    }

    fun move(dx: Float, dy: Float, atTop: Boolean, root: Boolean, newTabBlocked: Boolean) {
        if (mode == PageSwipeMode.UNDECIDED) {
            mode = when {
                abs(dx) > slop && abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT -> when {
                    dx > 0 -> PageSwipeMode.OPEN_SIDEBAR
                    newTabBlocked -> PageSwipeMode.IGNORED
                    else -> PageSwipeMode.NEW_PAGE_DRAG
                }
                abs(dy) >= abs(dx) && abs(dy) > slop -> PageSwipeMode.PAGE_SCROLLING
                abs(dx) > slop * 2.2f -> PageSwipeMode.PAGE_SCROLLING
                else -> PageSwipeMode.UNDECIDED
            }
        }
        if (!atTop || dy < -slop || (pulling && dy <= 0f)) eligible = false
        if (mode == PageSwipeMode.PAGE_SCROLLING && eligible && root && dy > slop && dy >= abs(dx)) {
            mode = PageSwipeMode.PULL_TO_REFRESH
        }
        if (pulling) {
            if (!eligible || !root) mode = PageSwipeMode.PAGE_SCROLLING
            progress = (dy / trigger).coerceIn(0f, 1f)
        }
    }
}
