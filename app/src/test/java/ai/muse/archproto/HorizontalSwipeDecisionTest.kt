package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorizontalSwipeDecisionTest {

    @Test
    fun commitsWhenDistanceReachesThresholdEvenAtZeroVelocity() {
        assertTrue(
            HorizontalSwipeDecision.shouldCommit(
                travelPx = 120f,
                velocityPxPerSec = 0f,
                distanceThresholdPx = 120f,
                minFlingDistancePx = 28f,
                flingVelocityPxPerSec = 650f
            )
        )
    }

    @Test
    fun commitsOnFastFlingPastMinDistance() {
        assertTrue(
            HorizontalSwipeDecision.shouldCommit(
                travelPx = 40f,
                velocityPxPerSec = 900f,
                distanceThresholdPx = 160f,
                minFlingDistancePx = 28f,
                flingVelocityPxPerSec = 650f
            )
        )
    }

    @Test
    fun cancelsOnShortSlowDragOrStrongReverseFling() {
        assertFalse(
            HorizontalSwipeDecision.shouldCommit(
                travelPx = 40f,
                velocityPxPerSec = 200f,
                distanceThresholdPx = 160f,
                minFlingDistancePx = 28f,
                flingVelocityPxPerSec = 650f
            )
        )
        assertFalse(
            HorizontalSwipeDecision.shouldCommit(
                travelPx = 200f,
                velocityPxPerSec = -800f,
                distanceThresholdPx = 160f,
                minFlingDistancePx = 28f,
                flingVelocityPxPerSec = 650f
            )
        )
        assertFalse(
            HorizontalSwipeDecision.shouldCommit(
                travelPx = 10f,
                velocityPxPerSec = 1200f,
                distanceThresholdPx = 160f,
                minFlingDistancePx = 28f,
                flingVelocityPxPerSec = 650f
            )
        )
    }
}
