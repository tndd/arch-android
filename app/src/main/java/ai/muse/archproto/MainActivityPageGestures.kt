package ai.muse.archproto

import android.view.MotionEvent
import android.view.VelocityTracker
import android.webkit.WebView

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

    fun probeScrollability(current: PageGesture, ev: MotionEvent) {
        val url = targetWebView.url
        if (isNewTabUrl(url) || url == "about:blank") {
            current.scrollMask = 0
            return
        }
        val w = targetWebView.width.toFloat()
        val h = targetWebView.height.toFloat()
        if (url.isNullOrBlank() || w <= 0f || h <= 0f) return
        val js = PageScrollProbe.buildProbeJs(ev.x / w, ev.y / h)
        targetWebView.evaluateJavascript(js) { raw ->
            current.scrollMask = PageScrollProbe.parseMask(raw)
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
        if (!current.overscrolling) {
            // 端で一度キャンセルしたタッチ列を現在位置から再開する。
            sendSyntheticActionToWebView(ev, MotionEvent.ACTION_DOWN)
            return false
        }
        if (current.offset > 0f && current.refreshEligible) {
            if (current.armed && !wasArmed) {
                hapticTick(targetWebView)
                pulsePullRefreshArmed()
            }
            updatePullRefreshIndicator(targetWebView.translationY, current.progress, current.armed)
        }
        return true
    }

    fun move(current: PageGesture, ev: MotionEvent): Boolean {
        addRawVelocitySample(ev)
        if (current.mode == PageSwipeMode.IGNORED || sidebarOpen || commandBarVisible) {
            lastRawY = ev.rawY
            return false
        }
        if (ev.findPointerIndex(activePointerId) < 0) return current.overscrolling

        // WebView自体が移動するため、差分は画面座標で計算する。
        val dx = ev.rawX - downRawX
        val step = ev.rawY - lastRawY
        lastRawY = ev.rawY
        if (current.observingPage) {
            current.resolve(page, dx, ev.rawY - downRawY, step, targetWebView.translationY, motion.dimension)
            if (current.overscrolling) {
                motion.interrupt()
                sendSyntheticActionToWebView(ev, MotionEvent.ACTION_CANCEL)
            } else if (current.mode != PageSwipeMode.UNDECIDED) {
                motion.settleIfDisplaced()
                if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) beginNewPageDrag()
            }
        }

        // 横スワイプは監視のみ。上下端を引っ張る間だけイベントを消費する。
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
        if (released && current.observingPage && targetWebView is ArchWebView) {
            targetWebView.recordTouchReleaseVelocity(velocity)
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
        return current.overscrolling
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
                false
            }
            MotionEvent.ACTION_MOVE -> gesture?.let { move(it, ev) } ?: false
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gesture?.let { finish(it, ev) } ?: false
            else -> false
        }
    }
}
