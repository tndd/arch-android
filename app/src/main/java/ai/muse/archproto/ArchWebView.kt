package ai.muse.archproto

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import kotlin.math.abs

/**
 * WebView subclass that keeps its Chromium window visibility as VISIBLE while
 * background media playback is enabled and active, preventing YouTube and other
 * HTML5 players from suspending audio when the app moves to the background.
 *
 * Also tracks real-time vertical scroll velocity so momentum edge impacts
 * drive an iOS-style critically damped overscroll bounce proportional to actual
 * fling speed rather than a single frame's overflow delta.
 */
internal class ArchWebView(
    context: Context,
    private val shouldKeepVisibleInBackground: () -> Boolean
) : WebView(context) {

    var onEdgeOverscroll: ((impactSpeedPxPerSec: Float, atBottom: Boolean) -> Unit)? = null
    var isManualOverscrollActive: () -> Boolean = { false }
    var cancelOverscroll: (() -> Unit)? = null

    // Signed vertical scroll velocity in px/s (+ = scrolling down toward bottom, - = up toward top).
    private var scrollVelocityPxPerSec = 0f
    private var lastScrollTimeMs = 0L

    // Signed fling velocity captured at touch release (converted to scroll direction: -fingerVy).
    private var pendingFlingScrollVelocity = 0f
    private var pendingFlingTimeMs = 0L
    private var allowRootMomentumBounce = false

    fun recordTouchReleaseVelocity(fingerVelocityYPxPerSec: Float, knownRoot: Boolean) {
        allowRootMomentumBounce = knownRoot
        // Finger moving down (+vy) scrolls content upward (-scrollVelocity) toward top edge.
        pendingFlingScrollVelocity = -fingerVelocityYPxPerSec
        pendingFlingTimeMs = SystemClock.uptimeMillis()
    }

    fun resetTrackedScrollVelocity() {
        scrollVelocityPxPerSec = 0f
        lastScrollTimeMs = 0L
        pendingFlingScrollVelocity = 0f
        pendingFlingTimeMs = 0L
        allowRootMomentumBounce = false
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if ((visibility == View.GONE || visibility == View.INVISIBLE) &&
            shouldKeepVisibleInBackground()
        ) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val now = SystemClock.uptimeMillis()
        val dt = now - lastScrollTimeMs
        val delta = t - oldt
        if (delta != 0 && dt in 1L..140L) {
            val instV = delta * 1000f / dt
            scrollVelocityPxPerSec = if (lastScrollTimeMs == 0L || scrollVelocityPxPerSec * instV < 0f) {
                instV
            } else {
                scrollVelocityPxPerSec * 0.45f + instV * 0.55f
            }
        } else if (dt > 140L) {
            scrollVelocityPxPerSec = 0f
        }
        lastScrollTimeMs = now
    }

    override fun overScrollBy(
        deltaX: Int,
        deltaY: Int,
        scrollX: Int,
        scrollY: Int,
        scrollRangeX: Int,
        scrollRangeY: Int,
        maxOverScrollX: Int,
        maxOverScrollY: Int,
        isTouchEvent: Boolean
    ): Boolean {
        val result = super.overScrollBy(
            deltaX, deltaY, scrollX, scrollY,
            scrollRangeX, scrollRangeY, maxOverScrollX, maxOverScrollY, isTouchEvent
        )
        // Fire a soft critically-damped bounce when momentum scrolling hits top/bottom edge.
        if (!isTouchEvent && allowRootMomentumBounce && !isManualOverscrollActive() && deltaY != 0) {
            val hitTop = deltaY < 0 && scrollY <= 0
            val hitBottom = deltaY > 0 && scrollY >= scrollRangeY && scrollRangeY > 0
            if (hitTop || hitBottom) {
                val now = SystemClock.uptimeMillis()
                val trackedSpeed = if (now - lastScrollTimeMs <= 160L && scrollVelocityPxPerSec * deltaY > 0f) {
                    abs(scrollVelocityPxPerSec)
                } else {
                    0f
                }
                val flingSpeed = if (now - pendingFlingTimeMs <= 220L && pendingFlingScrollVelocity * deltaY > 0f) {
                    abs(pendingFlingScrollVelocity) * 0.85f
                } else {
                    0f
                }
                val frameEstSpeed = abs(deltaY) * 60f
                val impactSpeed = maxOf(trackedSpeed, flingSpeed, frameEstSpeed)
                // Consume tracked momentum so subsequent decaying frames of the same fling don't re-fire.
                scrollVelocityPxPerSec = 0f
                pendingFlingScrollVelocity = 0f
                allowRootMomentumBounce = false
                onEdgeOverscroll?.invoke(impactSpeed, hitBottom)
            }
        }
        return result
    }
}
