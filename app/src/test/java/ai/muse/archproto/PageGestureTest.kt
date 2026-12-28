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

    private fun start(holding: Boolean = false, root: Boolean = true) =
        PageGesture(1f, page.atTop, holding, blocked = false).apply {
            if (root) confirmOwner(PageScrollProbe.Owner.ROOT)
        }

    private fun PageGesture.vertical(dy: Float, step: Float = dy, translation: Float = 0f) {
        resolve(page, 0f, dy, step, translation, 800f)
        if (overscrolling) drag(page, step)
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
    fun samePullDistanceAcrossProbeDelaysAndStepSizes() {
        for (steps in listOf(2, 8, 32)) for (distance in listOf(100f, 104f, 130f)) {
            val gesture = start(root = false)
            val step = distance / steps
            for (i in 1..steps) {
                if (i == steps) gesture.confirmOwner(PageScrollProbe.Owner.ROOT)
                gesture.vertical(step * i, step)
                if (i < steps) assertFalse(gesture.consumesWebTouch)
            }
            assertEquals(distance, gesture.offset, 0.01f)
            assertEquals(distance >= 104, gesture.armed)
        }
    }

    @Test
    fun unknownInnerAndPendingWrapperCannotBounceOrReload() {
        page.atBottom = true
        for (owner in listOf(null, PageScrollProbe.Owner.WRAPPER)) {
            val g = start(root = false)
            g.confirmOwner(owner)
            g.vertical(150f)
            g.vertical(-150f, -300f)
            assertFalse(g.overscrolling)
            assertFalse(g.armed)
            assertFalse(g.canBounceOnFling)
        }
    }

    @Test
    fun arrivingAtTopNeverRefreshesOrCountsEarlierTravel() {
        page.atTop = false
        val g = start()
        g.vertical(200f)
        page.atTop = true
        g.vertical(215f, 15f)
        assertEquals(15f, g.offset, 0f)
        g.drag(page, 140f)
        assertFalse(g.consumesWebTouch)
        assertFalse(g.armed)
    }

    @Test
    fun containedRootAllowsVisualFeedbackOnly() {
        val g = start(root = false)
        g.confirmOwner(PageScrollProbe.Owner.CONTAINED)
        g.vertical(130f)
        assertTrue(g.overscrolling)
        assertFalse(g.consumesWebTouch)
        assertFalse(g.armed)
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

        // A new batch of content arrives while the finger is still down.
        page.atBottom = false
        gesture.drag(page, -20f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, gesture.mode)
        assertFalse(gesture.consumesWebTouch)
        assertEquals(0f, gesture.offset, 0f)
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
    fun blockedOrMultiTouchGestureCannotResume() {
        val blocked = PageGesture(1f, true, wasHolding = false, blocked = true)
        val interrupted = start()
        interrupted.vertical(110f)
        interrupted.ignore()
        for (gesture in listOf(blocked, interrupted)) {
            // Late responses must not re-enable an ignored touch.
            gesture.confirmOwner(PageScrollProbe.Owner.ROOT)
            gesture.vertical(140f)
            assertEquals(PageSwipeMode.IGNORED, gesture.mode)
            assertFalse(gesture.armed)
        }
    }
}
