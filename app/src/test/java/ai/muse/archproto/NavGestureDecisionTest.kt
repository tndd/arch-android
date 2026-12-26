package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavGestureDecisionTest {

    @Test
    fun rightEdge_goesForwardWhenEnabledAndCanGoForward() {
        assertEquals(
            NavGestureDirection.FORWARD,
            NavGestureDecision.resolveDirection(
                isRightEdge = true,
                rightEdgeForwardEnabled = true,
                canGoBack = true,
                canGoForward = true,
                hasBlockingOverlay = false
            )
        )
    }

    @Test
    fun rightEdge_fallsBackToBackWhenCannotGoForwardOrDisabled() {
        assertEquals(
            NavGestureDirection.BACKWARD,
            NavGestureDecision.resolveDirection(
                isRightEdge = true,
                rightEdgeForwardEnabled = true,
                canGoBack = true,
                canGoForward = false,
                hasBlockingOverlay = false
            )
        )
        assertEquals(
            NavGestureDirection.BACKWARD,
            NavGestureDecision.resolveDirection(
                isRightEdge = true,
                rightEdgeForwardEnabled = false,
                canGoBack = true,
                canGoForward = true,
                hasBlockingOverlay = false
            )
        )
    }

    @Test
    fun leftEdge_alwaysGoesBack_andOverlaysBlockNavigationPeek() {
        assertEquals(
            NavGestureDirection.BACKWARD,
            NavGestureDecision.resolveDirection(
                isRightEdge = false,
                rightEdgeForwardEnabled = true,
                canGoBack = true,
                canGoForward = true,
                hasBlockingOverlay = false
            )
        )
        assertNull(
            NavGestureDecision.resolveDirection(
                isRightEdge = false,
                rightEdgeForwardEnabled = true,
                canGoBack = true,
                canGoForward = true,
                hasBlockingOverlay = true
            )
        )
    }
}
