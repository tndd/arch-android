package ai.muse.archproto

import org.junit.Assert.*
import org.junit.Test

class PageGestureTest {
    private fun start(top: Boolean = true) = PageGesture(1f, top, blocked = false)

    private fun PageGesture.vertical(dy: Float, top: Boolean = true, root: Boolean = true) =
        move(0f, dy, top, root, newTabBlocked = false)

    @Test
    fun samePullDistanceAcrossProbeDelaysAndStepSizes() {
        for (steps in listOf(2, 8, 32)) for (distance in listOf(100f, 104f, 130f)) {
            val gesture = start()
            for (i in 1..steps) {
                gesture.vertical(distance * i / steps, root = i == steps)
                if (i < steps) assertFalse(gesture.pulling)
            }
            assertTrue(gesture.pulling)
            assertEquals(distance >= 104, gesture.armed)
        }
    }

    @Test
    fun scrollAndUnknownOwnerNeverRefresh() {
        val middle = start(top = false)
        middle.vertical(200f)
        assertFalse(middle.pulling)
        val inner = start()
        inner.vertical(200f, root = false)
        assertFalse(inner.pulling)
        val upward = start()
        upward.vertical(-150f)
        assertEquals(PageSwipeMode.PAGE_SCROLLING, upward.mode)
        upward.vertical(150f)
        assertFalse(upward.pulling)
    }

    @Test
    fun reversalDisarmsThenReturnsToWebView() {
        val gesture = start()
        gesture.vertical(130f)
        assertTrue(gesture.armed)
        gesture.vertical(52f)
        assertEquals(0.5f, gesture.progress, 0.001f)
        assertFalse(gesture.armed)
        gesture.vertical(0f)
        assertFalse(gesture.pulling)
        gesture.vertical(150f)
        assertFalse(gesture.armed)
    }

    @Test
    fun leavingTopOrChangingDocumentCancelsPull() {
        for (top in listOf(true, false)) {
            val gesture = start()
            gesture.vertical(110f)
            gesture.vertical(120f, top = top, root = !top)
            assertFalse(gesture.pulling)
        }
    }

    @Test
    fun horizontalGestureOpensSidebarOnceAndRespectsNewTabGuard() {
        val right = start()
        right.move(81f, 10f, true, true, false)
        assertFalse(right.shouldOpenSidebar(80f))
        assertTrue(right.shouldOpenSidebar(81f))
        assertFalse(right.shouldOpenSidebar(90f))
        val left = start()
        left.move(-30f, 0f, true, true, false)
        assertEquals(PageSwipeMode.NEW_PAGE_DRAG, left.mode)
        val blocked = start()
        blocked.move(-30f, 0f, true, true, true)
        assertEquals(PageSwipeMode.IGNORED, blocked.mode)
    }

    @Test
    fun multiTouchCannotResumeRefresh() {
        val gesture = start()
        gesture.vertical(120f)
        gesture.ignore()
        gesture.vertical(150f)
        assertFalse(gesture.armed)
        assertEquals(PageSwipeMode.IGNORED, gesture.mode)
    }

    @Test
    fun releaseBelowTriggerAfterOvershootDisarmsRefresh() {
        val gesture = start()
        gesture.vertical(108f)
        assertTrue(gesture.armed)
        gesture.vertical(100f)
        assertTrue(gesture.pulling)
        assertFalse(gesture.armed)
    }

    private fun asking() = PageGesture(1f, startedAtTop = false, blocked = false, asksPage = true)

    private fun PageGesture.horizontal(dx: Float) = move(dx, 0f, false, false, newTabBlocked = false)

    @Test
    fun horizontalSwipeWaitsForThePageBeforeStarting() {
        val gesture = asking()
        gesture.horizontal(15f)
        assertEquals(PageSwipeMode.ASKING_PAGE, gesture.mode)
        assertFalse(gesture.readyToAsk(15f))
        gesture.horizontal(30f)
        assertTrue(gesture.readyToAsk(30f))
        assertEquals(1, gesture.direction)
        assertTrue(gesture.answer(claimed = false))
        assertEquals(PageSwipeMode.OPEN_SIDEBAR, gesture.mode)
    }

    @Test
    fun claimedSwipeStaysWithThePage() {
        val gesture = asking()
        gesture.horizontal(-30f)
        assertEquals(-1, gesture.direction)
        assertFalse(gesture.answer(claimed = true))
        assertEquals(PageSwipeMode.IGNORED, gesture.mode)
        // 遅れて届いた返事は使わない。
        assertFalse(gesture.answer(claimed = false))
        assertEquals(PageSwipeMode.IGNORED, gesture.mode)
    }

    @Test
    fun blockedNewTabSwipeDoesNotAskThePage() {
        val gesture = asking()
        gesture.move(-30f, 0f, false, false, newTabBlocked = true)
        assertEquals(PageSwipeMode.IGNORED, gesture.mode)
    }
}
