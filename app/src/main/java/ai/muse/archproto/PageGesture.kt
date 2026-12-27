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
    private val startScrollY: Int,
    private val wasHolding: Boolean,
    blocked: Boolean
) {
    var mode = if (blocked) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
        private set
    private var snapshot: PageScrollProbe.Snapshot? = null
    private var requestedScrollY: Int? = null
    private var confirmedScrollY: Int? = null
    private var requestedAtMs = Long.MIN_VALUE
    private var confirmedAtMs = Long.MIN_VALUE
    private var probeSequence = 0
    private var probePending = false
    private var requestedCapture = false
    private var confirmedFromMove = false
    private var travelledCss = 0f
    private var movementDirection = 0
    private var residualDirection = 0
    private var residualAtMs = Long.MIN_VALUE
    private var sidebarOpened = false
    private var pull = 0f
    private val trigger = 104 * density
    private var refreshThreshold = trigger + if (wasHolding) 32 * density else 0f

    val hasPendingProbe get() = probePending
    val hasKnownInnerOwner get() = PageScrollProbe.hasInnerRange(snapshot?.mask)
    val overscrolling get() = mode == PageSwipeMode.PULL_TO_REFRESH ||
        mode == PageSwipeMode.OVERSCROLL_TOP || mode == PageSwipeMode.OVERSCROLL_BOTTOM
    // Both visual edges are passive. Only actual root pull-to-refresh owns touch.
    val consumesWebTouch get() = mode == PageSwipeMode.PULL_TO_REFRESH
    val observingPage get() = mode == PageSwipeMode.UNDECIDED || mode == PageSwipeMode.PAGE_SCROLLING
    val refreshEligible = startScrollY <= (8 * density).toInt()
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

    // ページ本体の端と、指の下の要素の両方を確認する。
    interface Page {
        val scrollY: Int
        val atTop: Boolean
        val atBottom: Boolean
        val newTabBlocked: Boolean
    }

    /** Re-read the same DOM chain during a drag, even while native root Y stays fixed. */
    fun beginScrollProbe(scrollY: Int, nowMs: Long = 0L, capture: Boolean = false): Int? {
        if (probePending) return null
        if (requestedScrollY != null && nowMs - requestedAtMs < PROBE_INTERVAL_MS) return null
        requestedScrollY = scrollY
        requestedAtMs = nowMs
        requestedCapture = capture
        travelledCss = 0f
        probePending = true
        return ++probeSequence
    }

    fun acceptScrollProbe(sequence: Int, result: PageScrollProbe.Snapshot?, nowMs: Long = 0L) {
        if (sequence != probeSequence) return
        probePending = false
        snapshot = result
        confirmedScrollY = requestedScrollY
        confirmedAtMs = nowMs
        confirmedFromMove = !requestedCapture
    }

    fun lastSnapshot(nowMs: Long, maxAgeMs: Long = PROBE_MAX_AGE_MS): PageScrollProbe.Snapshot? =
        snapshot?.takeIf { nowMs - confirmedAtMs in 0..maxAgeMs }

    /** Coalesce MOVE work. Root scroll uses native range; inner work is near-edge biased. */
    fun shouldRefreshProbe(page: Page, direction: Int, stepPx: Float, nowMs: Long): Boolean {
        travelledCss += abs(stepPx) / density.coerceAtLeast(0.1f)
        val reversed = movementDirection != 0 && movementDirection != direction
        movementDirection = direction
        if (probePending) return false
        if (nowMs - requestedAtMs < PROBE_INTERVAL_MS) return false
        // An inaccessible DOM is not polled: native residual is its evidence.
        val latest = snapshot ?: return false
        if (PageScrollProbe.isKnownRoot(latest.mask)) return atNativeEdge(page, direction)
        val remaining = latest.remaining(direction)
        return reversed || overscrolling ||
            remaining <= travelledCss + 60f ||
            (nowMs - requestedAtMs >= PROBE_FAR_INTERVAL_MS && travelledCss >= 36f)
    }

    fun recordNativeResidual(direction: Int, nowMs: Long) {
        residualDirection = direction
        residualAtMs = nowMs
    }

    private fun atNativeEdge(page: Page, direction: Int) =
        if (direction == PageScrollProbe.FLAG_CAN_SCROLL_UP) page.atTop else page.atBottom

    private val pullingTop get() = consumesWebTouch || mode == PageSwipeMode.OVERSCROLL_TOP

    // A pause between MOVEs can outlive the probe. Keep an established pull
    // while waiting for the next sample. New gestures and reversals still
    // need fresh evidence, and any new result replaces the old one.
    private fun edgeSnapshot(direction: Int, nowMs: Long) =
        if (pullingTop && direction == PageScrollProbe.FLAG_CAN_SCROLL_UP) snapshot else lastSnapshot(nowMs)

    private fun canEdge(page: Page, direction: Int, nowMs: Long): Boolean {
        val nativeEvidence = residualDirection == direction &&
            nowMs - residualAtMs in 0..PROBE_MAX_AGE_MS &&
            atNativeEdge(page, direction) && residualAtMs >= confirmedAtMs
        val confirmed = edgeSnapshot(direction, nowMs)?.takeIf { confirmedScrollY == page.scrollY }
        // Chromium can latch a stationary root before an empty inner list grows.
        // Its residual cannot override a measurable (or pending) DOM chain.
        if (snapshot == null) return !probePending && confirmedScrollY != null && nativeEvidence
        if (confirmed != null) {
            if (!PageScrollProbe.allowsOverscroll(confirmed.mask, direction)) return false
            // A potential/real inner chain may grow or move immediately after
            // DOWN. Require a live MOVE sample before first visual takeover.
            if (!PageScrollProbe.isKnownRoot(confirmed.mask) && !confirmedFromMove) return false
            // The native range describes the root only. A real inner scroller
            // can reach its own edge even while the root still has range.
            return PageScrollProbe.hasInnerRange(confirmed.mask) || atNativeEdge(page, direction)
        }
        // Opaque DOM never gets an inferred edge from root range alone.
        return false
    }

    private fun canPull(page: Page, nowMs: Long) =
        canEdge(page, PageScrollProbe.FLAG_CAN_SCROLL_UP, nowMs)

    private fun canBounce(page: Page, nowMs: Long) =
        canEdge(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN, nowMs)

    private fun topMode(page: Page, nowMs: Long): PageSwipeMode {
        val mask = edgeSnapshot(PageScrollProbe.FLAG_CAN_SCROLL_UP, nowMs)?.mask
        // A vertically empty wrapper around a real scrolling document does
        // not change its scroll owner. Do not give an empty dynamic list or
        // a framed/script-owned touch root-refresh ownership.
        val rootOwner = PageScrollProbe.isKnownRoot(mask) ||
            (PageScrollProbe.isPotentialWrapperOnly(mask) && confirmedFromMove && !page.atBottom)
        return if (page.atTop && refreshEligible && confirmedScrollY == page.scrollY &&
            rootOwner && PageScrollProbe.allowsOverscroll(mask, PageScrollProbe.FLAG_CAN_SCROLL_UP)
        ) PageSwipeMode.PULL_TO_REFRESH else PageSwipeMode.OVERSCROLL_TOP
    }

    private fun verticalMode(page: Page, distance: Float, nowMs: Long) = when {
        distance > 0f && canPull(page, nowMs) -> topMode(page, nowMs)
        distance < 0f && canBounce(page, nowMs) -> PageSwipeMode.OVERSCROLL_BOTTOM
        else -> PageSwipeMode.PAGE_SCROLLING
    }

    private companion object {
        const val PROBE_INTERVAL_MS = 80L
        const val PROBE_FAR_INTERVAL_MS = 220L
        const val PROBE_MAX_AGE_MS = 200L
    }

    /** 方向が決まった後も、通常スクロールから端への移行だけは監視する。 */
    fun resolve(page: Page, dx: Float, dy: Float, step: Float, translationY: Float, dimension: Float,
                nowMs: Long = 0L) {
        if (!observingPage) return
        if (mode == PageSwipeMode.UNDECIDED) {
            val slop = GestureThresholds.SWIPE_SLOP_DP * density
            val vertical = abs(dy) >= abs(dx)
            if (vertical && abs(dy) > 4 * density &&
                ((translationY > 1f && canPull(page, nowMs)) || (translationY < -1f && canBounce(page, nowMs)))
            ) {
                // 戻り途中のバウンドを、現在の表示位置から引き継ぐ。
                pull = SpringMotion.inverseRubberBand(translationY, dimension)
                if (translationY > 0f) {
                    mode = topMode(page, nowMs)
                    if (wasHolding && consumesWebTouch) refreshThreshold = maxOf(trigger, pull + 32 * density)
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
                vertical && abs(dy) > slop -> verticalMode(page, dy, nowMs)
                abs(dx) > slop * 2.2f -> PageSwipeMode.PAGE_SCROLLING
                else -> PageSwipeMode.UNDECIDED
            }
        }
        if (mode == PageSwipeMode.PAGE_SCROLLING && abs(step) > 0.5f) {
            mode = verticalMode(page, step, nowMs)
        }
        if (mode == PageSwipeMode.PULL_TO_REFRESH) refreshThreshold = trigger
    }

    /** 逆方向に1dpを超えたら、短いページでは反対端へ、それ以外ではWebViewへ戻す。 */
    fun drag(page: Page, step: Float, nowMs: Long = 0L) {
        check(overscrolling)
        // A dynamic page may gain scrollable content after an edge was confirmed.
        // Let the native scrolling path continue instead of keeping a latched bounce.
        val atUpperVisual = pullingTop
        if ((mode == PageSwipeMode.OVERSCROLL_BOTTOM && !canBounce(page, nowMs)) ||
            (atUpperVisual && !canPull(page, nowMs)) ||
            (consumesWebTouch && topMode(page, nowMs) != PageSwipeMode.PULL_TO_REFRESH)) {
            mode = PageSwipeMode.PAGE_SCROLLING
            pull = 0f
            return
        }
        pull += step
        if (atUpperVisual && pull < -density) {
            mode = if (canBounce(page, nowMs)) PageSwipeMode.OVERSCROLL_BOTTOM else PageSwipeMode.PAGE_SCROLLING
        } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM && pull > density) {
            mode = if (canPull(page, nowMs)) topMode(page, nowMs) else PageSwipeMode.PAGE_SCROLLING
        }
        if (!overscrolling) pull = 0f
    }
}
