package ai.muse.archproto

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import kotlin.math.abs

// ---- Page swipe gestures ----------------------------------------------
// Two swipes on the page, judged from raw screen coordinates (the
// WebView itself moves during the left one, which would shift
// view-local coordinates mid-gesture). Horizontal swipes are only observed
// so page interaction is untouched, while top/bottom rubber-band overscroll
// cleanly takes ownership (sending ACTION_CANCEL to Chromium) so finger
// jitter cannot cause Chromium to scroll underneath or trigger clicks:
// - rightward: summon the sidebar. Fires once past ~80dp, as before.
// - leftward: a new page pushes in, following the finger (v8). The
//   current page slides left with the finger while a preview of
//   the new page enters from the right edge; letting go past the
//   threshold commits — the tab is created only then, and the rest
//   of the slide plays out — while letting go before it cancels
//   and both views slide back. A cancelled swipe leaves no trace.
// - vertical past top/bottom edge: iOS-style rubber-band overscroll
//   (c = 0.55) with critically damped spring return and pull-to-refresh.
// Anti-repeat: while a commit/cancel animation runs, further
// swipes are ignored; and the tab a swipe just created refuses to
// spawn another by swipe until it has been navigated somewhere
// (swipeGuardId, lifted in onPageFinished). Repeated left swipes
// therefore cannot pile up blank tabs.
// Both swipes knowingly compete with the page's own horizontal
// scrolling (carousels etc.); that is accepted for this prototype.

