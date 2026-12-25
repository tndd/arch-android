package ai.muse.archproto

import android.animation.TimeInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared iOS-inspired spring & rubber-band physics helpers (zero dependencies).
 *
 * Rubber-band curve matches UIScrollView's asymptotic resistance formula:
 *   f(x, d) = (1 - 1 / ((|x| * c / d) + 1)) * d * sign(x)
 * so pulling feels responsive near the edge and progressively tighter as you stretch further.
 */
internal object SpringMotion {

    fun rubberBand(offset: Float, dimension: Float, coefficient: Float = 0.55f): Float {
        if (offset == 0f || dimension <= 0f) return 0f
        val d = abs(offset)
        val stretched = (1f - 1f / ((d * coefficient / dimension) + 1f)) * dimension
        return if (offset < 0f) -stretched else stretched
    }

    /** Underdamped harmonic spring interpolator for lively settle with subtle bounce. */
    class SpringInterpolator(
        private val dampingRatio: Float = 0.68f,
        private val stiffness: Float = 360f,
        private val durationSec: Float = 0.55f
    ) : TimeInterpolator {
        private val omega0 = sqrt(stiffness)
        private val omegaD = omega0 * sqrt((1f - dampingRatio * dampingRatio).coerceAtLeast(0.01f))

        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            val t = input * durationSec
            val envelope = exp(-dampingRatio * omega0 * t)
            val value = 1f - envelope * (
                cos(omegaD * t) + (dampingRatio * omega0 / omegaD) * sin(omegaD * t)
            )
            return value
        }
    }

    /** Slightly bouncier spring suited for card pop-in and crisp settle. */
    val bounceBack: TimeInterpolator = SpringInterpolator(
        dampingRatio = 0.68f,
        stiffness = 280f,
        durationSec = 0.58f
    )

    /** Soft, loose iOS-like spring suited for scroll edge overscroll rebound. */
    val overscrollSettle: TimeInterpolator = SpringInterpolator(
        dampingRatio = 0.82f,
        stiffness = 200f,
        durationSec = 0.64f
    )

    /** Smooth, crisp spring for modal presentations with a subtle iOS-like settle. */
    val modalPop: TimeInterpolator = SpringInterpolator(dampingRatio = 0.72f, stiffness = 380f)
}
