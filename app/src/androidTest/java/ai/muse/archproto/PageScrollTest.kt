package ai.muse.archproto

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** ページ内スクロールと引っ張り更新が WebView のタッチ操作を奪わないことを確かめる。 */
class PageScrollTest : UiJourneyTestBase() {

    @Test
    fun nestedScroll_neverInterceptsPendingHitTest() {
        val ctx = instrumentation.targetContext
        val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        awaitState("seed state written", 30_000) { true }
        lateinit var view: ArchWebView
        instrumentation.runOnMainSync {
            view = ArchWebView(activity) { false }
            view.settings.blockNetworkLoads = true
            activity.addContentView(view, android.view.ViewGroup.LayoutParams(-1, -1))
            activity.installPageGestures(view)
            view.settings.javaScriptEnabled = true
            view.loadData("""
                <!doctype html><meta name="viewport" content="width=device-width">
                <style>html,body{margin:0;height:100%;overflow:hidden} main{height:100%;overflow:auto}</style>
                <main><div style="height:400vh">Scrollable list</div></main>
            """.trimIndent(), "text/html", "UTF-8")
        }

        val loaded = java.util.concurrent.CountDownLatch(1)
        awaitCondition("nested list displayed with stationary root") {
            instrumentation.runOnMainSync {
                if (view.height > 0 && !view.canScrollVertically(1) && !activity.commandBarVisible) {
                    view.evaluateJavascript("document.querySelector('main')?.scrollHeight > innerHeight") { raw ->
                        if (raw == "true") loaded.countDown()
                    }
                }
            }
            loaded.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        instrumentation.runOnMainSync {
            // 同じUI処理内で送信し、高速な端末でもMOVEの前にJSの応答が届かないようにする。
            run {
                val start = SystemClock.uptimeMillis() - 100
                fun touch(action: Int, elapsed: Long, y: Float) {
                    val event = MotionEvent.obtain(start, start + elapsed, action,
                        view.width / 2f, view.height * y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                }
                touch(MotionEvent.ACTION_DOWN, 0, 0.75f)
                touch(MotionEvent.ACTION_MOVE, 80, 0.95f)
                val intercepted = activity.pullRefreshBadge.visibility == android.view.View.VISIBLE
                touch(MotionEvent.ACTION_CANCEL, 100, 0.5f)
                assertFalse("Intercepted before hit test", intercepted)
            }
        }
    }

    private data class ScrollTrace(var minY: Float = 0f, var maxY: Float = 0f, var badgeY: Float? = null) {
        val maxAbs get() = maxOf(kotlin.math.abs(minY), kotlin.math.abs(maxY))
    }

    // Scroll fixtures share setup/input/assertions but are separate @Tests.
    // If one document shape fails, CI still proves (or rejects) the others.
    private inner class ScrollFixture {
        val activity: MainActivity
        lateinit var view: ArchWebView

        init {
            val ctx = instrumentation.targetContext
            val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
            activity = instrumentation.startActivitySync(intent) as MainActivity
            awaitState("seed state written", 30_000) { true }
            instrumentation.runOnMainSync {
                view = ArchWebView(activity) { false }
                view.settings.blockNetworkLoads = true
                activity.addContentView(view, android.view.ViewGroup.LayoutParams(-1, -1))
                activity.installPageGestures(view)
                view.settings.javaScriptEnabled = true
                assertEquals(android.view.View.OVER_SCROLL_NEVER, view.overScrollMode)
                assertEquals(android.view.View.OVER_SCROLL_NEVER, activity.tabRecycler.overScrollMode)
            }
            awaitCondition("web view ready") {
                var ready = false
                instrumentation.runOnMainSync {
                    ready = view.width > 0 && view.height > 0 && !activity.commandBarVisible
                }
                ready
            }
        }

        fun js(script: String): String? {
            val answer = java.util.concurrent.atomic.AtomicReference<String?>()
            val done = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                view.evaluateJavascript(script) { raw ->
                    answer.set(raw)
                    done.countDown()
                }
            }
            assertTrue("JS evaluation timed out", done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            return answer.get()
        }

        fun nativeCanScrollDown(): Boolean {
            var result = false
            instrumentation.runOnMainSync { result = view.canScrollVertically(1) }
            return result
        }

        fun load(name: String, body: String, rootStationary: Boolean = true) {
            instrumentation.runOnMainSync {
                view.loadDataWithBaseURL("https://scroll-fixture.invalid/$name", """
                    <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
                    <style>
                        html,body{margin:0;height:100%;overflow:hidden;user-select:none}
                        .list{height:100%;overflow-y:auto}
                    </style>
                    <body data-fixture="$name">$body</body>
                """.trimIndent(), "text/html", "UTF-8", null)
            }
            awaitCondition("$name fixture ready") {
                js("document.body && document.body.dataset.fixture === '$name'") == "true" &&
                    nativeCanScrollDown() != rootStationary
            }
            awaitVisualState()
        }

        // A JS-ready document is not necessarily the frame currently drawn or
        // hit-tested by the compositor. Wait for its visual state before input.
        fun awaitVisualState() {
            val drawn = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                view.postVisualStateCallback(SystemClock.uptimeMillis(), object : android.webkit.WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        view.postOnAnimation { view.postOnAnimation { drawn.countDown() } }
                    }
                })
            }
            assertTrue("WebView visual state not ready", drawn.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }

        /**
         * Full DOWN/MOVE/UP on separate UI turns; wait for the renderer's
         * production DOWN probe to answer before moving.
         *
         * viaWindow sends real screen-coordinate input through UiAutomation
         * for the frame baseline and Arch comparison.
         */
        fun swipe(
            startY: Float = 0.8f, endY: Float = 0.3f,
            steps: Int = 20, stepDelayMs: Long = 20L, viaWindow: Boolean = true,
            reverseTo: Float? = null,
            onMove: ((Float, Boolean) -> Unit)? = null,
            // フリックの速度はイベント時刻から計算される。注入の遅れで指が止まった扱いに
            // ならないよう、指定時は時刻を実時間でなくこの間隔で刻む。
            eventIntervalMs: Long? = null,
            afterDown: () -> Unit = {}
        ): ScrollTrace {
            val location = IntArray(2)
            var width = 0
            var height = 0
            instrumentation.runOnMainSync {
                view.getLocationOnScreen(location)
                width = view.width
                height = view.height
            }
            val downTime = SystemClock.uptimeMillis()
            val trace = ScrollTrace()
            var translation = 0f
            fun sample() {
                translation = view.translationY
                trace.minY = minOf(trace.minY, translation)
                trace.maxY = maxOf(trace.maxY, translation)
                val badge = activity.pullRefreshBadge
                if (badge.visibility == android.view.View.VISIBLE) trace.badgeY = badge.translationY
            }
            var eventCount = 0
            fun eventTime(): Long {
                val interval = eventIntervalMs ?: return SystemClock.uptimeMillis()
                val time = downTime + interval * eventCount++
                // 未来の時刻の入力は作れないので、追いつくまで待つ。
                SystemClock.sleep(maxOf(0L, time - SystemClock.uptimeMillis()))
                return time
            }
            fun event(action: Int, y: Float) {
                if (viaWindow) {
                    val touch = MotionEvent.obtain(downTime, eventTime(), action,
                        location[0] + width / 2f, location[1] + height * y, 0)
                    touch.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try {
                        assertTrue("window input injection failed", instrumentation.uiAutomation.injectInputEvent(touch, true))
                    } finally {
                        touch.recycle()
                    }
                    instrumentation.runOnMainSync {
                        if (action == MotionEvent.ACTION_MOVE) sample()
                    }
                } else {
                    instrumentation.runOnMainSync {
                        val touch = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                            width / 2f, height * y, 0)
                        touch.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        view.dispatchTouchEvent(touch)
                        touch.recycle()
                        if (action == MotionEvent.ACTION_MOVE) sample()
                    }
                }
            }
            // Injection can report success even when InputDispatcher cancels
            // the stream on competing input and drops subsequent MOVE/UP.
            val window = activity.window
            val boundaries = mutableListOf<Int>()
            val original = window.callback
            if (viaWindow) instrumentation.runOnMainSync {
                window.callback = object : android.view.Window.Callback by original {
                    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                        if (event.actionMasked != MotionEvent.ACTION_MOVE) boundaries.add(event.actionMasked)
                        return original.dispatchTouchEvent(event)
                    }
                }
            }
            try {
                event(MotionEvent.ACTION_DOWN, startY)
                afterDown()

                for (i in 1..steps) {
                    event(MotionEvent.ACTION_MOVE, startY + (endY - startY) * i / steps.toFloat())
                    onMove?.invoke(translation, false)
                    SystemClock.sleep(stepDelayMs)
                }
                if (reverseTo != null) {
                    for (i in 1..steps) {
                        event(MotionEvent.ACTION_MOVE, endY + (reverseTo - endY) * i / steps.toFloat())
                        onMove?.invoke(translation, true)
                        SystemClock.sleep(stepDelayMs)
                    }
                }
            } finally {
                try {
                    event(MotionEvent.ACTION_UP, reverseTo ?: endY)
                } finally {
                    if (viaWindow) instrumentation.runOnMainSync { window.callback = original }
                }
            }
            if (viaWindow) assertEquals("Window input interrupted: ${boundaries.map(MotionEvent::actionToString)}",
                listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), boundaries)
            return trace
        }

        fun scrollTop(expression: String): Double = js(expression)?.toDoubleOrNull() ?: -1.0

        fun assertScrollIncreased(name: String, top: String, before: Double, diagnostics: String? = null,
                                  minDelta: Double = 30.0) {
            var lastTop = before
            try {
                awaitCondition("$name actual scrollTop increased") {
                    lastTop = scrollTop(top)
                    lastTop > before + minDelta
                }
            } catch (failure: AssertionError) {
                val extra = diagnostics?.let { js(it) }
                fail("$name scrollTop $before -> $lastTop, context=$extra; ${failure.message}")
            }
        }

        fun assertNoVisualBounce(name: String, trace: ScrollTrace) {
            assertEquals("$name unexpectedly showed refresh: $trace", null, trace.badgeY)
            assertTrue("$name visibly moved the whole WebView: $trace", trace.maxAbs < density)
        }

        fun assertPullOnly(name: String, trace: ScrollTrace) {
            assertTrue("$name moved the page: $trace", trace.maxAbs < density)
            assertTrue("$name did not reveal the indicator: $trace", (trace.badgeY ?: -40 * density) > -30 * density)
        }

        fun checkScrollable(name: String, top: String, viaWindow: Boolean = true, diagnostics: String? = null) {
            val diagnostic = "$name scroll"
            assertEquals("$diagnostic starts unscrolled", 0.0, scrollTop(top), 0.0)
            val trace = swipe(viaWindow = viaWindow)
            assertScrollIncreased(diagnostic, top, 0.0, diagnostics)
            assertNoVisualBounce(diagnostic, trace)
        }

        fun maxScroll(list: String): Double = scrollTop("$list.scrollHeight - $list.clientHeight")

        fun awaitScrollerIdle(list: String) {
            var last = -1.0
            var stable = 0
            awaitCondition("scroller motion settled", pollMs = 250) {
                val value = scrollTop("$list.scrollTop")
                stable = if (last >= 0 && kotlin.math.abs(value - last) < 1.0) stable + 1 else 0
                last = value
                stable >= 2
            }
        }

        fun putScrollTop(list: String, position: Double) {
            awaitScrollerIdle(list)
            // 前の更新表示が消えてから次の開始位置を設定する。
            awaitSettled("previous fling before repositioning")
            // CSSOM rounds scrollHeight and clientHeight to integers, while scrollTop
            // can be fractional. Let Chromium clamp to the actual end on high-DPI displays.
            val target = if (position > 0 && position == maxScroll(list)) "$list.scrollHeight" else position.toString()
            js("$list.scrollTop=$target; true")
            awaitCondition("scroller prepositioned at $position") {
                kotlin.math.abs(scrollTop("$list.scrollTop") - position) < 3.0
            }
            awaitVisualState()
        }

        fun verifyInnerEdges(name: String, list: String) {
            // putScrollTop waits for motion to settle before repositioning.
            val max = maxScroll(list)
            assertTrue("$name has genuine scroll range", max > 200)
            putScrollTop(list, max - 50)
            var reached = false
            var returned = false
            val trace = swipe(0.85f, 0.25f, reverseTo = 0.75f, onMove = { _, reversing ->
                if (!reversing && !reached) reached = max - scrollTop("$list.scrollTop") in -1.0..3.0
                if (reversing && !returned) returned = scrollTop("$list.scrollTop") in 0.0..(max - 30)
            })
            assertTrue("$name reached bottom and reversed before UP", reached && returned)
            assertNoVisualBounce("$name bottom and reversal", trace)
            putScrollTop(list, 50.0)
            js("window.innerVisualOnlyNonce='no-root-refresh'; true")
            assertNoVisualBounce("$name upper edge", swipe(0.25f, 0.75f))
            assertTrue("$name reached top", scrollTop("$list.scrollTop") in 0.0..3.0)
            awaitSettled("$name inner top")
            assertEquals("Inner top never refreshes", "\"no-root-refresh\"", js("window.innerVisualOnlyNonce"))
        }

        fun awaitSettled(name: String) {
            awaitCondition("$name spring settled") {
                var settled = false
                instrumentation.runOnMainSync {
                    settled = activity.pullRefreshBadge.visibility != android.view.View.VISIBLE && kotlin.math.abs(view.translationY) < 1f
                }
                settled
            }
        }
    }

    @Test
    fun nestedRealEdges_keepPageStillDuringReversal() {
        val f = ScrollFixture()
        f.load("nested-edges", """<main class="list" style="overscroll-behavior:contain" id="list"><div style="height:400vh">Rows</div></main>""")
        f.verifyInnerEdges("contained list", "document.getElementById('list')")
    }

    @Test
    fun nestedScroll_fullSwipesPreserveWebViewTouch() {
        val f = ScrollFixture()
        f.load("nested", """<main class="list" id="list"><div style="height:400vh">Rows</div></main>""")
        val top = "document.getElementById('list').scrollTop"
        f.checkScrollable("nested", top)
        val beforeFling = f.scrollTop(top)
        f.assertNoVisualBounce("Quick nested swipe", f.swipe(steps = 5, stepDelayMs = 8L))
        f.assertScrollIncreased("quick nested swipe", top, beforeFling)
        f.awaitSettled("nested fling")
        f.verifyInnerEdges("nested", "document.getElementById('list')")

        f.load("shadow", """
            <div id="host" style="height:100%"></div>
            <script>
                document.getElementById('host').attachShadow({mode:'open'}).innerHTML=
                    '<main id="list" style="height:100%;overflow-y:auto"><div style="height:400vh">Rows</div></main>';
            </script>
        """.trimIndent())
        val shadowList = "document.getElementById('host').shadowRoot.getElementById('list')"
        f.checkScrollable("shadow", "$shadowList.scrollTop")
        f.verifyInnerEdges("shadow", shadowList)
    }

    @Test
    fun iframeScroll_nativeWebViewBaseline() {
        verifyIframeScroller(archEnabled = false)
    }

    @Test
    fun iframeScroll_preservesNativeWebViewTouch() {
        verifyIframeScroller(archEnabled = true)
    }

    private fun verifyIframeScroller(archEnabled: Boolean) {
        // Use independent activities/processes for the control and Arch tests.
        // This also avoids reloading an opaque history URL while the control's
        // fling or compositor state is still active.
        val f = ScrollFixture()
        if (!archEnabled) instrumentation.runOnMainSync { f.view.setOnTouchListener(null) }
        val name = if (archEnabled) "iframe-arch" else "iframe-baseline"
        val body = """
            <iframe id="frame" style="display:block;width:100%;height:100%;border:0"
                srcdoc="<!doctype html><meta name='viewport' content='width=device-width, initial-scale=1'>
                    <style>html,body{margin:0;height:100%;overflow:hidden}main{height:100%;overflow-y:auto}</style>
                    <main id='list'><div style='height:400vh'>Rows</div></main>
                    <script>
                        window.events={touchstart:0,touchmove:0,touchend:0,touchcancel:0};
                        ['touchstart','touchmove','touchend','touchcancel'].forEach(function(type){
                            document.addEventListener(type,function(){window.events[type]++;},{passive:true});
                        });
                    </script>">
            </iframe>
            <script>
                window.outerEvents={touchstart:0,touchmove:0,touchend:0,touchcancel:0};
                ['touchstart','touchmove','touchend','touchcancel'].forEach(function(type){
                    document.addEventListener(type,function(){window.outerEvents[type]++;},{passive:true});
                });
            </script>
        """.trimIndent()
        val list = "document.getElementById('frame').contentDocument.getElementById('list')"
        val diagnostics = "JSON.stringify({frame:document.getElementById('frame').contentWindow.events," +
            "outer:window.outerEvents,viewport:[innerWidth,innerHeight]," +
            "rect:document.getElementById('frame').getBoundingClientRect().toJSON()})"
        f.load(name, body)
        awaitCondition("$name inner scroller ready") {
            f.js("!!$list && $list.scrollHeight > $list.clientHeight") == "true"
        }
        f.awaitVisualState()

        // Use the identical real input path in both tests and require actual
        // scrollTop progression. The baseline must pass independently.
        f.checkScrollable(name, "$list.scrollTop", viaWindow = true, diagnostics = diagnostics)
        if (archEnabled) f.verifyInnerEdges(name, list)
    }

    @Test
    fun opaqueFrameScroll_keepsPageStill() {
        val f = ScrollFixture()
        // The sandbox gives this fixture a distinct opaque origin. The child
        // voluntarily reports test-only scroll metrics via postMessage; the
        // Arch probe cannot and does not read its DOM.
        f.load("opaque-frame", """
            <iframe id="frame" sandbox="allow-scripts" style="display:block;width:100%;height:100%;border:0"
                srcdoc="<!doctype html><meta name='viewport' content='width=device-width, initial-scale=1'>
                    <style>html,body{margin:0;height:100%;overflow:hidden}main{height:100%;overflow-y:auto}</style>
                    <main id='list'><div style='height:400vh'>Rows</div></main>
                    <script>
                        var list=document.getElementById('list');
                        function report(){parent.postMessage({fixture:true,top:list.scrollTop,max:list.scrollHeight-list.clientHeight},'*');}
                        list.addEventListener('scroll',report);
                        window.addEventListener('message',function(e){if(e.data==='bottom'){list.scrollTop=list.scrollHeight;report();}});
                        window.addEventListener('load',report);
                    </script>"></iframe>
            <script>
                window.addEventListener('message',function(e){
                    if(e.source===document.getElementById('frame').contentWindow&&e.data&&e.data.fixture)
                        window.frameState=e.data;
                });
            </script>
        """.trimIndent())
        awaitCondition("opaque child reported its real scroll range") {
            f.js("!!window.frameState && window.frameState.max>200") == "true"
        }
        f.awaitVisualState()
        assertEquals("Opaque frame DOM is not read", "true",
            f.js("document.getElementById('frame').contentDocument === null"))
        val top = "window.frameState.top"
        f.checkScrollable("opaque frame", top)
        f.awaitSettled("opaque middle")

        f.js("document.getElementById('frame').contentWindow.postMessage('bottom','*'); true")
        awaitCondition("opaque child confirmed real bottom") {
            val actual = f.scrollTop(top)
            val max = f.scrollTop("window.frameState.max")
            actual >= 0.0 && max > 200 && max - actual < 3.0
        }
        f.awaitVisualState()
        f.assertNoVisualBounce("opaque bottom", f.swipe())
        val until = SystemClock.uptimeMillis() + 550
        while (SystemClock.uptimeMillis() < until) {
            instrumentation.runOnMainSync { assertTrue(kotlin.math.abs(f.view.translationY) < density) }
            SystemClock.sleep(16)
        }
        f.awaitSettled("opaque frame")
    }

    @Test
    fun growingNestedScroll_preservesGestureAfterLayoutChanges() {
        val f = ScrollFixture()
        f.load("growing", """
            <main class="list" id="list"><div id="rows" style="height:100%">Rows</div></main>
            <script>
              (function() {
                var list = document.getElementById('list');
                window.__growDiag = { expanded: false, ended: false, oldEnd: 0, maxTopBeforeEnd: 0, scrollEvents: 0, touchMoves: 0 };
                list.addEventListener('touchmove', function() {
                  if (window.__growDiag.expanded && !window.__growDiag.ended) {
                    window.__growDiag.touchMoves++;
                    if (list.scrollTop > window.__growDiag.maxTopBeforeEnd) {
                      window.__growDiag.maxTopBeforeEnd = list.scrollTop;
                    }
                  }
                }, { passive: true });
                list.addEventListener('scroll', function() {
                  if (window.__growDiag.expanded && !window.__growDiag.ended) {
                    window.__growDiag.scrollEvents++;
                    if (list.scrollTop > window.__growDiag.maxTopBeforeEnd) {
                      window.__growDiag.maxTopBeforeEnd = list.scrollTop;
                    }
                  }
                }, { passive: true });
                list.addEventListener('touchend', function() {
                  if (window.__growDiag.expanded) window.__growDiag.ended = true;
                }, { passive: true });
              })();
            </script>
        """.trimIndent())
        val top = "document.getElementById('list').scrollTop"

        f.assertNoVisualBounce("Growing list on stale DOWN state", f.swipe {
            assertEquals("true", f.js("document.getElementById('rows').style.height='300vh'; " +
                "document.getElementById('list').scrollHeight > document.getElementById('list').clientHeight"))
        })

        // Some WebViews latch the original owner for the first touch; the new
        // scroll range must progress on the next full swipe at the latest.
        val before = f.scrollTop(top)
        f.assertNoVisualBounce("Expanded list", f.swipe())
        f.assertScrollIncreased("expanded list", top, before)

        var moves = 0
        val list = "document.getElementById('list')"
        val oldEnd = f.maxScroll(list)
        // 下端直前に配置して最初の数 MOVE で下端へ到達・そのまま拡張を跨ぐ。
        // onMove 内の同期 JS ポーリングを廃し、ページ側イベントで非ブロッキング記録する (#112)。
        val startPos = (oldEnd - 16.0).coerceAtLeast(0.0)
        f.putScrollTop(list, startPos)
        var expandVisualMs = 0L
        var expandedMaxScroll = 0.0
        val edge = f.swipe(0.85f, 0.15f, steps = 32, stepDelayMs = 24L, onMove = { _, _ ->
            if (++moves == 4) {
                val t0 = SystemClock.uptimeMillis()
                assertEquals(
                    "true",
                    f.js(
                        "document.getElementById('rows').style.height='500vh'; " +
                            "window.__growDiag.oldEnd=$oldEnd; " +
                            "window.__growDiag.maxTopBeforeEnd=$list.scrollTop; " +
                            "window.__growDiag.expanded=true; " +
                            "$list.scrollHeight > $oldEnd + $list.clientHeight"
                    )
                )
                // scrollHeight の更新だけでは描画側に新しいスクロール範囲が届いたとは限らない。
                // 指を離さずに反映を待ち、残りの MOVE で進んだかを確認する。
                f.awaitVisualState()
                expandVisualMs = SystemClock.uptimeMillis() - t0
                expandedMaxScroll = f.maxScroll(list)
            }
        })
        f.assertNoVisualBounce("list growth at bottom", edge)
        val diagJson = f.js("JSON.stringify(window.__growDiag)")
        val finalTop = f.scrollTop(top)
        val maxTopBeforeEnd = f.scrollTop("window.__growDiag.maxTopBeforeEnd")
        assertTrue(
            "Growth did not resume before UP: oldEnd=$oldEnd, expandedMax=$expandedMaxScroll, " +
                "maxTopBeforeEnd=$maxTopBeforeEnd, finalTop=$finalTop, moves=$moves, " +
                "expandVisualMs=$expandVisualMs, diag=$diagJson",
            maxTopBeforeEnd > oldEnd + 30.0
        )
        awaitCondition("native scrolling continued after growth") {
            f.scrollTop(top) > oldEnd + 30.0
        }
        f.awaitSettled("list growth")
    }

    @Test
    fun emptyInnerGrowingInsideRoot_doesNotStealTouchForRefresh() {
        val f = ScrollFixture()
        val list = "document.getElementById('list')"
        f.load("growth-inside-root", """
            <style>html,body{height:auto;overflow:visible}</style>
            <main id="list" style="height:100vh;overflow-y:auto">
                <div id="rows" style="height:100%">Rows</div>
            </main><div style="height:400vh">Root rows</div>
            <script>
                var list=document.getElementById('list'), lastY=0;
                window.fixtureEnds=0; window.fixtureCancels=0;
                list.addEventListener('touchstart',function(e){lastY=e.touches[0].clientY;});
                list.addEventListener('touchmove',function(e){
                    var y=e.touches[0].clientY;
                    list.scrollTop+=lastY-y;
                    lastY=y;
                    e.preventDefault();
                },{passive:false});
                list.addEventListener('touchend',function(){window.fixtureEnds++;});
                list.addEventListener('touchcancel',function(){window.fixtureCancels++;});
            </script>
        """.trimIndent(), rootStationary = false)
        assertEquals(0.0, f.maxScroll(list), 0.0)
        var movedBeforeUp = false
        val trace = f.swipe(0.2f, 0.75f, steps = 28, stepDelayMs = 24L,
            onMove = { y, _ ->
                if (f.scrollTop("$list.scrollTop") in 0.0..480.0 && kotlin.math.abs(y) < density) movedBeforeUp = true
            }, afterDown = {
                assertEquals("true", f.js("document.getElementById('rows').style.height='400vh'; $list.scrollTop=600; $list.scrollTop>=590"))
            })
        assertTrue("Expanded inner must scroll during the original touch", movedBeforeUp)
        awaitCondition("Original touch ended normally") { f.js("window.fixtureEnds") == "1" }
        assertEquals("Growing inner must not be cancelled as root refresh", "0", f.js("window.fixtureCancels"))
        assertEquals("The underlying root was not reloaded", "true", f.js("document.body.dataset.fixture === 'growth-inside-root'"))
        f.assertNoVisualBounce("dynamic inner owner", trace)
        f.awaitSettled("growth in root")
    }

    @Test
    fun scriptedScroll_keepsTouchThroughMisidentifiedEdge() {
        val f = ScrollFixture()
        // A web app can scroll its own overflow-hidden element using touch
        // events, without exposing a native root or overflow-auto scroll range.
        f.load("scripted", """
            <div id="list" style="height:100%;overflow:hidden;touch-action:none">
                <div style="height:400vh">Rows</div>
            </div>
            <script>
                var list=document.getElementById('list'), lastY=0;
                window.endCount=0; window.cancelCount=0;
                list.addEventListener('touchstart',function(e){lastY=e.touches[0].clientY;});
                list.addEventListener('touchmove',function(e){
                    var y=e.touches[0].clientY;
                    list.scrollTop+=lastY-y;
                    lastY=y;
                    e.preventDefault();
                },{passive:false});
                list.addEventListener('touchend',function(){window.endCount++;});
                list.addEventListener('touchcancel',function(){window.cancelCount++;});
            </script>
        """.trimIndent())

        f.assertNoVisualBounce("script-owned scroll before edge", f.swipe())
        f.assertScrollIncreased("scripted scroll through a misleading edge",
            "document.getElementById('list').scrollTop", 0.0, "window.endCount", minDelta = 100.0)
        awaitCondition("scripted list received touchend") { f.js("window.endCount") == "1" }
        val list = "document.getElementById('list')"
        f.putScrollTop(list, f.maxScroll(list))
        val edge = f.swipe()
        f.assertNoVisualBounce("script-owned bottom", edge)
        awaitCondition("script-owned edge receives touchend") { f.js("window.endCount") == "2" }
        assertEquals("Visual edges never cancel scripted touch", "0", f.js("window.cancelCount"))
        f.awaitSettled("script-owned bottom")
    }

    @Test
    fun pageGesture_respectsEmbeddedContentAndCss() {
        val f = ScrollFixture()
        val style = "<style>html,body{height:auto;overflow:visible}</style>"
        val rows = "<div style='height:400vh'>Root</div>"
        f.load("map", style + "<canvas style='width:100%;height:100vh'></canvas>" + rows, false)
        f.assertNoVisualBounce("map on scrolling document", f.swipe(0.2f, 0.6f))
        f.load("none", style + "<style>html{overscroll-behavior-y:none}</style>" + rows, false)
        f.assertNoVisualBounce("CSS suppresses overscroll", f.swipe(0.2f, 0.6f))
        f.load("contained", style + "<style>html{overscroll-behavior-y:contain}</style>" + rows, false)
        f.js("window.unchanged=true")
        val trace = f.swipe(0.2f, 0.6f)
        f.assertNoVisualBounce("contained root", trace)
        f.awaitSettled("contained root")
        assertEquals("Contained root does not reload", "true", f.js("window.unchanged"))
    }

    @Test
    fun horizontalSwipe_yieldsOnlyWhereThePageUsesIt() {
        val f = ScrollFixture()
        f.load("claims", """
            <div id="claim" style="height:25vh">Swiped by the page</div>
            <div id="row" style="height:25vh;overflow-x:auto"><div style="width:300vw">Wide row</div></div>
            <div style="height:50vh">Plain area</div>
            <script>
                document.getElementById('claim').addEventListener('touchmove',
                    function(e) { e.preventDefault(); }, { passive: false });
            </script>
        """.trimIndent())
        // この WebView はプール外なので、読み込み後に同じスクリプトを入れる。
        f.js(PageSwipeClaim.SCRIPT)

        /** 画面の割合で指を横に動かし、サイドバーが開いたかを返してから閉じる。 */
        fun opensSidebar(y: Float, fromX: Float, toX: Float): Boolean {
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int, fraction: Float) = instrumentation.runOnMainSync {
                val view = f.view
                val x = view.width * (fromX + (toX - fromX) * fraction)
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, view.height * y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN, 0f)
            for (i in 1..20) {
                SystemClock.sleep(16)
                touch(MotionEvent.ACTION_MOVE, i / 20f)
            }
            touch(MotionEvent.ACTION_UP, 1f)
            SystemClock.sleep(600)
            var open = false
            instrumentation.runOnMainSync {
                open = f.activity.sidebarOpen
                if (open) f.activity.closeSidebar()
            }
            if (open) {
                SystemClock.sleep(600)
                f.awaitVisualState()
            }
            return open
        }

        assertTrue("plain area opens the sidebar", opensSidebar(0.75f, 0.25f, 0.85f))
        assertFalse("the page prevents the touch", opensSidebar(0.12f, 0.25f, 0.85f))
        assertTrue("edge swipe always belongs to the app", opensSidebar(0.12f, 0.02f, 0.7f))
        assertTrue("a row at its start cannot scroll further back", opensSidebar(0.37f, 0.25f, 0.85f))
        assertFalse("a row scrolls forward", opensSidebar(0.37f, 0.75f, 0.2f))
        awaitCondition("row scrolled") { f.js("document.getElementById('row').scrollLeft > 0") == "true" }
        SystemClock.sleep(800)
        assertFalse("a scrolled row scrolls back", opensSidebar(0.37f, 0.25f, 0.85f))
    }

    @Test
    fun rootScroll_staysStillAtBothEdges() {
        val f = ScrollFixture()
        f.load("root", """<style>html,body{height:auto;overflow:visible}</style><div style="height:400vh">Rows</div>""",
            rootStationary = false)
        var shortPullFraction = 0f
        instrumentation.runOnMainSync {
            shortPullFraction = (60f * density / f.view.height).coerceAtMost(0.2f)
        }
        val pull = f.swipe(0.4f, 0.4f + shortPullFraction)
        f.assertPullOnly("root", pull)
        f.awaitSettled("top")
        assertEquals("true", f.js("document.body.dataset.fixture === 'root'"))
        f.checkScrollable("root", "document.scrollingElement.scrollTop")
        f.putScrollTop("document.scrollingElement", f.maxScroll("document.scrollingElement"))
        awaitCondition("real document bottom reached") {
            !f.nativeCanScrollDown() && f.js("document.scrollingElement.scrollTop > 0") == "true"
        }
        val offsets = mutableListOf<Float>()
        val bottom = f.swipe(onMove = { y, _ ->
            offsets.add(y)
            if (offsets.size == 10) SystemClock.sleep(350)
        })
        f.assertNoVisualBounce("held bottom", bottom)
        repeat(30) {
            instrumentation.runOnMainSync { assertEquals(0f, f.view.translationY, 0.01f) }
            SystemClock.sleep(16)
        }
        f.awaitSettled("bottom")
    }

    @Test
    fun emptyWrapper_keepsPageStillAndAllowsRefresh() {
        val f = ScrollFixture()
        f.load("wrapped-root", """
            <style>html,body{height:auto;overflow:visible}</style>
            <arch-shell style="display:block"><div id="wrapper" style="overflow-x:auto">
                <div style="height:400vh">Root document rows</div>
            </div></arch-shell>
        """.trimIndent(), rootStationary = false)
        assertEquals("Overflow wrapper has no vertical scroll range", 0.0,
            f.scrollTop("document.getElementById('wrapper').scrollHeight - document.getElementById('wrapper').clientHeight"), 0.0)
        f.checkScrollable("wrapped root", "document.scrollingElement.scrollTop")
        f.putScrollTop("document.scrollingElement", f.maxScroll("document.scrollingElement"))
        val bottom = f.swipe(0.85f, 0.25f, steps = 28, stepDelayMs = 24L)
        f.assertNoVisualBounce("wrapped bottom", bottom)
        f.awaitSettled("wrapped root bottom")
        f.putScrollTop("document.scrollingElement", 0.0)
        var pullFraction = 0f
        instrumentation.runOnMainSync { pullFraction = (60f * density / f.view.height).coerceAtMost(0.2f) }
        val top = f.swipe(0.4f, 0.4f + pullFraction)
        f.assertPullOnly("wrapped root", top)
        f.awaitSettled("wrapped root top")
    }

    @Test
    fun scrollProbeQueries_skipUpwardAndMiddleSwipes() {
        val f = ScrollFixture()
        val list = "document.getElementById('list')"
        val calls = java.util.concurrent.atomic.AtomicInteger()
        f.load("probe-inner", """<main class="list" id="list"><div style="height:1600vh">Rows</div></main>""")
        instrumentation.runOnMainSync { f.view.onScrollProbeEvaluation = { calls.incrementAndGet() } }
        val trace = f.swipe(0.80f, 0.30f, steps = 30, stepDelayMs = 24L)
        f.assertNoVisualBounce("long inner middle swipe", trace)
        f.assertScrollIncreased("long inner middle swipe", "$list.scrollTop", 0.0)
        f.awaitScrollerIdle(list)
        f.awaitSettled("long middle swipe")

        val innerCalls = calls.get()
        assertEquals("Upward inner swipe", 0, innerCalls)
        SystemClock.sleep(400)
        assertEquals("No additional probe while idle after inner gesture", innerCalls, calls.get())

        f.load("probe-root", """<style>html,body{height:auto;overflow:visible}</style><div style="height:1600vh">Rows</div>""",
            rootStationary = false)
        val before = calls.get()
        val root = f.swipe(0.80f, 0.30f, steps = 30, stepDelayMs = 24L)
        f.assertNoVisualBounce("long root middle swipe", root)
        f.assertScrollIncreased("long root middle swipe", "document.scrollingElement.scrollTop", 0.0)
        f.awaitScrollerIdle("document.scrollingElement")
        f.awaitSettled("long root swipe")
        val rootCalls = calls.get() - before
        assertEquals("Upward root swipe", 0, rootCalls)
        val middle = f.scrollTop("document.scrollingElement.scrollTop")
        assertTrue("Root scrolled before reversing", middle > 0)
        f.assertNoVisualBounce("middle downward", f.swipe(0.3f, 0.5f))
        assertEquals("Downward swipe started below the top", before, calls.get())
        val atIdle = calls.get()
        SystemClock.sleep(400)
        assertEquals("No additional probe while idle after root gesture", atIdle, calls.get())
        instrumentation.sendStatus(100, android.os.Bundle().apply {
            putString("stream", "Probe bridge calls for 30 MOVEs: inner=$innerCalls root=$rootCalls; idle=0")
        })
    }

    @Test
    fun innerFling_reachesEdgeWithoutPageBounce() {
        val f = ScrollFixture()
        val list = "document.getElementById('list')"
        f.load("inner-fling", """
            <main class="list" id="list" style="overscroll-behavior-y:contain">
                <div style="height:1200vh">Rows</div>
            </main>
            <script>
              (function() {
                var el = document.getElementById('list');
                window.__releaseTop = -1;
                el.addEventListener('touchend', function() {
                  window.__releaseTop = el.scrollTop;
                }, { passive: true });
              })();
            </script>
        """.trimIndent())
        val max = f.maxScroll(list)
        val height = f.scrollTop("$list.clientHeight")

        // The same real window input is used away from the edge and near it.
        // Record release scrollTop in the page's touchend handler instead of
        // calling synchronous evaluateJavascript inside onMove (which stalls
        // the gap between the last MOVE and UP on SwiftShader and kills fling velocity).
        f.js("window.__releaseTop = -1; true")
        val middle = f.swipe(0.80f, 0.35f, steps = 6, stepDelayMs = 5L, eventIntervalMs = 10L)
        f.assertNoVisualBounce("inner fling in middle during touch", middle)
        var middleDisplacement = 0f
        val middleDeadline = SystemClock.uptimeMillis() + 2_000L
        while (SystemClock.uptimeMillis() < middleDeadline) {
            instrumentation.runOnMainSync { middleDisplacement = maxOf(middleDisplacement, kotlin.math.abs(f.view.translationY)) }
            SystemClock.sleep(16)
        }
        val middleReleaseTop = f.scrollTop("window.__releaseTop")
        val middleTop = f.scrollTop("$list.scrollTop")
        assertTrue("Middle fling really scrolled and did not reach either edge: $middleTop / $max",
            middleTop > 30.0 && middleTop < max - 30.0)
        assertTrue("No delayed middle fling bounce: $middleDisplacement", middleDisplacement < density)
        assertTrue("Control gesture must show actual native post-UP inertia: before=$middleReleaseTop after=$middleTop",
            middleReleaseTop > 30.0 && middleTop > middleReleaseTop + 15.0)
        // Choose a distance strictly between measured drag and final coast:
        // the second physical swipe should stop before the true edge during
        // touch but reach it after UP. No JS scroll writes during the fling.
        val remaining = middleReleaseTop + (middleTop - middleReleaseTop) * 0.45
        assertTrue("Adequate calibrated scroll distance: $remaining", remaining < max - height)
        f.putScrollTop(list, max - remaining)

        f.js("window.__releaseTop = -1; true")
        val drag = f.swipe(0.80f, 0.35f, steps = 6, stepDelayMs = 5L, eventIntervalMs = 10L)
        f.assertNoVisualBounce("inner fling before release", drag)
        var minY = 0f
        val deadline = SystemClock.uptimeMillis() + 2_100L
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync { minY = minOf(minY, f.view.translationY) }
            assertTrue("Inner inertia moved the page: $minY", minY > -density)
            SystemClock.sleep(16)
        }
        val preReleaseTop = f.scrollTop("window.__releaseTop")
        assertTrue("Still short of the actual edge on last MOVE: $preReleaseTop / $max",
            preReleaseTop > max - remaining + 30.0 && preReleaseTop < max - 3.0)
        val finalTop = f.scrollTop("$list.scrollTop")
        val detail = "drag release=$preReleaseTop, final=$finalTop, max=$max, translation=$minY"
        assertTrue("Actual native fling must reach the real inner bottom: $detail", finalTop >= 0.0 && max - finalTop in -1.0..3.0)
        assertTrue("No page bounce on arrival: $detail", minY > -density)
        f.awaitSettled("inner momentum")
    }

    @Test
    fun innerBoundaryLetsScrollableAncestorContinue() {
        val f = ScrollFixture()
        val list = "document.getElementById('list')"
        f.load("scroll-chain", """
            <style>html,body{height:auto;overflow:visible}</style>
            <main id="list" style="height:100vh;overflow-y:auto;overscroll-behavior-y:auto">
                <div style="height:300vh">Rows</div>
            </main><div style="height:400vh">Outer content</div>
        """.trimIndent(), rootStationary = false)
        val end = f.maxScroll(list)
        assertTrue("inner list has a real range", end > 200)
        f.putScrollTop(list, end)
        val atBottom = f.scrollTop("$list.scrollTop")
        assertEquals("inner list at end", end, atBottom, 1.0)
        val rootTop = "document.scrollingElement.scrollTop"
        val trace = f.swipe()
        f.assertNoVisualBounce("inner bottom while ancestor still scrolls", trace)
        f.assertScrollIncreased("root continues the inner chain", rootTop, 0.0)
        assertEquals("inner position stays clamped", atBottom, f.scrollTop("$list.scrollTop"), 0.01)
    }

    @Test
    fun rootPullRefresh_armedPullReloadsExactlyOnce() {
        verifyRootRefresh(wrapped = false)
    }

    @Test
    fun wrappedRootPullRefresh_armedPullReloadsExactlyOnce() {
        verifyRootRefresh(wrapped = true)
    }

    @Test
    fun rootPullRefresh_pauseDoesNotResetHeldPull() {
        verifyRootRefresh(wrapped = false, pause = true)
    }

    private fun verifyRootRefresh(wrapped: Boolean, pause: Boolean = false) {
        val f = ScrollFixture()
        val url = "https://root-refresh-fixture.invalid/visit"
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val rows = """<div id="root-fixture" style="height:400vh">Rows</div>"""
        val contents = if (wrapped) """<arch-shell style="display:block"><div style="overflow-x:auto">$rows</div></arch-shell>""" else rows
        val html = """<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
            <body style="margin:0">$contents</body>"""
        instrumentation.runOnMainSync {
            f.view.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(view: android.webkit.WebView,
                    request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                    if (request.url.toString() == url && request.isForMainFrame) {
                        requests.incrementAndGet()
                        return android.webkit.WebResourceResponse("text/html", "UTF-8", 200, "OK",
                            mapOf("Cache-Control" to "no-store"),
                            java.io.ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                    }
                    return android.webkit.WebResourceResponse(
                        "text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
                }
                override fun onPageStarted(view: android.webkit.WebView, loadedUrl: String, icon: android.graphics.Bitmap?) {
                    if (loadedUrl == url) starts.incrementAndGet()
                }
            }
            f.view.settings.blockNetworkLoads = false
            f.view.loadUrl(url)
        }
        awaitCondition("offline root refresh fixture loaded") {
            starts.get() > 0 && requests.get() > 0 && f.nativeCanScrollDown() &&
                f.js("!!document.getElementById('root-fixture')") == "true"
        }
        f.awaitVisualState()
        val initial = starts.get()
        var unit = 0f
        instrumentation.runOnMainSync { unit = density / f.view.height }
        fun pull(distance: Int, delay: Long, reverse: Boolean = false, hold: Boolean = false) {
            val before = starts.get()
            val requestCount = requests.get()
            val offsets = mutableListOf<Float>()
            val trace = f.swipe(0.25f, 0.25f + distance * unit, steps = if (hold) 24 else 8,
                stepDelayMs = delay, reverseTo = if (reverse) 0.25f + 50 * unit else null,
                onMove = { _, _ ->
                    instrumentation.runOnMainSync {
                        val badge = f.activity.pullRefreshBadge
                        offsets.add(if (badge.visibility == android.view.View.VISIBLE) badge.translationY else -36 * density)
                    }
                    if (hold && offsets.size == 12) SystemClock.sleep(350)
                })
            f.assertPullOnly("pull $distance dp", trace)
            if (reverse) assertTrue("Indicator must follow reversal: $offsets", offsets.last() < offsets.maxOrNull()!!)
            if (hold) assertTrue("Held pull reset: $offsets", offsets[11] > -20 * density &&
                offsets.last() > offsets[11] && offsets.zipWithNext().all { (a, b) -> b >= a })
            val expected = if (distance >= 104 && !reverse) 1 else 0
            if (expected == 1) awaitCondition("reload for $distance dp / $delay ms: $offsets") {
                starts.get() > before && requests.get() > requestCount
            }
            f.awaitSettled("pull $distance dp")
            f.awaitVisualState()
            assertEquals("Reload count for $distance dp / $delay ms", before + expected, starts.get())
            assertEquals("Request count", requestCount + expected, requests.get())
        }
        if (pause) pull(130, 24, hold = true) else {
            pull(100, 5)
            pull(130, 24, reverse = true)
            pull(130, 5)
            pull(110, 48)
        }
        assertEquals(initial + (if (pause) 1 else 2), starts.get())
    }
}
