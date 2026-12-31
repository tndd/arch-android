package ai.muse.archproto

import android.view.MotionEvent
import android.view.VelocityTracker

/**
 * 水平スワイプの確定／キャンセル判定（JVM単体テスト可能な純粋ロジック）。
 * [travelPx] と [velocityPxPerSec] は「確定方向を正」に正規化して渡す。
 */
internal object HorizontalSwipeDecision {
    const val DEFAULT_FLING_VELOCITY_DP_PER_SEC = 650f
    const val DEFAULT_MIN_FLING_DISTANCE_DP = 28f

    fun shouldCommit(
        travelPx: Float,
        velocityPxPerSec: Float,
        distanceThresholdPx: Float,
        minFlingDistancePx: Float,
        flingVelocityPxPerSec: Float
    ): Boolean {
        if (travelPx <= 0f) return false
        if (velocityPxPerSec <= -flingVelocityPxPerSec) return false
        if (travelPx >= distanceThresholdPx) return true
        return travelPx >= minFlingDistancePx && velocityPxPerSec >= flingVelocityPxPerSec
    }
}

/**
 * ビュー自身の translationX 移動に影響されないよう raw 座標で水平速度を追跡する共通ヘルパー。
 */
internal class HorizontalSwipeTracker {
    private var tracker: VelocityTracker? = null

    fun begin(ev: MotionEvent) {
        release()
        track(ev)
    }

    fun track(ev: MotionEvent) {
        val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        vt.addMovement(copy)
        copy.recycle()
    }

    fun finishAndGetXVelocity(ev: MotionEvent? = null): Float {
        if (ev != null && tracker != null) {
            track(ev)
        }
        val vt = tracker ?: return 0f
        vt.computeCurrentVelocity(1000)
        val vx = vt.xVelocity
        release()
        return vx
    }

    fun release() {
        tracker?.recycle()
        tracker = null
    }
}

/** 弾き操作の最小距離と速度に、画面密度に合わせた既定値を使う。 */
internal fun MainActivity.shouldCommitSwipe(travelPx: Float, velocityPxPerSec: Float, distanceThresholdPx: Float): Boolean =
    HorizontalSwipeDecision.shouldCommit(
        travelPx = travelPx,
        velocityPxPerSec = velocityPxPerSec,
        distanceThresholdPx = distanceThresholdPx,
        minFlingDistancePx = dpF(HorizontalSwipeDecision.DEFAULT_MIN_FLING_DISTANCE_DP.toInt()),
        flingVelocityPxPerSec = dpF(HorizontalSwipeDecision.DEFAULT_FLING_VELOCITY_DP_PER_SEC.toInt())
    )
