package ai.muse.archproto

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.VelocityTracker
import android.webkit.WebView
import java.util.Locale
import kotlin.math.abs

/**
 * Lightweight DOM scrollability probe for touch-down coordinates.
 * Prevents WebView's root-only `canScrollVertically()` check from hijacking
 * touches inside nested scrollable containers (e.g. YouTube mobile watch page
 * bottom panels / comments / description drawers and SPAs with inner scrollers).
 */
internal object PageScrollProbe {
    const val FLAG_CAN_SCROLL_UP = 1
    const val FLAG_CAN_SCROLL_DOWN = 2
    const val FLAG_HAS_INNER_SCROLLER = 4
    const val PROBE_WAIT_BUDGET_MS = 48L

    fun buildProbeJs(normX: Float, normY: Float): String {
        val nx = String.format(Locale.US, "%.4f", normX.coerceIn(0f, 1f))
        val ny = String.format(Locale.US, "%.4f", normY.coerceIn(0f, 1f))
        return """
            (function(){
              try{
                var x=Math.round($nx*(window.innerWidth||1));
                var y=Math.round($ny*(window.innerHeight||1));
                var el=document.elementFromPoint(x,y);
                var up=0,down=0,inner=0;
                var root=document.scrollingElement||document.documentElement;
                while(el&&el!==document.documentElement){
                  var st=window.getComputedStyle(el);
                  var oy=st?st.overflowY:'';
                  var isScrollableStyle=(oy==='auto'||oy==='scroll'||oy==='overlay');
                  var isScrollableBody=(el===document.body&&el!==root&&oy!=='hidden'&&oy!=='clip');
                  if((isScrollableStyle||isScrollableBody)&&el.scrollHeight>el.clientHeight+2){
                    if(el!==root) inner=4;
                    if(el.scrollTop>1) up=1;
                    if(el.scrollTop+el.clientHeight<el.scrollHeight-2) down=2;
                  }
                  if(el.parentElement){
                    el=el.parentElement;
                  }else{
                    var rn=el.getRootNode?el.getRootNode():null;
                    el=(rn&&rn.host)?rn.host:null;
                  }
                }
                if(root&&root.scrollHeight>root.clientHeight+2){
                  if(root.scrollTop>1) up=1;
                  if(root.scrollTop+root.clientHeight<root.scrollHeight-2) down=2;
                }
                return up|down|inner;
              }catch(e){return 0;}
            })();
        """.trimIndent()
    }

    fun parseMask(rawResult: String?): Int {
        if (rawResult.isNullOrBlank() || rawResult == "null") return 0
        return rawResult.trim().trim('"').toIntOrNull() ?: 0
    }
}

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
    var downScrollY = 0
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
    var domProbeSeq = 0
    var domProbePending = false
    var domProbeDownTimeMs = 0L
    var domScrollMask = 0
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

    fun isDomProbeStillSettling(eventTimeMs: Long): Boolean =
        domProbePending && (eventTimeMs - domProbeDownTimeMs) < PageScrollProbe.PROBE_WAIT_BUDGET_MS

    fun canEnterTopOverscroll(eventTimeMs: Long): Boolean {
        if (!isAtTop()) return false
        if (isDomProbeStillSettling(eventTimeMs)) return false
        if ((domScrollMask and PageScrollProbe.FLAG_HAS_INNER_SCROLLER) != 0) return false
        val rootScrolledDuringGesture = targetWebView.scrollY != downScrollY
        if (!rootScrolledDuringGesture && (domScrollMask and PageScrollProbe.FLAG_CAN_SCROLL_UP) != 0) {
            return false
        }
        return true
    }

    fun canEnterBottomOverscroll(eventTimeMs: Long): Boolean {
        if (!isAtBottom()) return false
        if (isDomProbeStillSettling(eventTimeMs)) return false
        if ((domScrollMask and PageScrollProbe.FLAG_HAS_INNER_SCROLLER) != 0) return false
        val rootScrolledDuringGesture = targetWebView.scrollY != downScrollY
        if (!rootScrolledDuringGesture && (domScrollMask and PageScrollProbe.FLAG_CAN_SCROLL_DOWN) != 0) {
            return false
        }
        return true
    }

    fun probeDomScrollabilityAt(ev: MotionEvent) {
        val seq = ++domProbeSeq
        domScrollMask = 0
        domProbeDownTimeMs = ev.downTime
        val url = targetWebView.url
        if (url.isNullOrBlank() || url.startsWith("about:") || isNewTabUrl(url)) {
            domProbePending = false
            return
        }
        val w = targetWebView.width.toFloat()
        val h = targetWebView.height.toFloat()
        if (w <= 0f || h <= 0f) {
            domProbePending = false
            return
        }
        domProbePending = true
        val js = PageScrollProbe.buildProbeJs(ev.x / w, ev.y / h)
        targetWebView.evaluateJavascript(js) { raw ->
            if (seq == domProbeSeq) {
                domScrollMask = PageScrollProbe.parseMask(raw)
                domProbePending = false
            }
        }
    }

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
                downScrollY = targetWebView.scrollY
                lastRawY = ev.rawY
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
                probeDomScrollabilityAt(ev)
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
                        if (dy > 0f && canEnterTopOverscroll(ev.eventTime)) {
                            enterPullToRefresh(ev, initialVisualY = 0f)
                        } else if (dy < 0f && canEnterBottomOverscroll(ev.eventTime)) {
                            enterOverscrollBottom(ev, initialVisualY = 0f)
                        } else if (!isDomProbeStillSettling(ev.eventTime)) {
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
                    if (stepDy > 0.5f && canEnterTopOverscroll(ev.eventTime)) {
                        enterPullToRefresh(ev, initialVisualY = 0f)
                    } else if (stepDy < -0.5f && canEnterBottomOverscroll(ev.eventTime)) {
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
                domProbePending = false
                domScrollMask = 0
                activePointerId = MotionEvent.INVALID_POINTER_ID
                mode = PageSwipeMode.UNDECIDED
                consumedOverscroll
            }
            else -> false
        }
    }
}