internal fun MainActivity.installPageGestures(targetWebView: WebView) {
    var downRawX = 0f
    var downRawY = 0f
    var lastRawY = 0f
    var activePointerId = MotionEvent.INVALID_POINTER_ID
    var mode = PageSwipeMode.UNDECIDED
    var fired = false
    var pullArmed = false
    var pullRaw = 0f
    var canTriggerRefresh = false
    var effectivePullTriggerPx = 0f
    var overscrollAnim: ValueAnimator? = null
    var momentumBusy = false
    var refreshHolding = false
    var refreshHoldRunnable: Runnable? = null
    var velocityTracker: VelocityTracker? = null
    val pullTriggerPx = dpF(104)
    val refreshHoldOffsetPx = dpF(56)

    fun resistanceDim(): Float =
        targetWebView.height.toFloat().coerceAtLeast(dpF(640))

    fun cancelOverscrollAnim() {
        overscrollAnim?.cancel()
        overscrollAnim = null
        momentumBusy = false
    }

    fun cancelRefreshHold() {
        refreshHoldRunnable?.let { targetWebView.removeCallbacks(it) }
        refreshHoldRunnable = null
        refreshHolding = false
    }

    fun isAtTop(): Boolean =
        targetWebView.scrollY <= 1 && !targetWebView.canScrollVertically(-1)

    fun isAtBottom(): Boolean =
        !targetWebView.canScrollVertically(1)

    fun springBackTo(
        targetY: Float,
        initialVelocityPxPerSec: Float = 0f,
        omega0: Float = SpringMotion.OVERSCROLL_OMEGA,
        onEnd: (() -> Unit)? = null
    ) {
        cancelOverscrollAnim()
        if (abs(targetWebView.translationY - targetY) < 0.5f && abs(initialVelocityPxPerSec) < 20f) {
            targetWebView.translationY = targetY
            onEnd?.invoke()
            return
        }
        overscrollAnim = SpringMotion.animateTranslationYTo(
            view = targetWebView,
            targetY = targetY,
            initialVelocityPxPerSec = initialVelocityPxPerSec,
            omega0 = omega0,
            onEnd = {
                overscrollAnim = null
                onEnd?.invoke()
            }
        )
    }

    fun sendSyntheticActionToWebView(ev: MotionEvent, action: Int) {
        val downTime = if (action == MotionEvent.ACTION_DOWN) ev.eventTime else ev.downTime
        val synth = MotionEvent.obtain(downTime, ev.eventTime, action, ev.x, ev.y, 0)
        try {
            targetWebView.onTouchEvent(synth)
        } finally {
            synth.recycle()
        }
    }

    fun addRawVelocitySample(ev: MotionEvent) {
        val vt = velocityTracker ?: return
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        try {
            vt.addMovement(copy)
        } finally {
            copy.recycle()
        }
    }

    fun enterPullToRefresh(ev: MotionEvent, initialVisualY: Float, wasHolding: Boolean = false) {
        cancelOverscrollAnim()
        cancelRefreshHold()
        mode = PageSwipeMode.PULL_TO_REFRESH
        pullRaw = if (initialVisualY > 0f) {
            SpringMotion.inverseRubberBand(initialVisualY, resistanceDim())
        } else 0f
        effectivePullTriggerPx = if (wasHolding) {
            maxOf(pullTriggerPx, pullRaw + dpF(32))
        } else {
            pullTriggerPx
        }
        pullArmed = canTriggerRefresh && pullRaw >= effectivePullTriggerPx
        sendSyntheticActionToWebView(ev, MotionEvent.ACTION_CANCEL)
    }

    fun enterOverscrollBottom(ev: MotionEvent, initialVisualY: Float) {
        cancelOverscrollAnim()
        cancelRefreshHold()
        mode = PageSwipeMode.OVERSCROLL_BOTTOM
        pullRaw = if (initialVisualY < 0f) {
            SpringMotion.inverseRubberBand(initialVisualY, resistanceDim())
        } else 0f
        sendSyntheticActionToWebView(ev, MotionEvent.ACTION_CANCEL)
    }

    fun applyPullRefreshVisuals() {
        val visualY = SpringMotion.rubberBand(pullRaw, resistanceDim())
        targetWebView.translationY = visualY
        if (!canTriggerRefresh) {
            pullArmed = false
            return
        }
        val trigger = effectivePullTriggerPx.coerceAtLeast(pullTriggerPx)
        val progress = (pullRaw / trigger).coerceIn(0f, 1f)
        val armedNow = pullRaw >= trigger
        if (armedNow && !pullArmed) {
            hapticTick(targetWebView)
            pulsePullRefreshArmed()
        }
        pullArmed = armedNow
        updatePullRefreshIndicator(
            pullPx = visualY,
            progress = progress,
            armed = armedNow
        )
    }

    if (targetWebView is ArchWebView) {
        targetWebView.isManualOverscrollActive = {
            mode == PageSwipeMode.PULL_TO_REFRESH ||
                mode == PageSwipeMode.OVERSCROLL_BOTTOM ||
                refreshHolding
        }
        targetWebView.cancelOverscroll = {
            cancelOverscrollAnim()
            cancelRefreshHold()
            targetWebView.translationY = 0f
            targetWebView.resetTrackedScrollVelocity()
        }
        targetWebView.onEdgeOverscroll = { impactSpeedPxPerSec, atBottom ->
            if (!momentumBusy &&
                !refreshHolding &&
                !sidebarOpen &&
                !commandBarVisible &&
                abs(targetWebView.translationY) < 1f
            ) {
                val peak = SpringMotion.momentumPeakOffset(
                    impactSpeedPxPerSec = impactSpeedPxPerSec,
                    viewportDimension = resistanceDim(),
                    maxFractionOfViewport = 0.16f
                )
                if (peak >= dpF(4)) {
                    momentumBusy = true
                    val signedPeak = if (atBottom) -peak else peak
                    overscrollAnim = SpringMotion.animateEdgeImpact(
                        view = targetWebView,
                        peakOffsetPx = signedPeak,
                        onEnd = {
                            overscrollAnim = null
                            momentumBusy = false
                        }
                    )
                }
            }
        }
    }

    targetWebView.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                addRawVelocitySample(ev)
                val wasHolding = refreshHolding
                cancelOverscrollAnim()
                cancelRefreshHold()
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawY = ev.rawY
                lastTouchRawX = ev.rawX
                lastTouchRawY = ev.rawY
                // Only allow pull-to-refresh reload when the gesture begins at (or within a
                // tiny sub-8dp tolerance of) the top of the page. Continuous drags/flings from
                // deeper in the page still rubber-band softly at the top without accidentally
                // reloading — matching iOS Safari / UIRefreshControl behavior.
                canTriggerRefresh = targetWebView.scrollY <= dp(8)
                effectivePullTriggerPx = if (wasHolding) pullTriggerPx + dpF(32) else pullTriggerPx
                mode = if (pageAnimBusy) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
                fired = false
                pullArmed = false
                pullRaw = 0f
                false
            }
            // A second finger means pinch zoom (or another
            // multi-touch page gesture), not a swipe: abort any
            // tracking and stay dead until every finger lifts and
            // a fresh ACTION_DOWN arrives.
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode == PageSwipeMode.NEW_PAGE_DRAG) abortNewPageDrag()
                if (mode == PageSwipeMode.PULL_TO_REFRESH) {
                    hidePullRefreshIndicator(triggerReload = false)
                    springBackTo(0f)
                } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM) {
                    springBackTo(0f)
                }
                pullArmed = false
                pullRaw = 0f
                mode = PageSwipeMode.IGNORED
                false
            }
            MotionEvent.ACTION_MOVE -> {
                addRawVelocitySample(ev)
                if (mode == PageSwipeMode.IGNORED || sidebarOpen || commandBarVisible) {
                    lastRawY = ev.rawY
                    return@setOnTouchListener false
                }
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex < 0) {
                    return@setOnTouchListener (
                        mode == PageSwipeMode.PULL_TO_REFRESH || mode == PageSwipeMode.OVERSCROLL_BOTTOM
                    )
                }
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                val stepDy = ev.rawY - lastRawY
                lastRawY = ev.rawY

                if (mode == PageSwipeMode.UNDECIDED) {
                    val slop = dpF(GestureThresholds.SWIPE_SLOP_DP)
                    val curY = targetWebView.translationY
                    if (abs(curY) > 1f && abs(dy) > dpF(4) && abs(dy) >= abs(dx)) {
                        // Catching an active overscroll bounce or refresh hold mid-flight:
                        // pick up seamlessly from its current visual offset with zero jump.
                        if (curY > 1f) {
                            enterPullToRefresh(
                                ev,
                                initialVisualY = curY,
                                wasHolding = effectivePullTriggerPx > pullTriggerPx
                            )
                        } else {
                            enterOverscrollBottom(ev, initialVisualY = curY)
                        }
                    } else if (abs(dx) > slop &&
                        abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                    ) {
                        if (abs(curY) > 0.5f) {
                            hidePullRefreshIndicator(triggerReload = false)
                            springBackTo(0f)
                        }
                        when {
                            dx > 0 -> mode = PageSwipeMode.OPEN_SIDEBAR
                            // The swipe-created tab itself does
                            // not chain-spawn further tabs.
                            space.activeTab()?.id == swipeGuardId -> mode = PageSwipeMode.IGNORED
                            else -> {
                                mode = PageSwipeMode.NEW_PAGE_DRAG
                                beginNewPageDrag()
                            }
                        }
                    } else if (abs(dy) > slop && abs(dy) >= abs(dx)) {
                        // Vertical-dominant gesture (up to 45 deg — no angle dead zone).
                        if (dy > 0f && isAtTop()) {
                            enterPullToRefresh(ev, initialVisualY = 0f)
                        } else if (dy < 0f && isAtBottom()) {
                            enterOverscrollBottom(ev, initialVisualY = 0f)
                        } else {
                            mode = PageSwipeMode.PAGE_SCROLLING
                            if (abs(curY) > 0.5f) {
                                hidePullRefreshIndicator(triggerReload = false)
                                springBackTo(0f)
                            }
                        }
                    } else if (abs(dx) > slop * 2.2f) {
                        // Gently diagonal movement that didn't qualify as a horizontal swipe:
                        // let WebView scroll while still watching for top/bottom edges.
                        mode = PageSwipeMode.PAGE_SCROLLING
                    }
                }

                // If the user started scrolling mid-page and dragged continuously into the
                // top or bottom edge, seamlessly transition into rubber-band overscroll.
                if (mode == PageSwipeMode.PAGE_SCROLLING) {
                    if (abs(targetWebView.translationY) > 0.5f && overscrollAnim == null) {
                        hidePullRefreshIndicator(triggerReload = false)
                        springBackTo(0f)
                    }
                    if (stepDy > 0.5f && isAtTop()) {
                        enterPullToRefresh(ev, initialVisualY = 0f)
                    } else if (stepDy < -0.5f && isAtBottom()) {
                        enterOverscrollBottom(ev, initialVisualY = 0f)
                    }
                }

                when (mode) {
                    PageSwipeMode.OPEN_SIDEBAR -> {
                        if (!fired && dx > dpF(GestureThresholds.PAGE_SIDEBAR_TRIGGER_DP)) {
                            fired = true
                            openSidebar()
                        }
                        false
                    }
                    PageSwipeMode.NEW_PAGE_DRAG -> {
                        applyNewPageDrag(dx)
                        false
                    }
                    PageSwipeMode.PULL_TO_REFRESH -> {
                        pullRaw += stepDy
                        if (pullRaw < -dpF(1)) {
                            pullArmed = false
                            targetWebView.translationY = 0f
                            resetPullRefreshIndicatorImmediate()
                            if (!isAtBottom()) {
                                // Hand back to WebView so pushing up scrolls into the page.
                                pullRaw = 0f
                                mode = PageSwipeMode.PAGE_SCROLLING
                                sendSyntheticActionToWebView(ev, MotionEvent.ACTION_DOWN)
                                false
                            } else {
                                // Short non-scrollable page: seamlessly cross into bottom overscroll.
                                mode = PageSwipeMode.OVERSCROLL_BOTTOM
                                targetWebView.translationY = SpringMotion.rubberBand(pullRaw, resistanceDim())
                                true
                            }
                        } else if (pullRaw <= 0f) {
                            pullArmed = false
                            targetWebView.translationY = 0f
                            resetPullRefreshIndicatorImmediate()
                            true
                        } else {
                            applyPullRefreshVisuals()
                            true
                        }
                    }
                    PageSwipeMode.OVERSCROLL_BOTTOM -> {
                        pullRaw += stepDy
                        if (pullRaw > dpF(1)) {
                            targetWebView.translationY = 0f
                            if (!isAtTop()) {
                                pullRaw = 0f
                                mode = PageSwipeMode.PAGE_SCROLLING
                                sendSyntheticActionToWebView(ev, MotionEvent.ACTION_DOWN)
                                false
                            } else {
                                mode = PageSwipeMode.PULL_TO_REFRESH
                                applyPullRefreshVisuals()
                                true
                            }
                        } else if (pullRaw >= 0f) {
                            targetWebView.translationY = 0f
                            true
                        } else {
                            targetWebView.translationY = SpringMotion.rubberBand(pullRaw, resistanceDim())
                            true
                        }
                    }
                    PageSwipeMode.PAGE_SCROLLING,
                    PageSwipeMode.UNDECIDED,
                    PageSwipeMode.IGNORED -> false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                addRawVelocitySample(ev)
                velocityTracker?.computeCurrentVelocity(1000, dpF(5000))
                val releaseVy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (ev.actionMasked == MotionEvent.ACTION_UP &&
                    (mode == PageSwipeMode.PAGE_SCROLLING || mode == PageSwipeMode.UNDECIDED) &&
                    targetWebView is ArchWebView
                ) {
                    targetWebView.recordTouchReleaseVelocity(releaseVy)
                }

                val consumedOverscroll =
                    mode == PageSwipeMode.PULL_TO_REFRESH || mode == PageSwipeMode.OVERSCROLL_BOTTOM

                if (mode == PageSwipeMode.NEW_PAGE_DRAG) {
                    if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        finishNewPageDrag(ev.rawX - downRawX)
                    } else {
                        cancelNewPageDrag()
                    }
                } else if (mode == PageSwipeMode.PULL_TO_REFRESH) {
                    val shouldReload = ev.actionMasked == MotionEvent.ACTION_UP && canTriggerRefresh && pullArmed
                    if (shouldReload) {
                        val gen = startPullRefreshSpinning()
                        refreshHolding = true
                        springBackTo(
                            targetY = refreshHoldOffsetPx,
                            omega0 = SpringMotion.REFRESH_DOCK_OMEGA
                        )
                        val dismissTask = Runnable {
                            refreshHoldRunnable = null
                            if (!refreshHolding) return@Runnable
                            refreshHolding = false
                            dismissPullRefreshIndicator(expectedGeneration = gen)
                            springBackTo(0f)
                        }
                        refreshHoldRunnable = dismissTask
                        targetWebView.postDelayed(dismissTask, 640L)
                        targetWebView.reload()
                    } else {
                        hidePullRefreshIndicator(triggerReload = false)
                        // Attenuate finger velocity by rubber-band slope so release feels seamless.
                        springBackTo(0f, initialVelocityPxPerSec = releaseVy * 0.35f)
                    }
                } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM) {
                    springBackTo(0f, initialVelocityPxPerSec = releaseVy * 0.35f)
                } else if (abs(targetWebView.translationY) > 0.5f && mode != PageSwipeMode.NEW_PAGE_DRAG) {
                    hidePullRefreshIndicator(triggerReload = false)
                    springBackTo(0f)
                }

                pullArmed = false
                pullRaw = 0f
                activePointerId = MotionEvent.INVALID_POINTER_ID
                mode = PageSwipeMode.UNDECIDED
                consumedOverscroll
            }
            else -> false
        }
    }
}

