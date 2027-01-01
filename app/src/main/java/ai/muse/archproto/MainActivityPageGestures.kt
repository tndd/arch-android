package ai.muse.archproto

import android.os.SystemClock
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
    var downTime = 0L
    // ページの返事を待っている操作と、返事の後に使う指の位置・離した時の速度。
    var asking: PageGesture? = null
    var lastEvent: MotionEvent? = null
    var releaseVelocity: Float? = null

    fun remember(ev: MotionEvent) {
        lastEvent?.recycle()
        lastEvent = MotionEvent.obtain(ev)
    }

    fun atTop() = targetWebView.scrollY <= 1 && !targetWebView.canScrollVertically(-1)

    fun begin(ev: MotionEvent) {
        downX = ev.rawX
        downY = ev.rawY
        webTouchCancelled = false
        velocity.begin(ev)
        downTime = SystemClock.uptimeMillis()
        asking = null
        releaseVelocity = null
        val top = atTop()
        probeUrl = targetWebView.url
        val edge = dpF(PageSwipeClaim.EDGE_ZONE_DP)
        val fromEdge = ev.x < edge || ev.x > targetWebView.width - edge
        gesture = PageGesture(dpF(1), top, pageAnimBusy, asksPage = !fromEdge && !isNewTabUrl(probeUrl))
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

    // ページが使わないと分かったので、アプリの操作を現在の指の位置から始める。
    fun startAnswered(current: PageGesture) {
        val ev = lastEvent ?: return
        val dx = ev.rawX - downX
        val vx = releaseVelocity
        if (vx == null) {
            sendTouch(ev, MotionEvent.ACTION_CANCEL)
            webTouchCancelled = true
        }
        if (current.mode == PageSwipeMode.OPEN_SIDEBAR) {
            beginSidebarDrag()
            applySidebarDrag(dx)
            if (vx != null) finishSidebarDrag(dx, vx)
        } else if (current.mode == PageSwipeMode.NEW_PAGE_DRAG) {
            beginNewPageDrag()
            applyNewPageDrag(dx)
            if (vx != null) finishNewPageDrag(dx, vx)
        }
    }

    fun ask(current: PageGesture) {
        if (asking === current) return
        asking = current
        var answered = false
        fun reply(claimed: Boolean) {
            if (answered || asking !== current) return
            answered = true
            asking = null
            // 返事を待つ間にタブや画面が切り替わっていたら始めない。
            val blocked = (sidebarOpen && !isTwoPaneActive) || commandBarVisible || pageAnimBusy ||
                !targetWebView.isShown
            if (current.answer(claimed) && !blocked) startAnswered(current)
        }
        fun query() {
            if (answered || asking !== current) return
            val maxAge = SystemClock.uptimeMillis() - downTime + 150L
            val js = PageSwipeClaim.queryJs(current.direction, maxAge, released = releaseVelocity != null)
            targetWebView.evaluateJavascript(js) { raw ->
                when (raw) {
                    "true" -> reply(true)
                    "false" -> reply(false)
                    else -> targetWebView.postDelayed({ query() }, PageSwipeClaim.RETRY_MS)
                }
            }
        }
        query()
        targetWebView.postDelayed({ reply(false) }, PageSwipeClaim.ANSWER_TIMEOUT_MS)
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
        remember(ev)
        // 返事が来るまではページにも指を渡し続ける。
        if (current.mode == PageSwipeMode.ASKING_PAGE) {
            if (current.readyToAsk(dx)) ask(current)
            return webTouchCancelled
        }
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
            PageSwipeMode.ASKING_PAGE ->
                // 短く払って離した場合も、返事を待ってから指を離した位置で確定する。
                if (released) {
                    remember(ev)
                    releaseVelocity = vx
                    ask(current)
                } else asking = null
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
