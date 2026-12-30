package ai.muse.archproto

import android.view.MotionEvent
import android.webkit.WebView
import kotlin.math.abs

internal fun MainActivity.installPageGestures(targetWebView: WebView) {
    var gesture: PageGesture? = null
    var downX = 0f
    var downY = 0f
    var probeUrl: String? = null
    var probeJs: String? = null
    var root = false
    var webTouchCancelled = false
    val velocity = HorizontalSwipeTracker()

    fun atTop() = targetWebView.scrollY <= 1 && !targetWebView.canScrollVertically(-1)

    fun begin(ev: MotionEvent) {
        downX = ev.rawX
        downY = ev.rawY
        webTouchCancelled = false
        velocity.begin(ev)
        val top = atTop()
        gesture = PageGesture(dpF(1), top, pageAnimBusy)
        probeUrl = targetWebView.url
        root = isNewTabUrl(probeUrl)
        val w = targetWebView.width
        val h = targetWebView.height
        probeJs = if (top && !root && w > 0 && h > 0) {
            PageScrollProbe.buildProbeJs(ev.x / w, ev.y / h)
        } else null
    }

    // 引き下げ時だけ、タッチ開始地点がページ本体かを確認する。
    fun probe(current: PageGesture) {
        val script = probeJs ?: return
        probeJs = null
        (targetWebView as? ArchWebView)?.onScrollProbeEvaluation?.invoke()
        targetWebView.evaluateJavascript(script) { raw ->
            if (gesture !== current || targetWebView.url != probeUrl) return@evaluateJavascript
            root = when (PageScrollProbe.parse(raw)) {
                PageScrollProbe.Owner.ROOT -> true
                PageScrollProbe.Owner.WRAPPER -> targetWebView.canScrollVertically(1)
                null -> false
            }
        }
    }

    fun sendTouch(ev: MotionEvent, action: Int) {
        val start = if (action == MotionEvent.ACTION_DOWN) ev.eventTime else ev.downTime
        val event = MotionEvent.obtain(start, ev.eventTime, action, ev.x, ev.y, 0)
        try {
            targetWebView.onTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    fun move(current: PageGesture, ev: MotionEvent): Boolean {
        val sidebarBlocks = sidebarOpen && !isTwoPaneActive
        val commandBarBlocks = commandBarVisible && current.mode != PageSwipeMode.NEW_PAGE_DRAG
        if (current.mode == PageSwipeMode.IGNORED || sidebarBlocks || commandBarBlocks) return webTouchCancelled
        velocity.track(ev)
        val dx = ev.rawX - downX
        val dy = ev.rawY - downY
        val top = atTop()
        if (dy > abs(dx) && top && targetWebView.url == probeUrl) probe(current)
        val previous = current.mode
        val wasArmed = current.armed
        current.move(dx, dy, top, root && targetWebView.url == probeUrl, space.activeTab()?.id == swipeGuardId)
        // プル更新から上へ押し戻してページスクロールへ復帰した瞬間のみ WebView へタッチを戻す。
        // OPEN_SIDEBAR / NEW_PAGE_DRAG 中に毎フレーム ACTION_DOWN を再送しないよう previous を確認する。
        if (webTouchCancelled && previous == PageSwipeMode.PULL_TO_REFRESH && !current.pulling) {
            resetPullRefreshIndicatorImmediate()
            sendTouch(ev, MotionEvent.ACTION_DOWN)
            webTouchCancelled = false
        }
        when (current.mode) {
            PageSwipeMode.OPEN_SIDEBAR -> {
                if (!webTouchCancelled) {
                    sendTouch(ev, MotionEvent.ACTION_CANCEL)
                    webTouchCancelled = true
                }
                if (previous != current.mode) beginSidebarDrag()
                applySidebarDrag(dx)
            }
            PageSwipeMode.NEW_PAGE_DRAG -> {
                if (!webTouchCancelled) {
                    sendTouch(ev, MotionEvent.ACTION_CANCEL)
                    webTouchCancelled = true
                }
                if (previous != current.mode) beginNewPageDrag()
                applyNewPageDrag(dx)
            }
            PageSwipeMode.PULL_TO_REFRESH -> {
                if (!webTouchCancelled) {
                    sendTouch(ev, MotionEvent.ACTION_CANCEL)
                    webTouchCancelled = true
                }
                if (current.armed && !wasArmed) {
                    hapticTick(targetWebView)
                    pulsePullRefreshArmed()
                }
                updatePullRefreshIndicator(current.progress, current.armed)
            }
            else -> Unit
        }
        return webTouchCancelled
    }

    fun finish(current: PageGesture, ev: MotionEvent): Boolean {
        val released = ev.actionMasked == MotionEvent.ACTION_UP
        val vx = if (released) velocity.finishAndGetXVelocity(ev) else {
            velocity.release()
            0f
        }
        when (current.mode) {
            PageSwipeMode.OPEN_SIDEBAR ->
                if (released) finishSidebarDrag(ev.rawX - downX, vx) else cancelSidebarDrag()
            PageSwipeMode.NEW_PAGE_DRAG ->
                if (released) finishNewPageDrag(ev.rawX - downX, vx) else cancelNewPageDrag()
            PageSwipeMode.PULL_TO_REFRESH -> {
                // ACTION_MOVE は InputConsumer のリサンプリングで先読み外挿され得るため、
                // ACTION_UP の実座標で最終的な引き下げ量を再評価する。
                if (released) {
                    current.move(
                        ev.rawX - downX,
                        ev.rawY - downY,
                        atTop(),
                        root && targetWebView.url == probeUrl,
                        space.activeTab()?.id == swipeGuardId
                    )
                }
                if (released && current.armed && targetWebView.url == probeUrl && atTop()) {
                    val generation = startPullRefreshSpinning()
                    pullRefreshBadge.postDelayed({ dismissPullRefreshIndicator(generation) }, 640L)
                    targetWebView.reload()
                } else dismissPullRefreshIndicator(pullRefreshGeneration)
            }
            else -> Unit
        }
        gesture = null
        return webTouchCancelled
    }

    targetWebView.setOnTouchListener { _, ev ->
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            begin(ev)
            return@setOnTouchListener false
        }
        val current = gesture ?: return@setOnTouchListener false
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                velocity.release()
                if (current.mode == PageSwipeMode.OPEN_SIDEBAR) cancelSidebarDrag()
                if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) abortNewPageDrag()
                if (current.pulling) resetPullRefreshIndicatorImmediate()
                current.ignore()
                webTouchCancelled
            }
            MotionEvent.ACTION_MOVE -> move(current, ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finish(current, ev)
            else -> webTouchCancelled
        }
    }
}