private var pullRefreshGeneration = 0

internal fun MainActivity.resetPullRefreshIndicatorImmediate() {
    if (!isPullRefreshInitialized()) return
    pullRefreshGeneration++
    pullRefreshBadge.animate().cancel()
    pullRefreshIcon.animate().cancel()
    pullRefreshIcon.scaleX = 1f
    pullRefreshIcon.scaleY = 1f
    (pullRefreshIcon as? IOSRefreshSpinnerView)?.reset()
    pullRefreshBadge.visibility = View.GONE
    pullRefreshBadge.alpha = 0f
    pullRefreshBadge.translationY = -dpF(36)
    pullRefreshBadge.scaleX = 0.72f
    pullRefreshBadge.scaleY = 0.72f
}

internal fun MainActivity.pulsePullRefreshArmed() {
    if (!isPullRefreshInitialized()) return
    // Animate the inner spinner icon so continuous ACTION_MOVE updates on the badge never cancel it.
    pullRefreshIcon.animate().cancel()
    pullRefreshIcon.animate()
        .scaleX(1.24f)
        .scaleY(1.24f)
        .setStartDelay(0)
        .setDuration(110)
        .setInterpolator(android.view.animation.DecelerateInterpolator())
        .withEndAction {
            pullRefreshIcon.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setStartDelay(0)
                .setDuration(220)
                .setInterpolator(SpringMotion.overscrollSettle)
                .start()
        }
        .start()
}

