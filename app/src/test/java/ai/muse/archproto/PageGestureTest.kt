package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageGestureTest {
    private class Page(
        override var atTop: Boolean = true,
        override var atBottom: Boolean = false,
        override var scrollY: Int = 0,
        override var newTabBlocked: Boolean = false
    ) : PageGesture.Page

    private val page = Page()

    private fun start(holding: Boolean = false, mask: Int? = 0) =
        PageGesture(1f, page.scrollY, holding, blocked = false).apply {
            if (mask != null) confirmProbe(mask)
        }

    private val inner = PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_HAS_INNER_RANGE

    private fun PageGesture.confirmProbe(mask: Int?, nowMs: Long = 0L) {
        val sequence = requireNotNull(beginScrollProbe(page.scrollY, nowMs))
        acceptScrollProbe(sequence, mask?.let { PageScrollProbe.Snapshot(it, 0.0) }, nowMs)
    }

    private fun PageGesture.vertical(dy: Float, step: Float = dy, translation: Float = 0f, nowMs: Long = 0L) {
        resolve(page, 0f, dy, step, translation, 800f, nowMs)
        if (overscrolling) drag(page, step, nowMs)
    }

    @Test
    fun nativeResidualExcludesOrdinaryInRangeMotionAndIncludesZeroRange() {
        assertEquals(0, unconsumedScrollDelta(50, 30, 100))
        assertEquals(0, unconsumedScrollDelta(50, -20, 100))
        assertEquals(20, unconsumedScrollDelta(90, 30, 100))
        assertEquals(-25, unconsumedScrollDelta(5, -30, 100))
        assertEquals(12, unconsumedScrollDelta(0, 12, 0))
        assertEquals(-12, unconsumedScrollDelta(0, -12, 0))
    }

    @Test
    fun initialInnerSnapshotDoesNotAuthorizeBounceBeforeLiveMoveProbe() {
        page.atBottom = true
        val gesture = start(mask = null)
        val sequence = requireNotNull(gesture.beginScrollProbe(0, 0L, capture = true))
        gesture.acceptScrollProbe(sequence, PageScrollProbe.Snapshot(PageScrollProbe.FLAG_HAS_INNER_SCROLLER, 0.0))
        gesture.vertical(-40f)
        assertFalse(gesture.overscrolling)
        gesture.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN, nowMs = 80L)
        gesture.vertical(-60f, -20f, nowMs = 81L)
        assertFalse(gesture.overscrolling)
    }

    @Test
    fun rootResidualCannotOverrideGrowingInnerRange() {
        page.atBottom = true
        val gesture = start(mask = null)
        val down = requireNotNull(gesture.beginScrollProbe(0, 0, capture = true))
        val direction = PageScrollProbe.FLAG_CAN_SCROLL_DOWN
        gesture.recordNativeResidual(direction, 1)
        gesture.vertical(-30f, nowMs = 2)
        assertFalse(gesture.overscrolling)
        gesture.acceptScrollProbe(down, PageScrollProbe.Snapshot(PageScrollProbe.FLAG_HAS_INNER_SCROLLER, 0.0), 3)
        gesture.recordNativeResidual(direction, 20)
        gesture.vertical(-50f, -20f, nowMs = 21)
        assertFalse(gesture.overscrolling)
        gesture.confirmProbe(inner or direction, 80)
        gesture.recordNativeResidual(direction, 90)
        gesture.vertical(-70f, -20f, nowMs = 91)
        assertFalse(gesture.overscrolling)
        gesture.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_UP, 160)
        gesture.vertical(-90f, -20f, nowMs = 161)
        assertEquals(-20f, gesture.offset, 0f)
        assertFalse(gesture.consumesWebTouch)
    }

    @Test
    fun delayedHitTestCannotStealNestedScrollOrAffectNextTouch() {
        page.atBottom = true
        val previous = start(mask = null)
        previous.vertical(-40f, translation = -20f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, previous.mode)
        val current = start(mask = null)
        previous.confirmProbe(0)
        current.vertical(-30f)
        assertFalse(current.overscrolling)
        current.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        current.vertical(-50f, -20f)
        assertFalse(current.overscrolling)
    }

    @Test
    fun confirmedEdgeTakesOverOnlyRemainingMovement() {
        page.atTop = false
        page.scrollY = 200
        val gesture = start(mask = PageScrollProbe.FLAG_CAN_SCROLL_UP)
        gesture.vertical(150f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        page.scrollY = 0
        page.atTop = true
        gesture.vertical(250f, 100f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        // The initial probe said scrollable. Root movement alone is no longer edge evidence.
        gesture.confirmProbe(0, 80L)
        gesture.vertical(270f, 20f, nowMs = 81L)
        assertEquals(20f, gesture.offset, 0f)
        assertFalse(gesture.armed)
    }

    @Test
    fun refreshArmsAtThresholdAndDisarmsOnReversal() {
        val gesture = start()
        gesture.vertical(103f)
        assertFalse(gesture.armed)
        gesture.drag(page, 1f)
        assertTrue(gesture.armed)
        assertEquals(1f, gesture.progress, 0f)
        gesture.drag(page, -52f)
        assertFalse(gesture.armed)
        assertEquals(0.5f, gesture.progress, 0f)
        gesture.drag(page, -53f)
        assertTrue(gesture.overscrolling)
        assertEquals(0f, gesture.offset, 0f)
        gesture.drag(page, -1f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
    }

    @Test
    fun delayedProbePreservesPullButCannotStartOneOrOverrideNewScrollRoom() {
        val gesture = start()
        gesture.vertical(90f)
        val pending = requireNotNull(gesture.beginScrollProbe(0, 350))
        gesture.drag(page, 20f, 350)
        assertEquals(110f, gesture.offset, 0f)
        assertTrue(gesture.armed)
        gesture.drag(page, -15f, 360)
        assertFalse(gesture.armed)
        assertEquals(95f, gesture.offset, 0f)
        gesture.acceptScrollProbe(pending, PageScrollProbe.Snapshot(inner or PageScrollProbe.FLAG_CAN_SCROLL_UP, 60.0), 370)
        gesture.drag(page, 5f, 371)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertEquals(0f, gesture.offset, 0f)

        val freshTouch = start()
        freshTouch.vertical(130f, nowMs = 350)
        assertFalse(freshTouch.overscrolling)
    }

    @Test
    fun heldInnerTopKeepsItsOffsetWithoutAcquiringRefresh() {
        val gesture = start(mask = inner)
        gesture.vertical(60f)
        gesture.drag(page, 70f, 350)
        assertEquals(130f, gesture.offset, 0f)
        assertFalse(gesture.consumesWebTouch)
        assertFalse(gesture.armed)
    }

    @Test
    fun catchingRefreshHoldRequiresAdditionalPull() {
        val gesture = start(holding = true)
        val translation = SpringMotion.rubberBand(120f, 800f)
        gesture.vertical(20f, translation = translation)
        assertEquals(140f, gesture.offset, 0.01f)
        assertFalse(gesture.armed)
        gesture.drag(page, 13f)
        assertTrue(gesture.armed)
        gesture.ignore()
        assertFalse(gesture.armed)
        assertFalse(gesture.overscrolling)
    }

    @Test
    fun bottomBounceDoesNotOwnWebViewTouchAndEndsWhenPageGrows() {
        page.atTop = false
        page.atBottom = true
        val gesture = start()
        gesture.vertical(-40f)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
        assertEquals(-40f, gesture.offset, 0f)
        assertFalse(gesture.consumesWebTouch)
        assertTrue(gesture.lastSnapshot(0) != null)

        // A new batch of content arrives while the finger is still down.
        page.atBottom = false
        gesture.drag(page, -20f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertFalse(gesture.consumesWebTouch)
        assertEquals(0f, gesture.offset, 0f)
    }

    @Test
    fun scrolledRootRequiresNewProbeAndIgnoresLateOldResponse() {
        page.atBottom = false
        val gesture = start(mask = null)
        val first = requireNotNull(gesture.beginScrollProbe(page.scrollY))
        assertEquals(null, gesture.beginScrollProbe(page.scrollY, 500L))
        gesture.acceptScrollProbe(first, null, 0L)
        page.scrollY = 500
        page.atTop = false
        page.atBottom = true
        val second = requireNotNull(gesture.beginScrollProbe(page.scrollY, 121L))
        gesture.acceptScrollProbe(first, PageScrollProbe.Snapshot(0, 0.0), 121L)
        gesture.vertical(-30f, nowMs = 121L)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertEquals(null, gesture.lastSnapshot(121L))
        gesture.acceptScrollProbe(second, PageScrollProbe.Snapshot(PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 500.0), 122L)
        gesture.vertical(-50f, -20f, nowMs = 123L)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertFalse(gesture.consumesWebTouch)
    }

    @Test
    fun liveInnerScrollFromMiddleToBottomBouncesWithoutOwningTouch() {
        // Native root never moved. Its lack of range cannot prove the inner edge.
        page.atBottom = true
        val gesture = start(mask = inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        gesture.vertical(-40f)
        assertFalse(gesture.overscrolling)
        gesture.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_UP, nowMs = 80L)
        gesture.vertical(-65f, -25f, nowMs = 81L)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
        assertEquals(-25f, gesture.offset, 0f)
        assertFalse(gesture.consumesWebTouch)
        gesture.drag(page, 30f, 82L)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
    }

    @Test
    fun nativeRootResidualCannotOverrideLiveInnerScrollRoom() {
        page.atBottom = true
        val gesture = start(mask = null)
        val request = requireNotNull(gesture.beginScrollProbe(0, 0L, capture = true))
        gesture.acceptScrollProbe(request, PageScrollProbe.Snapshot(inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 300.0, 300.0, 1300.0))
        gesture.recordNativeResidual(PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 20L)
        gesture.vertical(-100f, nowMs = 21L)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertFalse(gesture.overscrolling)
        gesture.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_UP, 80L)
        gesture.vertical(-120f, -20f, nowMs = 81L)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
    }

    @Test
    fun potentialWrapperNeedsLiveMoveBeforeRootRefreshCanOwnTouch() {
        val gesture = start(mask = null)
        val request = requireNotNull(gesture.beginScrollProbe(0, 0L, capture = true))
        gesture.acceptScrollProbe(request, PageScrollProbe.Snapshot(
            PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 0.0))
        gesture.recordNativeResidual(PageScrollProbe.FLAG_CAN_SCROLL_UP, 20L)
        gesture.vertical(150f, nowMs = 21L)
        assertFalse(gesture.consumesWebTouch)
        assertFalse(gesture.armed)
        gesture.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_UP, 80L)
        gesture.vertical(170f, 20f, nowMs = 81L)
        assertFalse(gesture.consumesWebTouch)
        assertFalse(gesture.armed)
    }

    @Test
    fun innerTopBounceIsVisualOnlyEvenWhenRootAtTop() {
        val gesture = start(mask = inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        gesture.vertical(150f)
        assertEquals(PageSwipeMode.OVERSCROLL_TOP, gesture.mode)
        assertEquals(150f, gesture.offset, 0f)
        assertFalse(gesture.armed)
        assertFalse(gesture.consumesWebTouch)
    }

    @Test
    fun growingInnerContentReleasesVisualBounceWithoutTouchOwnership() {
        page.atBottom = true
        val gesture = start(mask = inner or PageScrollProbe.FLAG_CAN_SCROLL_UP)
        gesture.vertical(-40f)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
        gesture.confirmProbe(inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN, nowMs = 80L)
        gesture.drag(page, -20f, 81L)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertEquals(0f, gesture.offset, 0f)
        assertFalse(gesture.consumesWebTouch)
    }

    @Test
    fun emptyWrapperDoesNotPermanentlyDisableAConfirmedRootEdge() {
        page.atBottom = true
        val gesture = start(mask = PageScrollProbe.FLAG_HAS_INNER_SCROLLER)
        gesture.vertical(-40f)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
        assertFalse(gesture.consumesWebTouch)
    }

    @Test
    fun potentialWrapperAroundScrollingRootPreservesRefreshOwnership() {
        val gesture = start(mask = PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        gesture.vertical(150f)
        assertEquals(PageSwipeMode.PULL_TO_REFRESH, gesture.mode)
        assertTrue(gesture.armed)
    }

    @Test
    fun probeRequestsCoalesceInMiddleAndBecomeMoreFrequentNearAnEdge() {
        val gesture = start(mask = null)
        val initial = requireNotNull(gesture.beginScrollProbe(0, 0L, true))
        assertFalse(gesture.shouldRefreshProbe(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN, -100f, 400L))
        assertEquals(null, gesture.beginScrollProbe(0, 400L))
        gesture.acceptScrollProbe(initial, PageScrollProbe.Snapshot(inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 0.0, 0.0, 3000.0), 10L)
        assertFalse(gesture.shouldRefreshProbe(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN, -100f, 100L))
        assertTrue(gesture.shouldRefreshProbe(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN, -100f, 220L))
        val next = requireNotNull(gesture.beginScrollProbe(0, 220L))
        gesture.acceptScrollProbe(next, PageScrollProbe.Snapshot(inner or PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 2980.0, 2980.0, 20.0), 221L)
        assertFalse(gesture.shouldRefreshProbe(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN, -10f, 260L))
        assertTrue(gesture.shouldRefreshProbe(page, PageScrollProbe.FLAG_CAN_SCROLL_DOWN, -10f, 300L))
    }

    @Test
    fun opaqueOwnerRequiresRecentNativeResidualNotAnAssumedEdge() {
        page.atBottom = true
        val gesture = start(mask = null)
        gesture.confirmProbe(null)
        gesture.vertical(-40f)
        assertFalse(gesture.overscrolling)
        gesture.recordNativeResidual(PageScrollProbe.FLAG_CAN_SCROLL_DOWN, 40L)
        gesture.vertical(-70f, -30f, nowMs = 41L)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
        assertFalse(gesture.consumesWebTouch)
        // The evidence expires if further scroll movement changes the situation.
        gesture.drag(page, -10f, 250L)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
    }

    @Test
    fun shortPageCrossesDirectlyBetweenEdges() {
        page.atBottom = true
        val gesture = start()
        gesture.vertical(120f)
        gesture.drag(page, -150f)
        assertEquals(PageSwipeMode.OVERSCROLL_BOTTOM, gesture.mode)
        assertEquals(-30f, gesture.offset, 0f)
        assertFalse(gesture.armed)
        gesture.drag(page, 50f)
        assertEquals(PageSwipeMode.PULL_TO_REFRESH, gesture.mode)
        assertEquals(20f, gesture.offset, 0f)
        assertTrue(gesture.consumesWebTouch)
    }

    @Test
    fun reversingBottomBounceResumesPageScroll() {
        page.atTop = false
        page.atBottom = true
        val gesture = start()
        gesture.vertical(-30f)
        gesture.drag(page, 32f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertEquals(0f, gesture.offset, 0f)
    }

    @Test
    fun horizontalGestureOpensSidebarOnceAndRespectsNewTabGuard() {
        val right = start()
        right.resolve(page, 81f, 10f, 10f, 0f, 800f)
        assertFalse(right.shouldOpenSidebar(80f))
        assertTrue(right.shouldOpenSidebar(81f))
        assertFalse(right.shouldOpenSidebar(90f))
        val left = start()
        left.resolve(page, -30f, 0f, 0f, 0f, 800f)
        assertEquals(PageSwipeMode.NEW_PAGE_DRAG, left.mode)
        page.newTabBlocked = true
        val blocked = start()
        blocked.resolve(page, -30f, 0f, 0f, 0f, 800f)
        assertEquals(PageSwipeMode.IGNORED, blocked.mode)
    }

    @Test
    fun lateConfirmationAllowsEdgeWithinSameDrag() {
        val gesture = start(mask = null)
        gesture.vertical(35f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        gesture.confirmProbe(0)
        gesture.vertical(55f, step = 20f)
        assertEquals(PageSwipeMode.PULL_TO_REFRESH, gesture.mode)
        assertEquals(20f, gesture.offset, 0f)
    }

    @Test
    fun blockedOrMultiTouchGestureCannotResume() {
        val blocked = PageGesture(1f, 0, wasHolding = false, blocked = true)
        val interrupted = start()
        interrupted.vertical(110f)
        interrupted.ignore()
        for (gesture in listOf(blocked, interrupted)) {
            // Late responses must not re-enable an ignored touch.
            gesture.beginScrollProbe(page.scrollY, 80L)?.let {
                gesture.acceptScrollProbe(it, PageScrollProbe.Snapshot(0, 0.0), 80L)
            }
            gesture.vertical(140f)
            assertEquals(PageSwipeMode.IGNORED, gesture.mode)
            assertFalse(gesture.armed)
        }
    }
}
