package ai.muse.archproto

import android.view.MotionEvent
import android.view.VelocityTracker
import android.webkit.WebView
import kotlin.math.abs

internal fun MainActivity.installPageGestures(targetWebView: WebView) {
    val motion = PageOverscrollMotion(this, targetWebView)
    val page = object : PageGesture.Page {
        override val atTop get() = targetWebView.scrollY <= 1 && !targetWebView.canScrollVertically(-1)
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
    var lastVerticalDirection = 0
    var probeUrl: String? = null
    var probeJs: String? = null
    var wrapperPending = false
    var moved = false

    fun probe(current: PageGesture, recheck: Boolean = false) {
        val script = probeJs ?: return
        if (targetWebView.url != probeUrl) return
        (targetWebView as? ArchWebView)?.onScrollProbeEvaluation?.invoke()
        targetWebView.evaluateJavascript(script) { raw ->
            if (gesture !== current || targetWebView.url != probeUrl) return@evaluateJavascript
            val owner = PageScrollProbe.parse(raw)
            if (owner != PageScrollProbe.Owner.WRAPPER) {
                current.confirmOwner(owner)
            } else if (recheck) {
                // An empty wrapper can become a scrollable list after DOWN.
                if (!page.atTop || !page.atBottom) current.confirmOwner(PageScrollProbe.Owner.ROOT)
            } else if (moved) {
                probe(current, recheck = true)
            } else {
                wrapperPending = true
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
        if (current.observingPage && vertical) {
            lastVerticalDirection = if (step > 0) 1 else -1
            moved = true
            if (wrapperPending) {
                wrapperPending = false
                probe(current, recheck = true)
            }
        }
        if (current.observingPage) {
            current.resolve(page, dx, dy, step, targetWebView.translationY, motion.dimension)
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
        if (targetWebView is ArchWebView && canFling && current.rootConfirmed &&
            velocity * lastVerticalDirection > 0 && targetWebView.url == probeUrl) {
            targetWebView.recordTouchReleaseVelocity(velocity)
        }
        when (current.mode) {
            PageSwipeMode.NEW_PAGE_DRAG ->
                if (released) finishNewPageDrag(ev.rawX - downRawX) else cancelNewPageDrag()
            PageSwipeMode.PULL_TO_REFRESH -> if (released && current.armed && targetWebView.url == probeUrl && page.atTop) {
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
            motion.interrupt()
            targetWebView.translationY = 0f
            targetWebView.resetTrackedScrollVelocity()
        }
        targetWebView.onEdgeOverscroll = { speed, atBottom ->
            motion.bounce(speed, atBottom)
        }
    }

    targetWebView.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                probeJs = null
                probeUrl = targetWebView.url
                wrapperPending = false
                moved = false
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
                val current = PageGesture(dpF(1), page.atTop, motion.holding, pageAnimBusy)
                gesture = current
                motion.interrupt()
                val w = targetWebView.width
                val h = targetWebView.height
                if (isNewTabUrl(probeUrl)) {
                    current.confirmOwner(PageScrollProbe.Owner.ROOT)
                } else if (w > 0 && h > 0) {
                    probeJs = PageScrollProbe.buildProbeJs(ev.x / w, ev.y / h)
                    targetWebView.post { if (gesture === current) probe(current) }
                }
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