internal fun MainActivity.updatePullRefreshIndicator(pullPx: Float, progress: Float, armed: Boolean) {
    if (!isPullRefreshInitialized()) return
    val p = themePalette
    pullRefreshGeneration++
    pullRefreshBadge.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    spinner?.updateColors(muted, p.accentColor)
    spinner?.setSpinning(false)
    spinner?.setProgress(progress, armed)
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        pullRefreshBadge.visibility = View.VISIBLE
        pullRefreshBadge.bringToFront()
    }
    // Keep the 40dp badge centered inside the rubber-band gap directly below the top inset.
    pullRefreshBadge.translationY = (pullPx * 0.5f - dpF(20)).coerceAtLeast(-dpF(30))
    pullRefreshBadge.alpha = (progress * 1.4f).coerceIn(0.18f, 1f)
    val scale = if (armed) 1f else 0.72f + 0.28f * progress.coerceIn(0f, 1f)
    pullRefreshBadge.scaleX = scale
    pullRefreshBadge.scaleY = scale
    pullRefreshBadge.background = if (armed) {
        rounded(p.tileSelectedBg, 20, ThemePaletteFactory.withAlpha(p.accentColor, 0xCC), 1)
    } else {
        rounded(p.tileSelectedBg, 20, ThemePaletteFactory.withAlpha(p.accentColor, 0x48), 1)
    }
}

