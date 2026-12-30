package ai.muse.archproto

import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

// ---- Axis-A horizontal sidebar & address-pill swipe gestures ---------------

/**
 * Unified Axis-A horizontal swipe on any empty surface of the sidebar:
 *   [ History / Archive ]  <->  [ Space 0 ]  <->  [ Space 1 ] ...  <->  [ Close ]
 */
internal fun MainActivity.installSidebarHorizontalSwipe(target: View, consumeDown: Boolean) {
    var downRawX = 0f
    var downRawY = 0f
    var mode = SidebarSwipeMode.UNDECIDED
    var activeSpaceIdx = 0
    val velocity = HorizontalSwipeTracker()
    val minFlingPx = dpF(HorizontalSwipeDecision.DEFAULT_MIN_FLING_DISTANCE_DP.toInt())
    val flingVelPx = dpF(HorizontalSwipeDecision.DEFAULT_FLING_VELOCITY_DP_PER_SEC.toInt())

    fun finishOrCancel(dx: Float, vx: Float) {
        val w = sidebarWidth.toFloat().coerceAtLeast(dpF(260))
        when (mode) {
            SidebarSwipeMode.HISTORY_DRAG -> finishHistoryDrag(dx, vx)
            SidebarSwipeMode.SPACE_PREV -> {
                val threshold = minOf(w * 0.25f, dpF(80))
                val commit = HorizontalSwipeDecision.shouldCommit(dx, vx, threshold, minFlingPx, flingVelPx)
                if (commit && activeSpaceIdx > 0) {
                    switchSpaceAnimated(state.spaces[activeSpaceIdx - 1], direction = -1)
                } else {
                    spaceContentBox.animate().translationX(0f).alpha(1f).setDuration(150).start()
                }
            }
            SidebarSwipeMode.SPACE_NEXT -> {
                val threshold = minOf(w * 0.25f, dpF(80))
                val commit = HorizontalSwipeDecision.shouldCommit(-dx, -vx, threshold, minFlingPx, flingVelPx)
                if (commit && activeSpaceIdx < state.spaces.lastIndex) {
                    switchSpaceAnimated(state.spaces[activeSpaceIdx + 1], direction = 1)
                } else {
                    spaceContentBox.animate().translationX(0f).alpha(1f).setDuration(150).start()
                }
            }
            SidebarSwipeMode.CLOSE_SIDEBAR -> {
                val threshold = minOf(w * 0.25f, dpF(70))
                val commit = HorizontalSwipeDecision.shouldCommit(-dx, -vx, threshold, minFlingPx, flingVelPx)
                if (commit) {
                    closeSidebar()
                } else {
                    sidebar.animate().translationX(0f).setDuration(150).start()
                    scrim.animate().alpha(1f).setDuration(150).start()
                }
            }
            SidebarSwipeMode.UNDECIDED, SidebarSwipeMode.IGNORED -> Unit
        }
        mode = SidebarSwipeMode.UNDECIDED
    }

    target.setOnTouchListener { _, ev ->
        if (dragInProgress) {
            velocity.release()
            return@setOnTouchListener false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX; downRawY = ev.rawY
                mode = SidebarSwipeMode.UNDECIDED
                activeSpaceIdx = state.spaces.indexOfFirst { it.id == state.currentSpaceId }
                    .coerceAtLeast(0)
                velocity.begin(ev)
                consumeDown
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                velocity.release()
                val wasTracking = mode.isTracking
                if (wasTracking) finishOrCancel(0f, 0f)
                mode = SidebarSwipeMode.IGNORED
                wasTracking || consumeDown
            }
            MotionEvent.ACTION_MOVE -> {
                velocity.track(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                when (mode) {
                    SidebarSwipeMode.UNDECIDED -> when {
                        abs(dx) > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                            abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_RELAXED -> {
                            if (dx > 0) {
                                if (activeSpaceIdx == 0) {
                                    mode = SidebarSwipeMode.HISTORY_DRAG
                                    beginHistoryDrag()
                                    applyHistoryDrag(dx)
                                } else {
                                    mode = SidebarSwipeMode.SPACE_PREV
                                    spaceContentBox.animate().cancel()
                                    spaceContentBox.translationX = dx * 0.65f
                                }
                            } else {
                                if (activeSpaceIdx < state.spaces.lastIndex) {
                                    mode = SidebarSwipeMode.SPACE_NEXT
                                    spaceContentBox.animate().cancel()
                                    spaceContentBox.translationX = dx * 0.65f
                                } else if (!isTwoPaneActive) {
                                    mode = SidebarSwipeMode.CLOSE_SIDEBAR
                                    sidebar.animate().cancel()
                                    scrim.animate().cancel()
                                    val tx = dx.coerceIn(-sidebarWidth.toFloat(), 0f)
                                    sidebar.translationX = tx
                                    scrim.alpha = (1f + tx / sidebarWidth.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                } else {
                                    mode = SidebarSwipeMode.IGNORED
                                }
                            }
                            true
                        }
                        abs(dy) > dpF(GestureThresholds.VERTICAL_CANCEL_SLOP_DP) -> {
                            mode = SidebarSwipeMode.IGNORED
                            consumeDown
                        }
                        else -> consumeDown
                    }
                    SidebarSwipeMode.HISTORY_DRAG -> {
                        applyHistoryDrag(dx)
                        true
                    }
                    SidebarSwipeMode.SPACE_PREV -> {
                        spaceContentBox.translationX = dx.coerceAtLeast(0f) * 0.65f
                        true
                    }
                    SidebarSwipeMode.SPACE_NEXT -> {
                        spaceContentBox.translationX = dx.coerceAtMost(0f) * 0.65f
                        true
                    }
                    SidebarSwipeMode.CLOSE_SIDEBAR -> {
                        val tx = dx.coerceIn(-sidebarWidth.toFloat(), 0f)
                        sidebar.translationX = tx
                        scrim.alpha = (1f + tx / sidebarWidth.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        true
                    }
                    SidebarSwipeMode.IGNORED -> consumeDown
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vx = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    velocity.finishAndGetXVelocity(ev)
                } else {
                    velocity.release()
                    0f
                }
                val wasTracking = mode.isTracking
                if (wasTracking) {
                    val finalDx = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        ev.rawX - downRawX
                    } else 0f
                    finishOrCancel(finalDx, vx)
                } else {
                    mode = SidebarSwipeMode.UNDECIDED
                }
                wasTracking || consumeDown
            }
            else -> consumeDown
        }
    }
}

internal fun MainActivity.installPillSwipe(target: View) {
    var downRawX = 0f
    var downRawY = 0f
    var mode = PillSwipeMode.UNDECIDED
    val velocity = HorizontalSwipeTracker()
    target.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX; downRawY = ev.rawY; mode = PillSwipeMode.UNDECIDED
                velocity.begin(ev)
                false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                velocity.release()
                val wasTracking = mode == PillSwipeMode.TRACKING_HISTORY
                if (wasTracking) slideHistoryOut()
                mode = PillSwipeMode.IGNORED
                wasTracking
            }
            MotionEvent.ACTION_MOVE -> {
                velocity.track(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                when (mode) {
                    PillSwipeMode.UNDECIDED -> when {
                        dx > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                            abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT -> {
                            mode = PillSwipeMode.TRACKING_HISTORY
                            beginHistoryDrag()
                            applyHistoryDrag(dx)
                            true
                        }
                        abs(dx) > dpF(GestureThresholds.SWIPE_SLOP_DP) ||
                            abs(dy) > dpF(GestureThresholds.SWIPE_SLOP_DP) -> {
                            mode = PillSwipeMode.IGNORED
                            false
                        }
                        else -> false
                    }
                    PillSwipeMode.TRACKING_HISTORY -> {
                        applyHistoryDrag(dx)
                        true
                    }
                    PillSwipeMode.IGNORED -> false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vx = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    velocity.finishAndGetXVelocity(ev)
                } else {
                    velocity.release()
                    0f
                }
                val wasTracking = mode == PillSwipeMode.TRACKING_HISTORY
                if (wasTracking) {
                    if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        finishHistoryDrag(ev.rawX - downRawX, vx)
                    } else {
                        slideHistoryOut()
                    }
                }
                mode = PillSwipeMode.UNDECIDED
                wasTracking
            }
            else -> false
        }
    }
}
