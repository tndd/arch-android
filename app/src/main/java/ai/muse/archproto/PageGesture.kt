package ai.muse.archproto

import kotlin.math.abs

/** 1回のタッチ操作の状態。DOMの応答も開始時のインスタンスだけに反映する。 */
internal class PageGesture(
    private val density: Float,
    private val startScrollY: Int,
    private val wasHolding: Boolean,
    blocked: Boolean
) {
    var mode = if (blocked) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
        private set
    private var scrollMask: Int? = null
    private var requestedScrollY: Int? = null
    private var confirmedScrollY: Int? = null
    private var probeSequence = 0
    private var ambiguousScroller = false
    private var sidebarOpened = false
    private var pull = 0f
    private val trigger = 104 * density
    private var refreshThreshold = trigger + if (wasHolding) 32 * density else 0f

    val overscrolling get() = mode == PageSwipeMode.PULL_TO_REFRESH || mode == PageSwipeMode.OVERSCROLL_BOTTOM
    // Bottom bounce is passive. Only pull-to-refresh may cancel the WebView's touch stream.
    val consumesWebTouch get() = mode == PageSwipeMode.PULL_TO_REFRESH
    val allowsRootMomentum get() = !ambiguousScroller && PageScrollProbe.isKnownRoot(scrollMask)
    val observingPage get() = mode == PageSwipeMode.UNDECIDED || mode == PageSwipeMode.PAGE_SCROLLING
    val refreshEligible = startScrollY <= (8 * density).toInt()
    val armed get() = mode == PageSwipeMode.PULL_TO_REFRESH && refreshEligible && pull >= refreshThreshold
    val progress get() = (pull / refreshThreshold).coerceIn(0f, 1f)
    val offset get() = when (mode) {
        PageSwipeMode.PULL_TO_REFRESH -> pull.coerceAtLeast(0f)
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

    // ページ本体の端と、指の下の要素の両方を確認する。
    interface Page {
        val scrollY: Int
        val atTop: Boolean
        val atBottom: Boolean
        val newTabBlocked: Boolean
    }

    /** Query again at the newly reached native offset, never reuse the DOWN snapshot. */
    fun beginScrollProbe(scrollY: Int): Int? {
        if (ambiguousScroller || requestedScrollY == scrollY) return null
        requestedScrollY = scrollY
        confirmedScrollY = null
        scrollMask = null
        return ++probeSequence
    }

    fun acceptScrollProbe(sequence: Int, mask: Int?) {
        if (sequence != probeSequence) return
        scrollMask = mask
        confirmedScrollY = requestedScrollY
        // Once an inner/opaque scroll owner was found, do not let a subsequent
        // hit test elsewhere in the same touch stream override it.
        if (!PageScrollProbe.isKnownRoot(mask)) ambiguousScroller = true
    }

    private fun confirmedEdge(page: Page, direction: Int) =
        !ambiguousScroller && confirmedScrollY == page.scrollY &&
            PageScrollProbe.allowsOverscroll(scrollMask, direction)

    private fun canPull(page: Page) =
        page.atTop && confirmedEdge(page, PageScrollProbe.FLAG_CAN_SCROLL_UP)

    private fun canBounce(page: Page) =
        page.atBottom && confirmedEdge(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN)

    private fun verticalMode(page: Page, distance: Float) = when {
        distance > 0f && canPull(page) -> PageSwipeMode.PULL_TO_REFRESH
        distance < 0f && canBounce(page) -> PageSwipeMode.OVERSCROLL_BOTTOM
        else -> PageSwipeMode.PAGE_SCROLLING
    }

    /** 方向が決まった後も、通常スクロールから端への移行だけは監視する。 */
    fun resolve(page: Page, dx: Float, dy: Float, step: Float, translationY: Float, dimension: Float) {
        if (!observingPage) return
        if (mode == PageSwipeMode.UNDECIDED) {
            val slop = GestureThresholds.SWIPE_SLOP_DP * density
            val vertical = abs(dy) >= abs(dx)
            if (vertical && abs(dy) > 4 * density &&
                ((translationY > 1f && canPull(page)) || (translationY < -1f && canBounce(page)))
            ) {
                // 戻り途中のバウンドを、現在の表示位置から引き継ぐ。
                pull = SpringMotion.inverseRubberBand(translationY, dimension)
                if (translationY > 0f) {
                    mode = PageSwipeMode.PULL_TO_REFRESH
                    if (wasHolding) refreshThreshold = maxOf(trigger, pull + 32 * density)
                } else {
                    mode = PageSwipeMode.OVERSCROLL_BOTTOM
                }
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
        if (mode == PageSwipeMode.PULL_TO_REFRESH) refreshThreshold = trigger
    }

    /** 逆方向に1dpを超えたら、短いページでは反対端へ、それ以外ではWebViewへ戻す。 */
    fun drag(page: Page, step: Float) {
        check(overscrolling)
        // A dynamic page may gain scrollable content after an edge was confirmed.
        // Let the native scrolling path continue instead of keeping a latched bounce.
        if ((mode == PageSwipeMode.OVERSCROLL_BOTTOM && !canBounce(page)) ||
            (mode == PageSwipeMode.PULL_TO_REFRESH && !canPull(page))) {
            mode = PageSwipeMode.PAGE_SCROLLING
            pull = 0f
            return
        }
        pull += step
        if (mode == PageSwipeMode.PULL_TO_REFRESH && pull < -density) {
            mode = if (canBounce(page)) PageSwipeMode.OVERSCROLL_BOTTOM else PageSwipeMode.PAGE_SCROLLING
        } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM && pull > density) {
            mode = if (canPull(page)) PageSwipeMode.PULL_TO_REFRESH else PageSwipeMode.PAGE_SCROLLING
        }
        if (!overscrolling) pull = 0f
    }
}