internal fun MainActivity.startPullRefreshSpinning(): Int {
    if (!isPullRefreshInitialized()) return pullRefreshGeneration
    val gen = ++pullRefreshGeneration
    pullRefreshBadge.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    spinner?.setSpinning(true)
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        pullRefreshBadge.visibility = View.VISIBLE
        pullRefreshBadge.bringToFront()
    }
    pullRefreshBadge.animate()
        .translationY(dpF(8))
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setStartDelay(0)
        .setDuration(220)
        .setInterpolator(SpringMotion.overscrollSettle)
        .start()
    return gen
}

internal fun MainActivity.dismissPullRefreshIndicator(expectedGeneration: Int) {
    if (!isPullRefreshInitialized()) return
    if (expectedGeneration != pullRefreshGeneration) return
    val gen = ++pullRefreshGeneration
    pullRefreshBadge.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    pullRefreshBadge.animate()
        .translationY(-dpF(38))
        .alpha(0f)
        .scaleX(0.65f)
        .scaleY(0.65f)
        .setStartDelay(0)
        .setDuration(280)
        .setInterpolator(SpringMotion.overscrollSettle)
        .withEndAction {
            if (gen != pullRefreshGeneration) return@withEndAction
            spinner?.reset()
            pullRefreshIcon.scaleX = 1f
            pullRefreshIcon.scaleY = 1f
            pullRefreshBadge.visibility = View.GONE
            pullRefreshBadge.translationY = 0f
            pullRefreshBadge.scaleX = 1f
            pullRefreshBadge.scaleY = 1f
        }
        .start()
}

