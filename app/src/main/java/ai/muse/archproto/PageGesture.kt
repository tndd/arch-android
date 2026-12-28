package ai.muse.archproto

import kotlin.math.abs

/** WebView invokes overScrollBy for in-range moves too; only the excess is edge evidence. */
internal fun unconsumedScrollDelta(current: Int, delta: Int, range: Int): Int {
    val desired = current.toLong() + delta.toLong()
    return (desired - desired.coerceIn(0L, range.coerceAtLeast(0).toLong()))
        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}

/** 1回のタッチ操作の状態。DOMの応答も開始時のインスタンスだけに反映する。 */
internal class PageGesture(
    private val density: Float,
    startedAtTop: Boolean,
    private val wasHolding: Boolean,
    blocked: Boolean
) {
    var mode = if (blocked) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
        private set
    private var owner: PageScrollProbe.Owner? = null
    private var firstDrag = true
    var refreshEligible = startedAtTop
        private set
    val rootConfirmed get() = owner == PageScrollProbe.Owner.ROOT || owner == PageScrollProbe.Owner.CONTAINED

    fun confirmOwner(result: PageScrollProbe.Owner?) {
        owner = result
    }

    private var sidebarOpened = false
    private var pull = 0f
    private val trigger = 104 * density
    private var refreshThreshold = trigger + if (wasHolding) 32 * density else 0f

    val overscrolling get() = mode == PageSwipeMode.PULL_TO_REFRESH ||
        mode == PageSwipeMode.OVERSCROLL_TOP || mode == PageSwipeMode.OVERSCROLL_BOTTOM
    // Both visual edges are passive. Only actual root pull-to-refresh owns touch.
    val consumesWebTouch get() = mode == PageSwipeMode.PULL_TO_REFRESH
    val observingPage get() = mode == PageSwipeMode.UNDECIDED || mode == PageSwipeMode.PAGE_SCROLLING
    val armed get() = mode == PageSwipeMode.PULL_TO_REFRESH && refreshEligible && pull >= refreshThreshold
    val progress get() = (pull / refreshThreshold).coerceIn(0f, 1f)
    val offset get() = when (mode) {
        PageSwipeMode.PULL_TO_REFRESH, PageSwipeMode.OVERSCROLL_TOP -> pull.coerceAtLeast(0f)
        PageSwipeMode.OVERSCROLL_BOTTOM -> pull.coerceAtMost(0f)
        else -> 0f
    }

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

    // ページ本体の端は WebView から取得する。
    interface Page {
        val atTop: Boolean
        val atBottom: Boolean
        val newTabBlocked: Boolean
    }

    private fun topMode() =
        if (refreshEligible && owner == PageScrollProbe.Owner.ROOT) PageSwipeMode.PULL_TO_REFRESH
        else PageSwipeMode.OVERSCROLL_TOP

    private fun verticalMode(page: Page, distance: Float) = when {
        !rootConfirmed -> PageSwipeMode.PAGE_SCROLLING
        distance > 0f && page.atTop -> topMode()
        distance < 0f && page.atBottom -> PageSwipeMode.OVERSCROLL_BOTTOM
        else -> PageSwipeMode.PAGE_SCROLLING
    }

    /** 方向が決まった後も、通常スクロールから端への移行だけは監視する。 */
    fun resolve(page: Page, dx: Float, dy: Float, step: Float, translationY: Float, dimension: Float) {
        if (!observingPage) return
        if (!page.atTop || dy < -GestureThresholds.SWIPE_SLOP_DP * density) refreshEligible = false
        if (mode == PageSwipeMode.UNDECIDED) {
            val slop = GestureThresholds.SWIPE_SLOP_DP * density
            val vertical = abs(dy) >= abs(dx)
            if (canBounceOnFling && vertical && abs(dy) > 4 * density &&
                ((translationY > 1f && page.atTop) || (translationY < -1f && page.atBottom))
            ) {
                // 戻り途中のバウンドを、現在の表示位置から引き継ぐ。
                pull = SpringMotion.inverseRubberBand(translationY, dimension)
                if (translationY > 0f) {
                    mode = topMode()
                    if (wasHolding && consumesWebTouch) refreshThreshold = maxOf(trigger, pull + 32 * density)
                } else {
                    mode = PageSwipeMode.OVERSCROLL_BOTTOM
                }
                firstDrag = false
                return
            }
            mode = when {
                abs(dx) > slop && abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT -> when {
                    dx > 0 -> PageSwipeMode.OPEN_SIDEBAR
                    page.newTabBlocked -> PageSwipeMode.IGNORED
                    else -> PageSwipeMode.NEW_PAGE_DRAG
                }
                vertical && abs(dy) > slop -> verticalMode(page, dy)
                abs(dx) > slop * 2.2f -> PageSwipeMode.PAGE_SCROLLING
                else -> PageSwipeMode.UNDECIDED
            }
        }
        if (mode == PageSwipeMode.PAGE_SCROLLING && abs(step) > 0.5f) {
            mode = verticalMode(page, step)
        }
        if (overscrolling && firstDrag) {
            // Only a pull starting at the document top can count travel before hit testing.
            if (mode == PageSwipeMode.PULL_TO_REFRESH) pull = (dy - step).coerceAtLeast(0f)
            firstDrag = false
        }
    }

    fun drag(page: Page, step: Float) {
        check(overscrolling)
        val atUpperVisual = mode != PageSwipeMode.OVERSCROLL_BOTTOM
        val stillAtEdge = if (atUpperVisual) page.atTop else page.atBottom
        if (!stillAtEdge) {
            mode = PageSwipeMode.PAGE_SCROLLING
            refreshEligible = false
            pull = 0f
            return
        }
        pull += step
        if (atUpperVisual && pull < -density) {
            mode = if (page.atBottom) PageSwipeMode.OVERSCROLL_BOTTOM else PageSwipeMode.PAGE_SCROLLING
        } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM && pull > density) {
            mode = if (page.atTop) topMode() else PageSwipeMode.PAGE_SCROLLING
        }
        if (!overscrolling) pull = 0f
    }
}
