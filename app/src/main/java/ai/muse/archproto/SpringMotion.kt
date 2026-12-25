package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared iOS-inspired spring & rubber-band physics helpers (zero dependencies).
 *
 * Rubber-band curve matches UIScrollView's exact asymptotic resistance formula:
 *   f(x, d, c) = (1 - 1 / ((|x| * c / d) + 1)) * d * sign(x),  c = 0.55
 *
 * Scroll overscroll rebound uses UIScrollView's critically damped spring (zeta = 1.0):
 *   x(t) = (x0 + (v0 + omega0 * x0) * t) * exp(-omega0 * t)
 * which provides a soft, cushioned turn-around and silky glide back to rest with
 * zero harsh snapping or oscillation past zero.
 */
internal object SpringMotion {

    /** Apple UIScrollView's rubber-band resistance constant. */
    const val RUBBER_BAND_COEFFICIENT = 0.55f

    /**
     * Natural angular frequency (rad/s) for iOS-like scroll overscroll bounce.
     * Critically damped (zeta = 1.0) at omega0 = 8.0 rad/s gives:
     *   - momentum peak at t = 1 / omega0 = 125ms (soft cushion, no hard wall)
     *   - relaxed glide back to rest over ~600-780ms with zero overshoot past 0
     */
    const val OVERSCROLL_OMEGA = 8.0f

    /** Slightly firmer critically damped spring for docking pull-to-refresh hold offset. */
    const val REFRESH_DOCK_OMEGA = 11.5f

    private const val E_F = 2.7182817f

    fun rubberBand(
        offset: Float,
        dimension: Float,
        coefficient: Float = RUBBER_BAND_COEFFICIENT
    ): Float {
        if (offset == 0f || dimension <= 0f) return 0f
        val d = abs(offset)
        val stretched = (1f - 1f / ((d * coefficient / dimension) + 1f)) * dimension
        return if (offset < 0f) -stretched else stretched
    }

    /** Exact inverse of [rubberBand], used to pick up a rebounding view with zero jump. */
    fun inverseRubberBand(
        visualOffset: Float,
        dimension: Float,
        coefficient: Float = RUBBER_BAND_COEFFICIENT
    ): Float {
        if (visualOffset == 0f || dimension <= 0f || coefficient <= 0f) return 0f
        val y = abs(visualOffset).coerceAtMost(dimension * 0.98f)
        val raw = (dimension * y) / (coefficient * (dimension - y))
        return if (visualOffset < 0f) -raw else raw
    }

    /**
     * Evaluates a critically damped spring (zeta = 1.0) moving toward 0:
     *   x(t) = (x0 + (v0 + omega0 * x0) * t) * exp(-omega0 * t)
     */
    fun evaluateCriticallyDamped(
        x0: Float,
        v0: Float,
        tSec: Float,
        omega0: Float = OVERSCROLL_OMEGA
    ): Float {
        if (tSec <= 0f) return x0
        val decay = exp(-omega0 * tSec)
        return (x0 + (v0 + omega0 * x0) * tSec) * decay
    }

    /**
     * Clamps inward release velocity so a critically damped return from [x0] to 0
     * can never cross 0 into opposite-side overscroll.
     */
    fun clampNoOvershootVelocity(
        x0: Float,
        v0: Float,
        omega0: Float = OVERSCROLL_OMEGA
    ): Float {
        if (x0 == 0f) return v0
        val minSameSign = -0.92f * omega0 * x0
        return if (x0 > 0f) {
            v0.coerceAtLeast(minSameSign)
        } else {
            v0.coerceAtMost(minSameSign)
        }
    }

    /**
     * Converts a momentum edge impact speed (px/s) into the rubber-banded peak
     * excursion (px) using the exact critically damped peak x_peak = v / (e * omega0)
     * attenuated by Apple's 0.55 rubber-band curve.
     */
    fun momentumPeakOffset(
        impactSpeedPxPerSec: Float,
        viewportDimension: Float,
        omega0: Float = OVERSCROLL_OMEGA,
        maxFractionOfViewport: Float = 0.16f
    ): Float {
        if (impactSpeedPxPerSec <= 0f || viewportDimension <= 0f || omega0 <= 0f) return 0f
        val rawPeak = impactSpeedPxPerSec / (E_F * omega0)
        val rubberPeak = rubberBand(rawPeak, viewportDimension, RUBBER_BAND_COEFFICIENT)
        return rubberPeak.coerceAtMost(viewportDimension * maxFractionOfViewport)
    }