internal fun MainActivity.hidePullRefreshIndicator(triggerReload: Boolean) {
    if (!isPullRefreshInitialized()) return
    val gen = ++pullRefreshGeneration
    pullRefreshBadge.animate().cancel()
    pullRefreshIcon.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        spinner?.reset()
        return
    }
    spinner?.setSpinning(false)
    pullRefreshBadge.animate()
        .translationY(-dpF(38))
        .alpha(0f)
        .scaleX(0.65f)
        .scaleY(0.65f)
        .setStartDelay(0)
        .setDuration(if (triggerReload) 220 else 280)
        .setInterpolator(SpringMotion.overscrollSettle)
        .withEndAction {
            if (gen != pullRefreshGeneration) return@withEndAction
            spinner?.reset()
            pullRefreshIcon.scaleX = 1f
            pullRefreshIcon.scaleY = 1f
            pullRefreshBadge.visibility = View.GONE
            pullRefreshBadge.translationY = 0f
            pullRefreshBadge.scaleX = 1f
            pullRefreshBadge.scaleY = 1f
        }
        .start()
}

internal fun MainActivity.pageWidth(): Int =
    if (webView.width > 0) webView.width else resources.displayMetrics.widthPixels

private fun MainActivity.beginNewPageDrag() {
    webView.animate().cancel()
    webView.alpha = 1f
    commandBarOverlay.animate().cancel()
    applyCommandBarTheme()
    commandBarSuggestions = emptyList()
    if (commandBarInput.text?.isNotEmpty() == true) {
        commandBarInput.setText("")
    }
    commandBarClearBtn.visibility = View.GONE
    refreshCommandBarResults(excludeActiveTab = false)
    commandBarVisible = true
    commandBarOverlay.visibility = View.VISIBLE
    commandBarOverlay.alpha = 1f
    commandBarOverlay.translationX = pageWidth().toFloat()
    newPagePreview = commandBarOverlay
}

