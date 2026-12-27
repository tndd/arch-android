package ai.muse.archproto

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.webkit.WebView
import kotlin.math.abs

internal fun MainActivity.installPageGestures(targetWebView: WebView) {
    val motion = PageOverscrollMotion(this, targetWebView)
    val page = object : PageGesture.Page {
        override val scrollY get() = targetWebView.scrollY
        override val atTop get() = scrollY <= 1 && !targetWebView.canScrollVertically(-1)
        override val atBottom get() = !targetWebView.canScrollVertically(1)
        override val newTabBlocked get() = space.activeTab()?.id == swipeGuardId
    }
    var gesture: PageGesture? = null
    var downRawX = 0f
    var downRawY = 0f
    var lastRawY = 0f
    var activePointerId = MotionEvent.INVALID_POINTER_ID
    var velocityTracker: VelocityTracker? = null
    var webTouchCancelled = false
    var gestureId = 0L
    var captureUrl: String? = null
    var lastVerticalDirection = 0
    var momentumProbe: Runnable? = null
    var momentumToken: Long? = null

    fun momentumDiagnostic(message: () -> String) {
        (targetWebView as? ArchWebView)?.onScrollEdgeDiagnostic?.let { it(message()) }
    }

    fun evaluateProbe(js: String, callback: ((String?) -> Unit)? = null) {
        (targetWebView as? ArchWebView)?.onScrollProbeEvaluation?.invoke()
        targetWebView.evaluateJavascript(js, if (callback == null) null else android.webkit.ValueCallback { callback(it) })
    }

    fun clearProbe(id: Long) {
        if (!isNewTabUrl(targetWebView.url)) evaluateProbe(PageScrollProbe.buildClearJs(id))
    }

    fun stopMomentumProbe(clear: Boolean = true) {
        momentumProbe?.let { targetWebView.removeCallbacks(it) }
        momentumProbe = null
        val id = momentumToken
        momentumToken = null
        if (clear && id != null) clearProbe(id)
    }

    fun probeScrollability(current: PageGesture, ev: MotionEvent, capture: Boolean) {
        val id = gestureId
        val now = SystemClock.uptimeMillis()
        val sequence = current.beginScrollProbe(page.scrollY, now, capture) ?: return
        val url = targetWebView.url
        if (isNewTabUrl(url)) {
            current.acceptScrollProbe(sequence, PageScrollProbe.Snapshot(0, 0.0), now)
            return
        }
        val w = targetWebView.width.toFloat()
        val h = targetWebView.height.toFloat()
        if (w <= 0f || h <= 0f || url != captureUrl) return
        val js = if (capture) PageScrollProbe.buildStartJs(ev.x / w, ev.y / h, id)
            else PageScrollProbe.buildUpdateJs(id)
        // Evaluate after this event has been delivered to WebView, not before
        // its DOWN/MOVE, so hit testing never delays or diverts native input.
        targetWebView.post {
            if ((gesture === current || momentumToken == id) && gestureId == id && targetWebView.url == url) {
                evaluateProbe(js) { raw ->
                    if ((gesture === current || momentumToken == id) && gestureId == id && targetWebView.url == url) {
                        current.acceptScrollProbe(sequence, PageScrollProbe.parseSnapshot(raw), SystemClock.uptimeMillis())
                    }
                }
            }
        }
    }

    /** Follow a measurable inner fling to a real edge; root residual alone is insufficient. */
    fun watchInnerMomentum(current: PageGesture, initial: PageScrollProbe.Snapshot, velocity: Float, direction: Int, id: Long) {
        val url = captureUrl
        val started = SystemClock.uptimeMillis()
        var lastTime = started
        var last = initial
        var lastMovementTime = 0L
        var measuredSpeed = 0f
        var stillSamples = 0
        momentumToken = id
        momentumDiagnostic { "watch start direction=$direction velocity=$velocity initial=$initial" }
        lateinit var task: Runnable
        fun schedule() {
            momentumProbe = task
            targetWebView.postDelayed(task, 100L)
        }
        task = Runnable {
            momentumProbe = null
            if (gesture != null || momentumToken != id || gestureId != id ||
                targetWebView.url != url || SystemClock.uptimeMillis() - started > 1_500L) {
                if (momentumToken == id) stopMomentumProbe()
                return@Runnable
            }
            if (current.hasPendingProbe) {
                schedule()
                return@Runnable
            }
            evaluateProbe(PageScrollProbe.buildUpdateJs(id)) { raw ->
                if (gesture != null || momentumToken != id || gestureId != id || targetWebView.url != url ||
                    SystemClock.uptimeMillis() - started > 1_500L) {
                    if (momentumToken == id) stopMomentumProbe()
                    return@evaluateProbe
                }
                val next = PageScrollProbe.parseSnapshot(raw)
                momentumDiagnostic { "watch sample next=$next last=$last" }
                if (next == null || !PageScrollProbe.hasInnerRange(next.mask)) {
                    stopMomentumProbe()
                    return@evaluateProbe
                }
                val now = SystemClock.uptimeMillis()
                val delta = next.position - last.position
                val down = direction == PageScrollProbe.FLAG_CAN_SCROLL_DOWN
                val advanced = if (down) delta > 0.5 else delta < -0.5
                if (advanced) {
                    val dt = (now - lastTime).coerceAtLeast(1L)
                    measuredSpeed = (abs(delta) * dpF(1) * 1000 / dt).toFloat()
                    lastMovementTime = now
                    stillSamples = 0
                } else {
                    stillSamples++
                }
                val reachedEdge = !PageScrollProbe.allowsOverscroll(last.mask, direction) &&
                    PageScrollProbe.allowsOverscroll(next.mask, direction)
                if (reachedEdge) {
                    // Require real scroll movement immediately before reaching
                    // the edge; a layout change alone is not kinetic impact.
                    if (lastMovementTime != 0L && now - lastMovementTime <= 120L) {
                        val speed = minOf(abs(velocity), measuredSpeed)
                        (targetWebView as? ArchWebView)?.resetTrackedScrollVelocity()
                        momentumDiagnostic { "watch reached real edge: speed=$speed measured=$measuredSpeed" }
                        motion.bounce(speed, down)
                    }
                    stopMomentumProbe()
                } else {
                    last = next
                    lastTime = now
                    if (stillSamples >= 2) stopMomentumProbe() else schedule()
                }
            }
        }
        schedule()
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

    fun dragEdge(current: PageGesture, ev: MotionEvent, step: Float): Boolean {
        val wasPulling = current.mode == PageSwipeMode.PULL_TO_REFRESH
        val wasArmed = current.armed
        current.drag(page, step, SystemClock.uptimeMillis())
        if (wasPulling && (!current.consumesWebTouch || current.offset <= 0f)) resetPullRefreshIndicatorImmediate()
        targetWebView.translationY = SpringMotion.rubberBand(current.offset, motion.dimension)
        // Neither visual edge may cancel or consume the native touch stream.
        // A changing document or imperfect snapshot must never stop scrolling.
        if (current.consumesWebTouch && !webTouchCancelled) {
            sendSyntheticActionToWebView(ev, MotionEvent.ACTION_CANCEL)
            webTouchCancelled = true
        } else if (!current.consumesWebTouch && webTouchCancelled) {
            // Only a previously intercepted pull-to-refresh needs a new DOWN.
            sendSyntheticActionToWebView(ev, MotionEvent.ACTION_DOWN)
            webTouchCancelled = false
        }
        if (!current.overscrolling) return false
        if (current.consumesWebTouch && current.offset > 0f && current.refreshEligible) {
            if (current.armed && !wasArmed) {
                hapticTick(targetWebView)
                pulsePullRefreshArmed()
            }
            updatePullRefreshIndicator(targetWebView.translationY, current.progress, current.armed)
        }
        return current.consumesWebTouch
    }

    fun move(current: PageGesture, ev: MotionEvent): Boolean {
        addRawVelocitySample(ev)
        if (current.mode == PageSwipeMode.IGNORED || sidebarOpen || commandBarVisible) {
            lastRawY = ev.rawY
            return webTouchCancelled
        }
        if (ev.findPointerIndex(activePointerId) < 0) return webTouchCancelled

        // WebView自体が移動するため、差分は画面座標で計算する。
        val dx = ev.rawX - downRawX
        val step = ev.rawY - lastRawY
        lastRawY = ev.rawY
        val dy = ev.rawY - downRawY
        val vertical = abs(dy) >= abs(dx) && abs(step) > 0.5f
        if ((current.observingPage || current.overscrolling) && vertical) {
            lastVerticalDirection = if (step > 0) PageScrollProbe.FLAG_CAN_SCROLL_UP
                else PageScrollProbe.FLAG_CAN_SCROLL_DOWN
            if (current.shouldRefreshProbe(page, lastVerticalDirection, step, SystemClock.uptimeMillis())) {
                probeScrollability(current, ev, capture = false)
            }
        }
        if (current.observingPage) {
            current.resolve(page, dx, dy, step, targetWebView.translationY, motion.dimension, SystemClock.uptimeMillis())
            if (current.overscrolling) {
                motion.interrupt()
            } else if (current.mode != PageSwipeMode.UNDECIDED) {
                motion.settleIfDisplaced()
                if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) beginNewPageDrag()
            }
        }

        // 横スワイプと視覚バウンドは監視のみ。更新の引っ張りだけイベントを消費する。
        when (current.mode) {
            PageSwipeMode.OPEN_SIDEBAR -> if (current.shouldOpenSidebar(dx)) openSidebar()
            PageSwipeMode.NEW_PAGE_DRAG -> applyNewPageDrag(dx)
            PageSwipeMode.PULL_TO_REFRESH, PageSwipeMode.OVERSCROLL_TOP, PageSwipeMode.OVERSCROLL_BOTTOM ->
                return dragEdge(current, ev, step)
            else -> Unit
        }
        return false
    }

    fun finish(current: PageGesture, ev: MotionEvent): Boolean {
        addRawVelocitySample(ev)
        velocityTracker?.computeCurrentVelocity(1000, dpF(5000))
        val velocity = velocityTracker?.yVelocity ?: 0f
        velocityTracker?.recycle()
        velocityTracker = null
        val released = ev.actionMasked == MotionEvent.ACTION_UP
        val canFling = released && !webTouchCancelled && abs(velocity) > dpF(100) &&
            lastVerticalDirection != 0 && current.observingPage
        val releaseDirection = if (velocity > 0) PageScrollProbe.FLAG_CAN_SCROLL_UP
            else PageScrollProbe.FLAG_CAN_SCROLL_DOWN
        val initial = current.lastSnapshot(SystemClock.uptimeMillis(), 300L)
        momentumDiagnostic { "release mode=${current.mode} velocity=$velocity direction=$releaseDirection vertical=$lastVerticalDirection canFling=$canFling initial=$initial pending=${current.hasPendingProbe}" }
        if (targetWebView is ArchWebView && canFling && releaseDirection == lastVerticalDirection &&
            !current.hasKnownInnerOwner) {
            targetWebView.recordTouchReleaseVelocity(velocity, true)
        }
        if (canFling && current.observingPage && releaseDirection == lastVerticalDirection &&
            initial != null && PageScrollProbe.hasInnerRange(initial.mask) &&
            !PageScrollProbe.allowsOverscroll(initial.mask, releaseDirection)
        ) {
            watchInnerMomentum(current, initial, velocity, releaseDirection, gestureId)
        } else {
            clearProbe(gestureId)
        }
        when (current.mode) {
            PageSwipeMode.NEW_PAGE_DRAG ->
                if (released) finishNewPageDrag(ev.rawX - downRawX) else cancelNewPageDrag()
            PageSwipeMode.PULL_TO_REFRESH -> if (released && current.armed) {
                motion.refresh()
            } else {
                hidePullRefreshIndicator(triggerReload = false)
                motion.settle(velocity)
            }
            PageSwipeMode.OVERSCROLL_TOP, PageSwipeMode.OVERSCROLL_BOTTOM -> motion.settle(velocity)
            else -> motion.settleIfDisplaced(restart = true)
        }
        gesture = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        val consumed = webTouchCancelled
        webTouchCancelled = false
        return consumed
    }

    if (targetWebView is ArchWebView) {
        targetWebView.isManualOverscrollActive = { gesture?.overscrolling == true || motion.holding }
        targetWebView.cancelOverscroll = {
            stopMomentumProbe()
            clearProbe(gestureId)
            motion.interrupt()
            targetWebView.translationY = 0f
            targetWebView.resetTrackedScrollVelocity()
        }
        targetWebView.onResidualOverscroll = { residual ->
            val direction = if (residual < 0) PageScrollProbe.FLAG_CAN_SCROLL_UP
                else PageScrollProbe.FLAG_CAN_SCROLL_DOWN
            gesture?.let { current ->
                if (direction == lastVerticalDirection && (current.observingPage || current.overscrolling)) {
                    current.recordNativeResidual(direction, SystemClock.uptimeMillis())
                }
            }
        }
        targetWebView.onEdgeOverscroll = { speed, atBottom ->
            stopMomentumProbe()
            motion.bounce(speed, atBottom)
        }
    }

    targetWebView.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopMomentumProbe()
                gestureId++
                captureUrl = targetWebView.url
                lastVerticalDirection = 0
                activePointerId = ev.getPointerId(0)
                webTouchCancelled = false
                (targetWebView as? ArchWebView)?.resetTrackedScrollVelocity()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                addRawVelocitySample(ev)
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawY = ev.rawY
                val current = PageGesture(dpF(1), page.scrollY, motion.holding, pageAnimBusy)
                gesture = current
                motion.interrupt()
                probeScrollability(current, ev, capture = true)
                false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val current = gesture ?: return@setOnTouchListener false
                if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) abortNewPageDrag()
                if (current.mode == PageSwipeMode.PULL_TO_REFRESH) hidePullRefreshIndicator(triggerReload = false)
                if (current.overscrolling) motion.settle()
                current.ignore()
                clearProbe(gestureId)
                webTouchCancelled
            }
            MotionEvent.ACTION_MOVE -> gesture?.let { move(it, ev) } ?: false
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gesture?.let { finish(it, ev) } ?: false
            else -> webTouchCancelled
        }
    }
}
