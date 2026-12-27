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

    private fun PageGesture.confirmProbe(mask: Int?) {
        val sequence = requireNotNull(beginScrollProbe(page.scrollY))
        acceptScrollProbe(sequence, mask)
    }

    private fun PageGesture.vertical(dy: Float, step: Float = dy, translation: Float = 0f) {
        resolve(page, 0f, dy, step, translation, 800f)
        if (overscrolling) drag(page, step)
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
        current.confirmProbe(PageScrollProbe.FLAG_HAS_INNER_SCROLLER)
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
        gesture.confirmProbe(0)
        gesture.vertical(270f, 20f)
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
        assertTrue(gesture.allowsRootMomentum)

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
        page.scrollY = 500
        page.atTop = false
        page.atBottom = true
        val second = requireNotNull(gesture.beginScrollProbe(page.scrollY))
        gesture.acceptScrollProbe(first, 0)
        gesture.vertical(-30f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertFalse(gesture.allowsRootMomentum)
        gesture.acceptScrollProbe(second, PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        gesture.vertical(-50f, -20f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertFalse(gesture.consumesWebTouch)
    }

    @Test
    fun innerAndOpaqueOwnersStayInWebViewAndCannotTriggerRootMomentum() {
        page.atBottom = true
        for (mask in listOf(null, PageScrollProbe.FLAG_HAS_INNER_SCROLLER)) {
            page.scrollY = 0
            val gesture = start(mask = null)
            gesture.confirmProbe(mask)
            gesture.vertical(-40f)
            assertFalse(gesture.overscrolling)
            assertFalse(gesture.consumesWebTouch)
            assertFalse(gesture.allowsRootMomentum)
            page.scrollY = 10
            assertEquals(null, gesture.beginScrollProbe(page.scrollY))
        }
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
            gesture.beginScrollProbe(page.scrollY)?.let { gesture.acceptScrollProbe(it, 0) }
            gesture.vertical(140f)
            assertEquals(PageSwipeMode.IGNORED, gesture.mode)
            assertFalse(gesture.armed)
        }
    }
}
