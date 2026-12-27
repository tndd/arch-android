package ai.muse.archproto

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

    fun probeScrollability(current: PageGesture, ev: MotionEvent) {
        val scrollY = page.scrollY
        val sequence = current.beginScrollProbe(scrollY) ?: return
        val url = targetWebView.url
        // about:blank can contain real HTML (e.g. a script-written document
        // or a WebView data load); its URL alone is not proof of an edge.
        if (isNewTabUrl(url)) {
            current.acceptScrollProbe(sequence, 0)
            return
        }
        val w = targetWebView.width.toFloat()
        val h = targetWebView.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val js = PageScrollProbe.buildProbeJs(ev.x / w, ev.y / h)
        targetWebView.evaluateJavascript(js) { raw ->
            if (gesture === current && targetWebView.url == url) {
                // The gesture stores the requested offset; a result at an old
                // offset can identify the scroll owner, but cannot confirm this edge.
                current.acceptScrollProbe(sequence, PageScrollProbe.parseMask(raw))
            }
        }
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
        current.drag(page, step)
        if (wasPulling && current.offset <= 0f) resetPullRefreshIndicatorImmediate()
        targetWebView.translationY = SpringMotion.rubberBand(current.offset, motion.dimension)
        // Never cancel or consume a DOWN/MOVE/UP stream for a bottom bounce.
        // A false "bottom" from a WebView/DOM snapshot must not stop native scrolling.
        if (current.consumesWebTouch && !webTouchCancelled) {
            sendSyntheticActionToWebView(ev, MotionEvent.ACTION_CANCEL)
            webTouchCancelled = true
        } else if (!current.consumesWebTouch && webTouchCancelled) {
            // Only a previously intercepted pull-to-refresh needs a new DOWN.
            sendSyntheticActionToWebView(ev, MotionEvent.ACTION_DOWN)
            webTouchCancelled = false
        }
        if (!current.overscrolling) return false
        if (current.offset > 0f && current.refreshEligible) {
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
        if (current.observingPage) {
            val dy = ev.rawY - downRawY
            // If the root has moved to an apparent edge, the DOWN hit-test is stale.
            // Reconfirm the current position asynchronously; meanwhile keep scrolling.
            if (abs(dy) >= abs(dx) &&
                ((step > 0.5f && page.atTop) || (step < -0.5f && page.atBottom))) {
                probeScrollability(current, ev)
            }
            current.resolve(page, dx, dy, step, targetWebView.translationY, motion.dimension)
            if (current.overscrolling) {
                motion.interrupt()
            } else if (current.mode != PageSwipeMode.UNDECIDED) {
                motion.settleIfDisplaced()
                if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) beginNewPageDrag()
            }
        }

        // 横スワイプと下端バウンドは監視のみ。更新の引っ張りだけイベントを消費する。
        when (current.mode) {
            PageSwipeMode.OPEN_SIDEBAR -> if (current.shouldOpenSidebar(dx)) openSidebar()
            PageSwipeMode.NEW_PAGE_DRAG -> applyNewPageDrag(dx)
            PageSwipeMode.PULL_TO_REFRESH, PageSwipeMode.OVERSCROLL_BOTTOM ->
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
        if (released && !webTouchCancelled && targetWebView is ArchWebView &&
            (current.observingPage || current.mode == PageSwipeMode.OVERSCROLL_BOTTOM)
        ) {
            targetWebView.recordTouchReleaseVelocity(velocity, current.allowsRootMomentum)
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
            PageSwipeMode.OVERSCROLL_BOTTOM -> motion.settle(velocity)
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
            motion.interrupt()
            targetWebView.translationY = 0f
            targetWebView.resetTrackedScrollVelocity()
        }
        targetWebView.onEdgeOverscroll = motion::bounce
    }

    targetWebView.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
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
                probeScrollability(current, ev)
                false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val current = gesture ?: return@setOnTouchListener false
                if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) abortNewPageDrag()
                if (current.mode == PageSwipeMode.PULL_TO_REFRESH) hidePullRefreshIndicator(triggerReload = false)
                if (current.overscrolling) motion.settle()
                current.ignore()
                webTouchCancelled
            }
            MotionEvent.ACTION_MOVE -> gesture?.let { move(it, ev) } ?: false
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gesture?.let { finish(it, ev) } ?: false
            else -> webTouchCancelled
        }
    }
}