private fun MainActivity.applyNewPageDrag(dx: Float) {
    val preview = newPagePreview ?: return
    val w = pageWidth().toFloat()
    val m = (-dx).coerceIn(0f, w)
    webView.translationX = -m
    preview.translationX = w - m
}

private fun MainActivity.finishNewPageDrag(dx: Float) {
    val threshold = minOf(pageWidth() * 0.35f, dpF(260))
    if (-dx >= threshold) commitNewPage() else cancelNewPageDrag()
}

private fun MainActivity.commitNewPage() {
    val preview = newPagePreview ?: return
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    preview.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(0f).setDuration(160).start()
    webView.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(-w).setDuration(160)
        .withEndAction {
            // Swap under the already-visible command bar: create the tab
            // for real only now, point the active state at it, and focus
            // the input without rebuilding a different screen.
            val activeFav = state.activeFavorite()
            val originSpaceId = space.id
            val originTabId = space.activeTab()?.id ?: -1L
            val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
            state.activeFavoriteTabId = -1L
            space.tabs += tab
            space.activeTabId = tab.id
            if (activeFav != null) {
                commandBarOriginFavoriteTabId = activeFav.tabId
                commandBarOriginSpaceId = -1L
                commandBarOriginTabId = -1L
            } else {
                commandBarOriginFavoriteTabId = -1L
                commandBarOriginSpaceId = originSpaceId
                commandBarOriginTabId = originTabId
            }
            swipeGuardId = tab.id
            swipeGuardUrl = tab.url
            webView.translationX = 0f
            webView.alpha = 1f
            preview.translationX = 0f
            showTabWebView(tab, quietInitialLoad = true)
            showKeyboard(commandBarInput)
            saveState()
            refreshSidebarDynamic()
            if (newPagePreview === preview) newPagePreview = null
            pageAnimBusy = false
        }
        .start()
}

private fun MainActivity.cancelNewPageDrag() {
    val preview = newPagePreview ?: run {
        webView.translationX = 0f
        return
    }
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    preview.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(w).setDuration(160).start()
    webView.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(0f).setDuration(160)
        .withEndAction {
            preview.translationX = 0f
            if (preview === commandBarOverlay) {
                hideCommandBar()
            } else {
                root.removeView(preview)
            }
            if (newPagePreview === preview) newPagePreview = null
            pageAnimBusy = false
        }
        .start()
}

/** Pinch or interruption mid-drag: snap back with no tab created. */
private fun MainActivity.abortNewPageDrag() {
    val preview = newPagePreview ?: return
    preview.animate().cancel()
    webView.animate().cancel()
    webView.translationX = 0f
    preview.translationX = 0f
    if (preview === commandBarOverlay) {
        hideCommandBar()
    } else {
        root.removeView(preview)
    }
    newPagePreview = null
}

// ---- Tab operations -----------------------------------------------------------
/**
 * Entrance for page changes other than the left swipe — a new tab
 * from the float button and tab switches alike: a plain short
 * fade, no sideways motion. Only the swipe path slides (via the
 * finger-tracked preview in the page gestures), because only
 * there does the finger's movement give the motion a meaning.
 */
