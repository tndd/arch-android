package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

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
    fun inverseRubberBand_roundTripsExactly() {
        val dim = 800f
        for (raw in listOf(-420f, -120f, -15f, 0f, 15f, 120f, 420f)) {
            val visual = SpringMotion.rubberBand(raw, dim)
            val recovered = SpringMotion.inverseRubberBand(visual, dim)
            assertEquals("round-trip failed for raw=$raw", raw, recovered, 1e-3f)
        }
    }

    @Test
    fun criticallyDampedReturn_decaysMonotonicallyWithNoOvershoot() {
        val x0 = 180f
        var prev = x0
        for (step in 1..100) {
            val t = step * 0.01f
            val x = SpringMotion.evaluateCriticallyDamped(x0, 0f, t)
            assertTrue("must never cross 0 (got $x at t=$t)", x >= 0f)
            assertTrue("must decay monotonically (got $x after $prev at t=$t)", x <= prev + 1e-4f)
            prev = x
        }
        // Soft iOS pacing: still has gentle displacement at 150ms, virtually settled by 800ms.
        val at150ms = SpringMotion.evaluateCriticallyDamped(x0, 0f, 0.15f)
        val at800ms = SpringMotion.evaluateCriticallyDamped(x0, 0f, 0.80f)
        assertTrue("at 150ms should still be gliding softly ($at150ms)", at150ms > x0 * 0.45f)
        assertTrue("at 800ms should be nearly settled ($at800ms)", at800ms < x0 * 0.02f)
    }

    @Test
    fun criticallyDampedImpact_peaksSoftlyAtInverseOmegaAndNeverOvershoots() {
        val omega = SpringMotion.OVERSCROLL_OMEGA
        val expectedPeak = 60f
        val vEff = 2.7182817f * omega * expectedPeak
        val tPeak = 1f / omega

        val peakValue = SpringMotion.evaluateCriticallyDamped(0f, vEff, tPeak, omega)
        assertEquals(expectedPeak, peakValue, 0.05f)

        for (step in 1..100) {
            val t = step * 0.01f
            val x = SpringMotion.evaluateCriticallyDamped(0f, vEff, t, omega)
            assertTrue("edge impact must never cross 0 (got $x at t=$t)", x >= 0f)
            assertTrue("edge impact must not exceed peak (got $x at t=$t)", x <= expectedPeak + 0.05f)
        }
    }

    @Test
    fun clampNoOvershootVelocity_preventsCrossingZeroOnStrongInwardFlick() {
        val x0 = 120f
        val clamped = SpringMotion.clampNoOvershootVelocity(x0, -5000f)
        for (step in 1..100) {
            val t = step * 0.01f
            val x = SpringMotion.evaluateCriticallyDamped(x0, clamped, t)
            assertTrue("clamped inward flick must stay >= 0 (got $x at t=$t)", x >= -1e-4f)
        }
        val negClamped = SpringMotion.clampNoOvershootVelocity(-x0, 5000f)
        for (step in 1..100) {
            val t = step * 0.01f
            val x = SpringMotion.evaluateCriticallyDamped(-x0, negClamped, t)
            assertTrue("clamped negative inward flick must stay <= 0 (got $x at t=$t)", x <= 1e-4f)
        }
    }

    @Test
    fun momentumPeakOffset_scalesSmoothlyAndRespectsViewportCap() {
        val viewport = 2200f
        val slow = SpringMotion.momentumPeakOffset(600f, viewport)
        val medium = SpringMotion.momentumPeakOffset(3000f, viewport)
        val fast = SpringMotion.momentumPeakOffset(8000f, viewport)
        val extreme = SpringMotion.momentumPeakOffset(50000f, viewport)

        assertTrue("slow > 0 ($slow)", slow > 0f)
        assertTrue("medium ($medium) > slow ($slow)", medium > slow)
        assertTrue("fast ($fast) > medium ($medium)", fast > medium)
        assertTrue("extreme ($extreme) <= viewport * 0.16f", extreme <= viewport * 0.16f + 1e-3f)
        assertTrue("fast fling should give a generous cushion (got $fast)", fast > 100f)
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
    fun overscrollSettle_isCriticallyDampedAndSofterThanBounceBack() {
        val settle = SpringMotion.overscrollSettle
        assertEquals(0f, settle.getInterpolation(0f), 1e-4f)
        assertEquals(1f, settle.getInterpolation(1f), 1e-4f)

        var prev = 0f
        for (i in 1..50) {
            val v = settle.getInterpolation(i / 50f)
            assertTrue("critically damped overscrollSettle must not overshoot 1.0 (got $v)", v <= 1.0001f)
            assertTrue("critically damped overscrollSettle must be monotonic ($v after $prev)", v >= prev - 1e-4f)
            prev = v
        }

        val settlePeak = (1..50).maxOf { settle.getInterpolation(it / 50f) }
        val bouncePeak = (1..50).maxOf { SpringMotion.bounceBack.getInterpolation(it / 50f) }
        assertTrue(
            "overscrollSettle ($settlePeak) should overshoot less harshly than bounceBack ($bouncePeak)",
            settlePeak <= bouncePeak
        )
        assertTrue("overscrollSettle should have gentle mid-curve pacing", abs(settle.getInterpolation(0.25f)) < 0.65f)
    }
}