    /**
     * Computes a realistic settle duration (ms) for a critically damped spring
     * until displacement drops below ~0.5px.
     */
    fun settleDurationMs(
        amplitudePx: Float,
        omega0: Float = OVERSCROLL_OMEGA,
        minMs: Long = 440L,
        maxMs: Long = 820L
    ): Long {
        val a = abs(amplitudePx).coerceAtLeast(1f)
        // Solve (1 + u) * exp(-u) ≈ 0.5 / a  -> u ≈ ln(2 * a) + 2.2
        val u = (ln(2f * a) + 2.2f).coerceAtLeast(3.8f)
        val ms = ((u / omega0) * 1000f).toLong()
        return ms.coerceIn(minMs, maxMs)
    }

    /**
     * Animates [view].translationY smoothly to [targetY] using exact iOS critically
     * damped spring physics, decoupled from ViewPropertyAnimator (translationX/alpha).
     */
    fun animateTranslationYTo(
        view: View,
        targetY: Float,
        initialVelocityPxPerSec: Float = 0f,
        omega0: Float = OVERSCROLL_OMEGA,
        onUpdate: ((Float) -> Unit)? = null,
        onEnd: (() -> Unit)? = null
    ): ValueAnimator {
        val x0 = view.translationY - targetY
        val clampedV0 = clampNoOvershootVelocity(x0, initialVelocityPxPerSec, omega0)
        val peakEstimate = abs(x0) + abs(clampedV0) / (E_F * omega0)
        val durationMs = settleDurationMs(peakEstimate, omega0)
        val durationSec = durationMs / 1000f
        val endResidual = evaluateCriticallyDamped(x0, clampedV0, durationSec, omega0)

        return ValueAnimator.ofFloat(0f, durationSec).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            var cancelled = false
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val frac = (t / durationSec).coerceIn(0f, 1f)
                // Subtract tiny terminal residual linearly so the curve hits targetY cleanly at t = T.
                val offset = evaluateCriticallyDamped(x0, clampedV0, t, omega0) - endResidual * frac
                val y = targetY + offset
                view.translationY = y
                onUpdate?.invoke(y)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        view.translationY = targetY
                        onUpdate?.invoke(targetY)
                        onEnd?.invoke()
                    }
                }
            })
            start()
        }
    }

    /**
     * Animates a momentum edge hit on [view].translationY as a single continuous
     * critically damped impulse: x(t) = (e * omega0 * peakOffsetPx) * t * exp(-omega0 * t).
     * Peak is reached softly at t = 1 / omega0 (~118ms) and glides back to 0 with zero kink.
     */
    fun animateEdgeImpact(
        view: View,
        peakOffsetPx: Float,
        omega0: Float = OVERSCROLL_OMEGA,
        onUpdate: ((Float) -> Unit)? = null,
        onEnd: (() -> Unit)? = null
    ): ValueAnimator {
        val vEff = E_F * omega0 * peakOffsetPx
        val durationMs = settleDurationMs(abs(peakOffsetPx) * 1.4f, omega0, minMs = 520L, maxMs = 860L)
        val durationSec = durationMs / 1000f
        val endResidual = evaluateCriticallyDamped(0f, vEff, durationSec, omega0)

        return ValueAnimator.ofFloat(0f, durationSec).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            var cancelled = false
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val frac = (t / durationSec).coerceIn(0f, 1f)
                val y = evaluateCriticallyDamped(0f, vEff, t, omega0) - endResidual * frac
                view.translationY = y
                onUpdate?.invoke(y)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        view.translationY = 0f
                        onUpdate?.invoke(0f)
                        onEnd?.invoke()
                    }
                }
            })
            start()
        }
    }

    /** Underdamped harmonic spring interpolator for lively card/modal settle. */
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
            return 1f - envelope * (
                cos(omegaD * t) + (dampingRatio * omega0 / omegaD) * sin(omegaD * t)
            )
        }
    }

    /** Critically damped (zeta = 1.0) interpolator matching iOS UIScrollView settle. */
    class CriticallyDampedInterpolator(
        private val omega0: Float = OVERSCROLL_OMEGA,
        private val durationSec: Float = 0.68f
    ) : TimeInterpolator {
        private val endValue = 1f - (1f + omega0 * durationSec) * exp(-omega0 * durationSec)

        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            val t = input * durationSec
            val raw = 1f - (1f + omega0 * t) * exp(-omega0 * t)
            return (raw / endValue).coerceIn(0f, 1f)
        }
    }

    /** Slightly bouncier spring suited for card pop-in and crisp settle. */
    val bounceBack: TimeInterpolator = SpringInterpolator(
        dampingRatio = 0.68f,
        stiffness = 280f,
        durationSec = 0.58f
    )

    /** Soft, critically damped iOS-like spring suited for scroll edge overscroll settle. */
    val overscrollSettle: TimeInterpolator = CriticallyDampedInterpolator(
        omega0 = OVERSCROLL_OMEGA,
        durationSec = 0.68f
    )

    /** Smooth, crisp spring for modal presentations with a subtle iOS-like settle. */
    val modalPop: TimeInterpolator = SpringInterpolator(dampingRatio = 0.72f, stiffness = 380f)
}