internal fun MainActivity.animatePageFade() {
    webView.animate().cancel()
    webView.translationX = 0f
    webView.alpha = 0f
    webView.animate().alpha(1f).setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).setDuration(200).start()
}

/**
 * Safari-style back / forward transition: captures the outgoing
 * page into a temporary ImageView snapshot so the two layers
 * slide independently with a parallax reveal and soft edge shadow
 * instead of translating a single fading WebView.
 * - back: the snapshot slides out to the right while the WebView
 *   (destination) slides in from slightly left (-28%) underneath.
 * - forward: the snapshot slides slightly left (-28%) underneath
 *   while the WebView (destination) slides in from the right.
 */

private fun MainActivity.captureWebViewSnapshot(): android.graphics.Bitmap? {
    val w = webView.width
    val h = webView.height
    if (w <= 0 || h <= 0) return null
    return try {
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        webView.draw(canvas)
        bmp
    } catch (_: Exception) {
        null
    }
}

private fun MainActivity.animateNavSlide(backward: Boolean, snapshot: android.graphics.Bitmap?) {
    val w = pageWidth().toFloat()
    webView.animate().cancel()
    navSnapshotView?.let { old ->
        old.animate().cancel()
        root.removeView(old)
        navSnapshotView = null
    }
    if (snapshot == null) {
        val dist = w * 0.35f
        webView.translationX = if (backward) -dist else dist
        webView.alpha = 0.55f
        webView.animate().translationX(0f).alpha(1f).setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).setDuration(220)
            .withEndAction {
                webView.translationX = 0f
                webView.alpha = 1f
            }
            .start()
        return
    }
    val overlay = android.widget.ImageView(this).apply {
        setImageBitmap(snapshot)
        scaleType = android.widget.ImageView.ScaleType.FIT_XY
        elevation = if (backward) dpF(6) else 0f
        isClickable = false
    }
    navSnapshotView = overlay
    val webIndex = root.indexOfChild(webContainer).coerceAtLeast(0)
    // Back: snapshot ABOVE webContainer so outgoing page slides off to reveal destination.
    // Forward: snapshot BELOW webContainer so incoming page slides over the outgoing page.
    val insertIndex = if (backward) webIndex + 1 else webIndex
    val snapLp = FrameLayout.LayoutParams(-1, -1).apply {
        leftMargin = if (isTwoPaneActive) sidebarWidth else 0
    }
    root.addView(overlay, insertIndex, snapLp)

    val parallax = w * 0.28f
    val duration = 260L
    val interp = android.view.animation.DecelerateInterpolator()

    if (backward) {
        overlay.translationX = 0f
        webView.translationX = -parallax
        webView.alpha = 1f
        overlay.animate().translationX(w).setStartDelay(0).setDuration(duration).setInterpolator(interp).start()
        webView.animate().translationX(0f).setStartDelay(0).setDuration(duration).setInterpolator(interp)
            .withEndAction {
                root.removeView(overlay)
                if (navSnapshotView === overlay) navSnapshotView = null
                snapshot.recycle()
            }
            .start()
    } else {
        overlay.translationX = 0f
        webView.translationX = w
        webView.alpha = 1f
        overlay.animate().translationX(-parallax).setStartDelay(0).setDuration(duration).setInterpolator(interp).start()
        webView.animate().translationX(0f).setStartDelay(0).setDuration(duration).setInterpolator(interp)
            .withEndAction {
                root.removeView(overlay)
                if (navSnapshotView === overlay) navSnapshotView = null
                snapshot.recycle()
            }
            .start()
    }
}

internal fun MainActivity.goBackAnimated() {
    if (!webView.canGoBack()) return
    val snap = captureWebViewSnapshot()
    webView.goBack()
    animateNavSlide(backward = true, snapshot = snap)
}

internal fun MainActivity.goForwardAnimated() {
    if (!webView.canGoForward()) return
    val snap = captureWebViewSnapshot()
    webView.goForward()
    animateNavSlide(backward = false, snapshot = snap)
}
