package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpringMotionTest {

    @Test
    fun rubberBand_isSymmetricMonotonicAndResistant() {
        assertEquals(0f, SpringMotion.rubberBand(0f, 500f), 1e-4f)

        val small = SpringMotion.rubberBand(50f, 500f)
        val medium = SpringMotion.rubberBand(200f, 500f)
        val large = SpringMotion.rubberBand(1000f, 500f)

        assertTrue("small pull should move noticeably less than raw offset", small in 1f..50f)
        assertTrue("medium pull > small pull", medium > small)
        assertTrue("large pull > medium pull", large > medium)
        assertTrue("resistance must approach dimension asymptotically", large < 500f)

        // Odd symmetry for top vs bottom overscroll
        assertEquals(-medium, SpringMotion.rubberBand(-200f, 500f), 1e-4f)
    }

    @Test
    fun springInterpolator_hitsEndpointsAndOvershootsSubtly() {
        val spring = SpringMotion.bounceBack
        assertEquals(0f, spring.getInterpolation(0f), 1e-4f)
        assertEquals(1f, spring.getInterpolation(1f), 1e-4f)

        val samples = (1..40).map { spring.getInterpolation(it / 40f) }
        assertTrue("underdamped spring should subtly overshoot past 1.0", samples.any { it > 1.01f })
    }

    @Test
    fun overscrollSettle_isSofterThanBounceBack() {
        val settle = SpringMotion.overscrollSettle
        assertEquals(0f, settle.getInterpolation(0f), 1e-4f)
        assertEquals(1f, settle.getInterpolation(1f), 1e-4f)

        val settlePeak = (1..50).maxOf { settle.getInterpolation(it / 50f) }
        val bouncePeak = (1..50).maxOf { SpringMotion.bounceBack.getInterpolation(it / 50f) }
        assertTrue(
            "overscrollSettle ($settlePeak) should overshoot less harshly than bounceBack ($bouncePeak)",
            settlePeak <= bouncePeak
        )
    }
}
