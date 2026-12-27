package ai.muse.archproto

import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.FileInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Gesture journey tests: the gesture paths that kept breaking on
 * the real device, driven black-box through UiAutomator — real input
 * events through the same pipeline a finger uses — with every verdict
 * read back from the app's own persisted state file (via run-as; the
 * debug build is debuggable) plus on-screen checks where the screen
 * itself is the claim.
 *
 * Two gesture instruments:
 * - UiDevice.swipe for the plain swipes (sidebar summon, row reveals,
 *   the address pill): a fast down-move-up is all those handlers read.
 * - A hand-injected MotionEvent stream for the drags, in two shapes.
 *   The long-press shape holds still past the framework timeout
 *   first, then travels in small steps: the tab list's
 *   ItemTouchHelper arms on the long-press, and a finger that moves
 *   before the timeout turns the press into a scroll instead. The
 *   press-and-move shape starts travelling at once: since v16 the
 *   tiles and the shelf rows arm on the movement threshold alone
 *   (10dp), the long-press having been retired as a gate on the
 *   app's most frequent round trip, so a hold would test a start
 *   the spec no longer has.
 *
 * Waiting is always "poll until the state/screen says so", never a
 * fixed sleep long enough to hope. Every test starts from the seed
 * state, arranged from OUTSIDE the app: the CI driver runs each test
 * method as its own `am instrument` invocation and issues
 * `pm clear` on the app package between runs, while no test process
 * is alive. The clear cannot be done from inside a test — the
 * instrumentation runs in the app's own process, so clearing our own
 * package force-stops the test itself ("Process crashed"). The
 * AndroidX Test Orchestrator was tried for the same job and, under
 * this AGP/UTP combination, never got as far as listing the tests
 * (its services APK was never installed and its shell executor
 * aborted), so the driver-level split is the mechanism that works.
 *
 * What this layer proves: each gesture is accepted, moves what it
 * should, and lands the state where the spec says. What it cannot
 * prove: how the drag feels under a real finger on the Fold — the
 * emulator's touch path is not the device's, so the final call on
 * feel stays with the real device.
 */
class GestureJourneyTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var device: UiDevice

    private val density: Float
        get() = instrumentation.targetContext.resources.displayMetrics.density
    private val rowHPx: Int get() = (MainActivity.TAB_ROW_HEIGHT_DP * density).toInt()

    @Before
    fun setUp() {
        device = UiDevice.getInstance(instrumentation)
    }

    // ---- Shell / state plumbing -------------------------------------------

    private fun shell(cmd: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(cmd)
        return try {
            FileInputStream(pfd.fileDescriptor).bufferedReader().readText()
        } finally {
            pfd.close()
        }
    }

    private fun readState(): JSONObject? = try {
        val raw = shell("run-as $PKG cat files/arch-state.json")
        if (raw.isBlank()) null else JSONObject(raw)
    } catch (e: Exception) {
        null
    }

    private fun awaitState(
        desc: String,
        timeoutMs: Long = 20_000,
        cond: (JSONObject) -> Boolean
    ): JSONObject {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var last: JSONObject? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val s = readState()
            if (s != null) {
                last = s
                if (cond(s)) return s
            }
            SystemClock.sleep(300)
        }
        fail("Timed out waiting for state [$desc]. Last state: $last")
        throw AssertionError("unreachable")
    }

    /** True if the condition held within the timeout (no failure raised). */
    private fun stateBecomes(timeoutMs: Long, cond: (JSONObject) -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val s = readState()
            if (s != null && cond(s)) return true
            SystemClock.sleep(300)
        }
        return false
    }

    private fun space(state: JSONObject): JSONObject {
        val spaces = state.getJSONArray("spaces")
        val currentId = state.getLong("currentSpaceId")
        for (i in 0 until spaces.length()) {
            val s = spaces.getJSONObject(i)
            if (s.getLong("id") == currentId) return s
        }
        return spaces.getJSONObject(0)
    }

    private fun tabsOf(state: JSONObject): List<JSONObject> {
        val tabs = space(state).getJSONArray("tabs")
        return (0 until tabs.length()).map { tabs.getJSONObject(it) }
    }

    private fun foldersOf(state: JSONObject): List<JSONObject> {
        val folders = space(state).optJSONArray("folders") ?: return emptyList()
        return (0 until folders.length()).map { folders.getJSONObject(it) }
    }

    /** URLs of the current space's tabs, in state order (pinned included). */
    private fun tabUrls(state: JSONObject): List<String> =
        tabsOf(state).map { it.getString("url") }

    private fun unpinnedUrls(state: JSONObject): List<String> =
        tabsOf(state).filter { !it.optBoolean("pinned", false) }.map { it.getString("url") }

    private fun activeTabUrl(state: JSONObject): String? {
        val activeId = space(state).getLong("activeTabId")
        return tabsOf(state).firstOrNull { it.getLong("id") == activeId }?.getString("url")
    }

    private fun favoriteUrls(state: JSONObject): List<String> {
        val favs = state.optJSONArray("favorites") ?: space(state).getJSONArray("favorites")
        return (0 until favs.length()).map { favs.getJSONObject(it).getString("url") }
    }

    private fun archiveUrls(state: JSONObject): List<String> {
        val arch = state.optJSONArray("archive") ?: return emptyList()
        return (0 until arch.length()).map { arch.getJSONObject(it).getString("url") }
    }

    // ---- Launch / sidebar plumbing -----------------------------------------

    private fun resetAndLaunch() {
        // No data clearing here: the CI driver cleared the app's data
        // (pm clear) before this test's instrument run started, so
        // the launch below is a genuine first launch onto the seed.
        val ctx = instrumentation.targetContext
        val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        intent.putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        ctx.startActivity(intent)
        assertTrue(
            "app window did not appear",
            device.wait(Until.hasObject(By.pkg(PKG).depth(0)), 15_000)
        )
        // The seed page's first finish persists the state file; its
        // presence is the "app is really up" signal the tests build on.
        awaitState("seed state written", 30_000) { true }
    }

    private fun onScreen(obj: UiObject2?): Boolean =
        obj != null && obj.visibleBounds.width() > 0 && obj.visibleBounds.height() > 0

    private fun awaitObject(
        desc: String,
        timeoutMs: Long = 15_000,
        finder: () -> UiObject2?
    ): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val obj = finder()
            if (onScreen(obj)) return obj!!
            SystemClock.sleep(250)
        }
        fail("Timed out waiting for UI [$desc]")
        throw AssertionError("unreachable")
    }

    private fun awaitCondition(desc: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (cond()) return
            SystemClock.sleep(250)
        }
        fail("Timed out waiting for condition [$desc]")
    }

    private fun addressField(): UiObject2? =
        device.findObject(By.clazz("android.widget.EditText"))

    private fun openSidebar() {
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe((w * 0.15).toInt(), h / 2, (w * 0.65).toInt(), h / 2, 20)
        awaitSidebarReady()
    }

    private fun awaitSidebarReady() {
        // A generic EditText is also present on live webpages and in system
        // dialogs. Require Arch's actual sidebar marker in the foreground.
        var lastBounds: Pair<Rect, Rect>? = null
        awaitCondition("Arch sidebar and space menu visible and settled") {
            val field = addressField()
            val menu = device.findObject(By.desc("スペースメニュー"))
            if (device.currentPackageName != PKG || !onScreen(field) || !onScreen(menu)) {
                lastBounds = null
                return@awaitCondition false
            }
            val current = field!!.visibleBounds to menu!!.visibleBounds
            val settled = lastBounds == current
            lastBounds = current
            settled
        }
    }

    private fun tabRecycler(): UiObject2 =
        awaitObject("tab list") {
            device.findObject(By.clazz("androidx.recyclerview.widget.RecyclerView"))
        }

    /** Centre of the index-th visible row of the tab list. */
    private fun rowCenter(index: Int): Point {
        val b = tabRecycler().visibleBounds
        return Point(b.centerX(), b.top + ((index + 0.5f) * rowHPx).toInt())
    }

    /** Centre of the stocked (shelf) row, found by its title text. */
    private fun stockRowCenter(): Point {
        val obj = awaitObject("stocked row") {
            device.findObject(By.textContains("tndd/arch"))
        }
        val b = obj.visibleBounds
        return Point(b.centerX(), b.centerY())
    }

    // ---- The hand-injected long-press drag ---------------------------------

    private fun inject(action: Int, x: Float, y: Float, downTime: Long) {
        val ev = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, x, y, 0
        )
        instrumentation.uiAutomation.injectInputEvent(ev, true)
        ev.recycle()
    }

    /**
     * Hold still until the framework long-press arms (its timeout is
     * 400 ms; 900 leaves margin), then travel in small steps, then
     * release — the temporal shape of a real finger's drag.
     */
    private fun longPressDrag(x1: Int, y1: Int, x2: Int, y2: Int) {
        val downTime = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat(), downTime)
        SystemClock.sleep(900)
        val steps = 28
        for (i in 1..steps) {
            inject(
                MotionEvent.ACTION_MOVE,
                x1 + (x2 - x1) * i / steps.toFloat(),
                y1 + (y2 - y1) * i / steps.toFloat(),
                downTime
            )
            SystemClock.sleep(25)
        }
        inject(MotionEvent.ACTION_UP, x2.toFloat(), y2.toFloat(), downTime)
    }

    /**
     * Press and move at once — no hold. This is how the tiles and
     * the shelf rows start their drags since v16: the movement
     * threshold (10dp) is the only gate. The stream still travels
     * in small steps so the handlers see a finger-like path.
     * Callers dragging a shelf row keep the path dominantly
     * vertical: that is the direction those rows read as a pickup,
     * horizontal travel being the swipe-reveal's.
     */
    private fun pressMoveDrag(x1: Int, y1: Int, x2: Int, y2: Int) {
        val downTime = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat(), downTime)
        val steps = 28
        for (i in 1..steps) {
            inject(
                MotionEvent.ACTION_MOVE,
                x1 + (x2 - x1) * i / steps.toFloat(),
                y1 + (y2 - y1) * i / steps.toFloat(),
                downTime
            )
            SystemClock.sleep(20)
        }
        inject(MotionEvent.ACTION_UP, x2.toFloat(), y2.toFloat(), downTime)
    }

    @Test
    fun nestedScroll_waitsForHitTest_evenDuringBounce() {
        val ctx = instrumentation.targetContext
        val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        awaitState("seed state written", 30_000) { true }
        lateinit var view: ArchWebView
        instrumentation.runOnMainSync {
            view = ArchWebView(activity) { false }
            activity.addContentView(view, android.view.ViewGroup.LayoutParams(-1, -1))
            activity.installPageGestures(view)
            view.settings.javaScriptEnabled = true
            view.loadData("""
                <!doctype html><meta name="viewport" content="width=device-width">
                <style>html,body{margin:0;height:100%;overflow:hidden} main{height:100%;overflow:auto}</style>
                <main><div style="height:400vh">Scrollable list</div></main>
            """.trimIndent(), "text/html", "UTF-8")
        }
        val expected = PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_HAS_INNER_RANGE or PageScrollProbe.FLAG_CAN_SCROLL_DOWN
        val loaded = java.util.concurrent.CountDownLatch(1)
        awaitCondition("nested list displayed with stationary root") {
            instrumentation.runOnMainSync {
                if (view.height > 0 && !view.canScrollVertically(1) && !activity.commandBarVisible) {
                    view.evaluateJavascript(PageScrollProbe.buildProbeJs(0.5f, 0.75f)) { raw ->
                        if (raw == expected.toString()) loaded.countDown()
                    }
                }
            }
            loaded.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        instrumentation.runOnMainSync {
            // 同じUI処理内で送信し、高速な端末でもMOVEの前にJSの応答が届かないようにする。
            for (offset in listOf(0f, -20f * density)) {
                view.translationY = offset
                val start = SystemClock.uptimeMillis() - 100
                fun touch(action: Int, elapsed: Long, y: Float) {
                    val event = MotionEvent.obtain(start, start + elapsed, action,
                        view.width / 2f, view.height * y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                }
                touch(MotionEvent.ACTION_DOWN, 0, 0.75f)
                touch(MotionEvent.ACTION_MOVE, 80, 0.5f)
                val intercepted = view.isManualOverscrollActive()
                touch(MotionEvent.ACTION_CANCEL, 100, 0.5f)
                assertFalse("Intercepted before hit test, offset=$offset", intercepted)
            }
        }
    }

    private data class ScrollTrace(var minY: Float = 0f, var maxY: Float = 0f, var active: Boolean = false) {
        val maxAbs get() = maxOf(kotlin.math.abs(minY), kotlin.math.abs(maxY))
    }

    // Scroll fixtures share setup/input/assertions but are separate @Tests.
    // If one document shape fails, CI still proves (or rejects) the others.
    private inner class ScrollFixture {
        val activity: MainActivity
        lateinit var view: ArchWebView
        val expectedNestedMask = PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_HAS_INNER_RANGE or PageScrollProbe.FLAG_CAN_SCROLL_DOWN

        init {
            val ctx = instrumentation.targetContext
            val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
            activity = instrumentation.startActivitySync(intent) as MainActivity
            awaitState("seed state written", 30_000) { true }
            instrumentation.runOnMainSync {
                view = ArchWebView(activity) { false }
                activity.addContentView(view, android.view.ViewGroup.LayoutParams(-1, -1))
                activity.installPageGestures(view)
                view.settings.javaScriptEnabled = true
                view.overScrollMode = android.view.View.OVER_SCROLL_NEVER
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
                view.cancelOverscroll?.invoke()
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
                trace.active = trace.active || view.isManualOverscrollActive()
            }
            fun event(action: Int, y: Float) {
                if (viaWindow) {
                    val touch = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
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
                // Renderer evaluation requests are ordered, so the next MOVE is
                // not protected merely by the probe still being pending.
                js("true")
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
            assertFalse("$name entered manual bounce: $trace", trace.active)
            assertTrue("$name visibly moved the whole WebView: $trace", trace.maxAbs < density)
        }

        fun checkScrollable(name: String, top: String, expectedMask: Int?,
                            viaWindow: Boolean = true, diagnostics: String? = null) {
            val mask = PageScrollProbe.parseMask(js(PageScrollProbe.buildProbeJs(0.5f, 0.8f)))
            var nativeUrl: String? = null
            instrumentation.runOnMainSync { nativeUrl = view.url }
            val diagnostic = "$name native URL=$nativeUrl hit mask=$mask"
            assertEquals("$diagnostic starts unscrolled", 0.0, scrollTop(top), 0.0)
            assertEquals("$diagnostic DOM hit-test", expectedMask, mask)
            val trace = swipe(viaWindow = viaWindow)
            assertScrollIncreased(diagnostic, top, 0.0, diagnostics)
            assertNoVisualBounce(diagnostic, trace)
        }

        fun maxScroll(list: String): Double = scrollTop("$list.scrollHeight - $list.clientHeight")

        fun awaitScrollerIdle(list: String) {
            var last = -1.0
            var stable = 0
            awaitCondition("scroller motion settled") {
                val value = scrollTop("$list.scrollTop")
                stable = if (last >= 0 && kotlin.math.abs(value - last) < 1.0) stable + 1 else 0
                last = value
                stable >= 2
            }
        }

        fun putScrollTop(list: String, position: Double) {
            awaitScrollerIdle(list)
            // A fling may reach an edge after UP. Wait for its spring before repositioning.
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

        /** Old permanent inner suppression fails both positive visual assertions. */
        fun verifyInnerEdges(name: String, list: String) {
            awaitSettled("$name prior movement")
            val max = maxScroll(list)
            assertTrue("$name has genuine scroll range", max > 200)
            // Start this very same drag before the end; only after actually
            // reaching it may the entire WebView move. Reverse before UP.
            putScrollTop(list, max - 50)
            var sawTrueBottom = false
            var reversedInSameTouch = false
            val trace = swipe(0.85f, 0.25f, steps = 28, stepDelayMs = 24L, reverseTo = 0.75f,
                onMove = { y, reversing ->
                    if (!reversing && !sawTrueBottom && y < -density) {
                        val current = scrollTop("$list.scrollTop")
                        assertTrue("$name could not measure inner position at bounce", current >= 0.0)
                        val remaining = maxScroll(list) - current
                        assertTrue("$name bounced before actual bottom: remaining=$remaining", remaining in -1.0..3.0)
                        sawTrueBottom = true
                    }
                    if (reversing && !reversedInSameTouch) {
                        val current = scrollTop("$list.scrollTop")
                        reversedInSameTouch = current >= 0.0 && current < max - 30 && kotlin.math.abs(y) < density
                    }
                })
            assertTrue("$name reached bottom but no visible downward bounce: $trace",
                sawTrueBottom && trace.minY < -4 * density)
            assertTrue("$name reversal must move the native inner list before UP, not only after fling",
                reversedInSameTouch)
            awaitSettled("$name bottom/reversal")

            // A nonzero starting offset proves the actual upper edge is
            // reached within the gesture, not inferred from root scrollY=0.
            putScrollTop(list, 50.0)
            js("window.innerVisualOnlyNonce='no-root-refresh'; true")
            var sawTrueTop = false
            val upper = swipe(0.25f, 0.75f, onMove = { y, _ ->
                if (!sawTrueTop && y > density) {
                    val current = scrollTop("$list.scrollTop")
                    assertTrue("$name bounced before actual top: scrollTop=$current", current in 0.0..3.0)
                    sawTrueTop = true
                }
            })
            assertTrue("$name genuine inner top must visibly bounce: $upper",
                sawTrueTop && upper.maxY > 4 * density)
            assertTrue("$name still at actual top", scrollTop("$list.scrollTop") in 0.0..3.0)
            awaitSettled("$name inner top")
            assertEquals("Inner top is not a root page refresh", "\"no-root-refresh\"", js("window.innerVisualOnlyNonce"))
        }

        fun awaitSettled(name: String) {
            awaitCondition("$name spring settled") {
                var settled = false
                instrumentation.runOnMainSync {
                    settled = !view.isManualOverscrollActive() && kotlin.math.abs(view.translationY) < 1f
                }
                settled
            }
        }
    }

    @Test
    fun nestedRealEdges_visiblyBounceAfterScrollProgress() {
        // This oracle is intentionally independent of PageGesture modes or
        // probe mask details. The old permanent inner suppression must fail
        // on the visible displacement, not on a new implementation API.
        val f = ScrollFixture()
        f.load("nested-red-green", """<main class="list" id="list"><div style="height:400vh">Rows</div></main>""")
        val list = "document.getElementById('list')"
        val top = "$list.scrollTop"
        val max = f.scrollTop("$list.scrollHeight - $list.clientHeight")
        assertTrue("Fixture has real vertical scroll range", max > 200.0)

        data class EdgeTrace(val minY: Float, val maxY: Float, val scrollAtRelease: Double)
        fun drag(from: Float, to: Float): EdgeTrace {
            val location = IntArray(2)
            var width = 0
            var height = 0
            instrumentation.runOnMainSync {
                f.view.getLocationOnScreen(location)
                width = f.view.width
                height = f.view.height
            }
            val downTime = SystemClock.uptimeMillis()
            var minY = 0f
            var maxY = 0f
            fun event(action: Int, fraction: Float) {
                val touch = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                    location[0] + width / 2f, location[1] + height * fraction, 0)
                touch.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue("real window input accepted", instrumentation.uiAutomation.injectInputEvent(touch, true))
                } finally {
                    touch.recycle()
                }
                if (action == MotionEvent.ACTION_MOVE) instrumentation.runOnMainSync {
                    minY = minOf(minY, f.view.translationY)
                    maxY = maxOf(maxY, f.view.translationY)
                }
            }
            event(MotionEvent.ACTION_DOWN, from)
            var atRelease = -1.0
            try {
                f.js("true")
                for (i in 1..30) {
                    event(MotionEvent.ACTION_MOVE, from + (to - from) * i / 30f)
                    SystemClock.sleep(24)
                }
                atRelease = f.scrollTop(top)
            } finally {
                event(MotionEvent.ACTION_UP, to)
            }
            return EdgeTrace(minY, maxY, atRelease)
        }

        fun preposition(position: Double) {
            var previous = -1.0
            var stable = 0
            awaitCondition("previous scroll settled before preposition") {
                val current = f.scrollTop(top)
                stable = if (previous >= 0 && kotlin.math.abs(previous - current) < 1.0) stable + 1 else 0
                previous = current
                stable >= 2
            }
            f.js("$top=$position; true")
            awaitCondition("real inner scrollTop prepositioned") { kotlin.math.abs(f.scrollTop(top) - position) < 3.0 }
            f.awaitVisualState()
        }

        val middle = drag(0.8f, 0.45f)
        assertTrue("Real inner content progressed in the middle: $middle", middle.scrollAtRelease > 30.0)
        assertTrue("The middle of a scroll must not shift the WebView: $middle",
            maxOf(kotlin.math.abs(middle.minY), kotlin.math.abs(middle.maxY)) < density)
        f.awaitSettled("middle scroll")

        preposition(max - 50.0)
        val bottom = drag(0.85f, 0.25f)
        assertTrue("Same continuous drag actually reached the inner bottom: $bottom / $max",
            max - bottom.scrollAtRelease < 3.0)
        assertTrue("True inner bottom must visibly move the WebView upwards: $bottom",
            bottom.minY < -4f * density)
        f.awaitSettled("true inner bottom")

        preposition(0.0)
        val upper = drag(0.25f, 0.75f)
        assertTrue("Actual inner top reached: $upper", upper.scrollAtRelease < 3.0)
        assertTrue("True inner top must visibly move the WebView downwards: $upper",
            upper.maxY > 4f * density)
        f.awaitSettled("true inner top")
    }

    @Test
    fun nestedScroll_fullSwipesPreserveWebViewTouch() {
        val f = ScrollFixture()
        f.load("nested", """<main class="list" id="list"><div style="height:400vh">Rows</div></main>""")
        val top = "document.getElementById('list').scrollTop"
        f.checkScrollable("nested", top, f.expectedNestedMask)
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
        f.checkScrollable("shadow", "$shadowList.scrollTop", f.expectedNestedMask)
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
        f.checkScrollable(name, "$list.scrollTop", f.expectedNestedMask or PageScrollProbe.FLAG_NONROOT_CONTEXT, viaWindow = true, diagnostics = diagnostics)
        if (archEnabled) f.verifyInnerEdges(name, list)
    }

    @Test
    fun opaqueFrameScroll_usesOnlyObservedNativeEdgeEvidence() {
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
        f.checkScrollable("opaque frame", top, null)
        f.awaitSettled("opaque middle")

        f.js("document.getElementById('frame').contentWindow.postMessage('bottom','*'); true")
        awaitCondition("opaque child confirmed real bottom") {
            val actual = f.scrollTop(top)
            val max = f.scrollTop("window.frameState.max")
            actual >= 0.0 && max > 200 && max - actual < 3.0
        }
        f.awaitVisualState()
        val residuals = java.util.concurrent.atomic.AtomicInteger()
        instrumentation.runOnMainSync {
            f.view.cancelOverscroll?.invoke()
            val installed = f.view.onResidualOverscroll
            f.view.onResidualOverscroll = { delta ->
                if (delta > 0) residuals.incrementAndGet()
                installed?.invoke(delta)
            }
        }
        val trace = f.swipe(0.85f, 0.25f, steps = 28, stepDelayMs = 24L)
        var minY = trace.minY
        val deadline = SystemClock.uptimeMillis() + 550L
        while (SystemClock.uptimeMillis() < deadline && minY >= -4 * density) {
            instrumentation.runOnMainSync { minY = minOf(minY, f.view.translationY) }
            SystemClock.sleep(16)
        }
        if (residuals.get() > 0) {
            assertTrue("Observed native residual at opaque real edge must visibly bounce: $trace / $minY", minY < -4 * density)
            instrumentation.sendStatus(100, android.os.Bundle().apply {
                putString("stream", "Opaque frame: native residual observed, visible bounce proved")
            })
        } else {
            // No native residual and no DOM access means the browser has not
            // exposed the edge. Do not invent evidence or steal a gesture.
            f.assertNoVisualBounce("opaque edge without native residual", trace)
            assertTrue("No guessed residual animation", minY > -density)
            instrumentation.sendStatus(100, android.os.Bundle().apply {
                putString("stream", "Opaque frame: no native residual exposed; true-edge bounce not proven")
            })
        }
        f.awaitSettled("opaque frame")
    }

    @Test
    fun growingNestedScroll_preservesGestureAfterLayoutChanges() {
        val f = ScrollFixture()
        f.load("growing", """<main class="list" id="list"><div id="rows" style="height:100%">Rows</div></main>""")
        val top = "document.getElementById('list').scrollTop"
        val emptyListMask = PageScrollProbe.parseMask(f.js(PageScrollProbe.buildProbeJs(0.5f, 0.8f)))
        f.assertNoVisualBounce("Growing list on stale DOWN state", f.swipe {
            assertEquals("true", f.js("document.getElementById('rows').style.height='400vh'; " +
                "document.getElementById('list').scrollHeight > document.getElementById('list').clientHeight"))
        })
        assertEquals(PageScrollProbe.FLAG_HAS_INNER_SCROLLER, emptyListMask)
        // Some WebViews latch the original owner for the first touch; the new
        // scroll range must progress on the next full swipe at the latest.
        val before = f.scrollTop(top)
        f.assertNoVisualBounce("Expanded list", f.swipe())
        f.assertScrollIncreased("expanded list", top, before)

        // Content can also grow while a genuine edge bounce is already visible.
        val list = "document.getElementById('list')"
        val oldEnd = f.maxScroll(list)
        f.putScrollTop(list, oldEnd)
        var grewDuringBounce = false
        var resumedBeforeUp = false
        val edge = f.swipe(0.85f, 0.15f, steps = 32, stepDelayMs = 24L, onMove = { y, _ ->
            if (y < -4 * density && !grewDuringBounce) {
                assertEquals("true", f.js("document.getElementById('rows').style.height='800vh'; " +
                    "$list.scrollHeight > $oldEnd + $list.clientHeight"))
                grewDuringBounce = true
            } else if (grewDuringBounce && kotlin.math.abs(y) < density && f.scrollTop(top) > oldEnd + 30.0) {
                resumedBeforeUp = true
            }
        })
        assertTrue("A genuine edge was reached before growth: $edge", grewDuringBounce && edge.minY < -4 * density)
        assertTrue("Growth resumed actual scroll and removed visual displacement before UP", resumedBeforeUp)
        awaitCondition("growth released the bounce and continued native scrolling") {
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
        assertEquals("Initially empty potential inner, but root has room",
            PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_CAN_SCROLL_DOWN,
            PageScrollProbe.parseMask(f.js(PageScrollProbe.buildProbeJs(0.5f, 0.2f))))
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
        assertEquals(f.expectedNestedMask or PageScrollProbe.FLAG_NONROOT_CONTEXT, PageScrollProbe.parseMask(f.js(PageScrollProbe.buildProbeJs(0.5f, 0.8f))))
        f.assertNoVisualBounce("script-owned scroll before edge", f.swipe())
        f.assertScrollIncreased("scripted scroll through a misleading edge",
            "document.getElementById('list').scrollTop", 0.0, "window.endCount", minDelta = 100.0)
        awaitCondition("scripted list received touchend") { f.js("window.endCount") == "1" }
        val list = "document.getElementById('list')"
        f.putScrollTop(list, f.maxScroll(list))
        val edge = f.swipe()
        val detail = f.js("[list.scrollTop,list.scrollHeight,list.clientHeight,endCount,cancelCount]")
        assertTrue("script-owned real bottom must visibly bounce: $edge DOM=$detail",
            edge.minY < -4 * density)
        awaitCondition("script-owned edge receives touchend") { f.js("window.endCount") == "2" }
        assertEquals("Visual edges never cancel scripted touch", "0", f.js("window.cancelCount"))
        f.awaitSettled("script-owned bottom")
    }

    @Test
    fun rootScroll_preservesTruePullAndBounce() {
        val f = ScrollFixture()
        f.load("root", """<style>html,body{height:auto;overflow:visible}</style><div style="height:400vh">Rows</div>""",
            rootStationary = false)
        var shortPullFraction = 0f
        instrumentation.runOnMainSync {
            shortPullFraction = (60f * density / f.view.height).coerceAtMost(0.2f)
        }
        val pull = f.swipe(0.4f, 0.4f + shortPullFraction)
        assertTrue("Real document top should still visibly pull: $pull", pull.maxY > 4 * density)
        f.awaitSettled("top")
        assertEquals("true", f.js("document.body.dataset.fixture === 'root'"))
        f.checkScrollable("root", "document.scrollingElement.scrollTop", PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        f.js("window.scrollTo(0, document.scrollingElement.scrollHeight); true")
        awaitCondition("real document bottom reached") {
            !f.nativeCanScrollDown() && f.js("document.scrollingElement.scrollTop > 0") == "true"
        }
        val bottom = f.swipe()
        assertTrue("Real document bottom should still visibly bounce: $bottom", bottom.minY < -4 * density)
        f.awaitSettled("bottom")
    }

    @Test
    fun emptyOverflowWrapperAndCustomAncestor_preserveRootScrollAndTrueEdges() {
        val f = ScrollFixture()
        f.load("wrapped-root", """
            <style>html,body{height:auto;overflow:visible}</style>
            <arch-shell style="display:block"><div id="wrapper" style="overflow-x:auto">
                <div style="height:400vh">Root document rows</div>
            </div></arch-shell>
        """.trimIndent(), rootStationary = false)
        assertEquals("Overflow wrapper has no vertical scroll range", 0.0,
            f.scrollTop("document.getElementById('wrapper').scrollHeight - document.getElementById('wrapper').clientHeight"), 0.0)
        f.checkScrollable("wrapped root", "document.scrollingElement.scrollTop",
            PageScrollProbe.FLAG_HAS_INNER_SCROLLER or PageScrollProbe.FLAG_CAN_SCROLL_DOWN)
        f.putScrollTop("document.scrollingElement", f.maxScroll("document.scrollingElement"))
        val bottom = f.swipe(0.85f, 0.25f, steps = 28, stepDelayMs = 24L)
        assertTrue("Wrapped real document bottom must visibly bounce: $bottom", bottom.minY < -4 * density)
        f.awaitSettled("wrapped root bottom")
        f.putScrollTop("document.scrollingElement", 0.0)
        var pullFraction = 0f
        instrumentation.runOnMainSync { pullFraction = (60f * density / f.view.height).coerceAtMost(0.2f) }
        val top = f.swipe(0.4f, 0.4f + pullFraction)
        assertTrue("Wrapped real document top must visibly pull: $top", top.maxY > 4 * density)
        f.awaitSettled("wrapped root top")
    }

    @Test
    fun scrollProbeQueries_coalesceDuringMiddleSwipeAndStopWhenIdle() {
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
        // Allow the two quiescent momentum samples and its final cleanup.
        SystemClock.sleep(300)
        val innerCalls = calls.get()
        assertTrue("Thirty MOVEs must not cause thirty bridge queries: $innerCalls", innerCalls in 2..15)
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
        assertTrue("Root middle should need only capture and cleanup: $rootCalls", rootCalls in 2..4)
        val atIdle = calls.get()
        SystemClock.sleep(400)
        assertEquals("No additional probe while idle after root gesture", atIdle, calls.get())
        instrumentation.sendStatus(100, android.os.Bundle().apply {
            putString("stream", "Probe bridge calls for 30 MOVEs: inner=$innerCalls root=$rootCalls; idle=0")
        })
    }

    @Test
    fun innerFling_visiblyBouncesOnlyOnArrivalAtTrueEdge() {
        val f = ScrollFixture()
        val list = "document.getElementById('list')"
        f.load("inner-fling", """
            <main class="list" id="list" style="overscroll-behavior-y:contain">
                <div style="height:1200vh">Rows</div>
            </main>
        """.trimIndent())
        val max = f.maxScroll(list)
        val height = f.scrollTop("$list.clientHeight")
        val diagnostics = java.util.Collections.synchronizedList(mutableListOf<String>())
        instrumentation.runOnMainSync {
            f.view.onScrollEdgeDiagnostic = { diagnostics.add(it) }
        }
        // The same real window input is used away from the edge and near it.
        // Measure normal drag travel and post-UP inertia rather than guessing
        // a velocity or how far this WebView/emulator will fling.
        var middleMove = 0
        var middleReleaseTop = -1.0
        val middle = f.swipe(0.80f, 0.35f, steps = 6, stepDelayMs = 5L, onMove = { _, _ ->
            if (++middleMove == 6) middleReleaseTop = f.scrollTop("$list.scrollTop")
        })
        f.assertNoVisualBounce("inner fling in middle during touch", middle)
        var middleDisplacement = 0f
        val middleDeadline = SystemClock.uptimeMillis() + 2_000L
        while (SystemClock.uptimeMillis() < middleDeadline) {
            instrumentation.runOnMainSync { middleDisplacement = maxOf(middleDisplacement, kotlin.math.abs(f.view.translationY)) }
            SystemClock.sleep(16)
        }
        val middleTop = f.scrollTop("$list.scrollTop")
        assertTrue("Middle fling really scrolled and did not reach either edge: $middleTop / $max",
            middleTop > 30.0 && middleTop < max - 30.0)
        assertTrue("No delayed middle fling bounce: $middleDisplacement", middleDisplacement < density)
        assertTrue("Control gesture must show actual native post-UP inertia: before=$middleReleaseTop after=$middleTop ($diagnostics)",
            middleReleaseTop > 30.0 && middleTop > middleReleaseTop + 15.0)
        // Choose a distance strictly between measured drag and final coast:
        // the second physical swipe should stop before the true edge during
        // touch but reach it after UP. No JS scroll writes during the fling.
        val remaining = middleReleaseTop + (middleTop - middleReleaseTop) * 0.45
        assertTrue("Adequate calibrated scroll distance: $remaining", remaining < max - height)
        f.putScrollTop(list, max - remaining)
        diagnostics.clear()
        // CSS containment exercises the DOM fallback instead of root range.
        var lastMove = 0
        var preReleaseTop = -1.0
        val drag = f.swipe(0.80f, 0.35f, steps = 6, stepDelayMs = 5L, onMove = { _, _ ->
            if (++lastMove == 6) preReleaseTop = f.scrollTop("$list.scrollTop")
        })
        f.assertNoVisualBounce("inner fling before release", drag)
        assertTrue("Still short of the actual edge on last MOVE: $preReleaseTop / $max",
            preReleaseTop > max - remaining + 30.0 && preReleaseTop < max - 3.0)
        var minY = 0f
        val deadline = SystemClock.uptimeMillis() + 2_100L
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync { minY = minOf(minY, f.view.translationY) }
            if (minY < -density) {
                val position = f.scrollTop("$list.scrollTop")
                assertTrue("Momentum bounce began before actual edge: $position / $max",
                    position >= 0.0 && max - position in -1.0..3.0)
                if (minY < -4 * density) break
            }
            SystemClock.sleep(16)
        }
        val finalTop = f.scrollTop("$list.scrollTop")
        val detail = "drag release=$preReleaseTop, final=$finalTop, max=$max, translation=$minY, probe=$diagnostics"
        assertTrue("Actual native fling must reach the real inner bottom: $detail", finalTop >= 0.0 && max - finalTop in -1.0..3.0)
        assertTrue("True inner fling edge must visibly bounce: $detail", minY < -4 * density)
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

    private fun verifyRootRefresh(wrapped: Boolean) {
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
                    if (request.url.host == "root-refresh-fixture.invalid") return android.webkit.WebResourceResponse(
                        "text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
                    return null
                }
                override fun onPageStarted(view: android.webkit.WebView, loadedUrl: String, icon: android.graphics.Bitmap?) {
                    if (loadedUrl == url) starts.incrementAndGet()
                }
            }
            f.view.loadUrl(url)
        }
        awaitCondition("offline root refresh fixture loaded") {
            starts.get() > 0 && requests.get() > 0 && f.nativeCanScrollDown() &&
                f.js("!!document.getElementById('root-fixture')") == "true"
        }
        f.awaitVisualState()
        val before = starts.get()
        val pull = f.swipe(0.15f, 0.85f, steps = 30, stepDelayMs = 24L)
        assertTrue("Root refresh must visibly pull: $pull", pull.maxY > 4 * density)
        awaitCondition("armed root refresh triggered a reload") {
            starts.get() == before + 1 && requests.get() > 1
        }
        f.awaitSettled("root refresh")
        assertEquals("armed pull reloads exactly once", before + 1, starts.get())
    }

    @Test
    fun settingsShowsInstalledBuildIdentity() {
        val ctx = instrumentation.targetContext
        resetAndLaunch()
        openSidebar()
        awaitObject("site controls") { device.findObject(By.desc("サイト設定")) }.click()
        awaitObject("detailed settings") { device.findObject(By.desc("すべての設定")) }.click()
        awaitObject("settings header") { device.findObject(By.text("設定")) }
        val installedPackage = ctx.packageManager.getPackageInfo(PKG, 0)
        val updatedAt = java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT
        ).format(java.util.Date(installedPackage.lastUpdateTime))
        val expected = "arch ${installedPackage.versionName}\n端末での更新: $updatedAt"
        val scroll = awaitObject("settings list") {
            device.findObject(By.clazz(android.widget.ScrollView::class.java).hasDescendant(By.text("表示")))
        }
        scroll.scrollUntil(androidx.test.uiautomator.Direction.DOWN, Until.hasObject(By.text(expected)))
        val footer = awaitObject("installed build footer") { device.findObject(By.text(expected)) }
        assertEquals(expected, footer.text)
    }

    // ---- 1. Page swipes: sidebar summon + new tab with its guard -----------

    @Test
    fun pageSwipes_summonSidebar_and_newTabOnce() {
        resetAndLaunch()

        // The sidebar starts off-screen: its address field has no
        // visible bounds.
        assertFalse("sidebar should start closed", onScreen(addressField()))

        // Rightward swipe on the page summons it.
        openSidebar()

        // A tap on the scrim (the strip right of the sidebar) closes it.
        device.click((device.displayWidth * 0.93).toInt(), device.displayHeight / 2)
        awaitCondition("sidebar closed") { !onScreen(addressField()) }

        // Leftward swipe: the new page is dragged in and commits past
        // the threshold — a new arch://newtab command bar tab appears and activates.
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe((w * 0.85).toInt(), h / 2, (w * 0.15).toInt(), h / 2, 25)
        val afterFirst = awaitState("swipe-created tab") { s ->
            tabUrls(s).size == 6 && activeTabUrl(s) == "arch://newtab"
        }
        assertEquals(6, tabUrls(afterFirst).size)

        // The guard: the swipe-created tab refuses to spawn another
        // until it has been navigated somewhere. A second left swipe
        // must leave the tab count exactly where it was.
        SystemClock.sleep(1_000)
        device.swipe((w * 0.85).toInt(), h / 2, (w * 0.15).toInt(), h / 2, 25)
        SystemClock.sleep(1_500)
        val afterSecond = readState()
        assertTrue("state readable after second swipe", afterSecond != null)
        assertEquals(
            "repeated left swipe must not pile up tabs",
            6, tabUrls(afterSecond!!).size
        )
    }

    // ---- 2. Long-press drag reorders the tab list ---------------------------

    @Test
    fun tabDrag_reordersList() {
        resetAndLaunch()
        openSidebar()

        val before = awaitState("seed order") { true }
        assertEquals(
            listOf(URL_ORION, URL_MOON, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(before)
        )

        // Drag the first row down onto the third row. The drop point
        // sits BELOW the third row's centre on purpose: ItemTouchHelper
        // swaps when the dragged row's centre PASSES the target's
        // centre, and the first CI run landed exactly on the centre —
        // only the first swap fired and the row moved a single place.
        val src = rowCenter(0)
        val dst = rowCenter(2)
        longPressDrag(src.x, src.y, dst.x, dst.y + (rowHPx * 0.3f).toInt())

        val after = awaitState("reordered list") { s ->
            unpinnedUrls(s) == listOf(URL_MOON, URL_GOOGLE, URL_ORION, URL_ZIGZAG)
        }
        assertEquals(
            listOf(URL_MOON, URL_GOOGLE, URL_ORION, URL_ZIGZAG),
            unpinnedUrls(after)
        )
    }

    // ---- 3. Tab dragged onto the favorites grid registers (copy) ------------

    @Test
    fun tabDrag_ontoFavoritesGrid_registersFavorite_tabStays() {
        resetAndLaunch()
        openSidebar()

        // The Gmail tile's label sits inside the favorites grid; the
        // dragged row's centre landing there is the drop.
        val gmail = awaitObject("Gmail tile") { device.findObject(By.desc("Gmail")) }
        val target = Point(gmail.visibleBounds.centerX(), gmail.visibleBounds.centerY())

        // Drag the Moon row (list index 1) up onto the grid.
        val src = rowCenter(1)
        longPressDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("favorite registered") { s ->
            URL_MOON in favoriteUrls(s)
        }
        assertEquals(5, favoriteUrls(after).size)
        assertTrue("the tab itself stays (a copy)", URL_MOON in tabUrls(after))
    }

    // ---- 4. Favorite tile dragged onto the list moves (not a copy) ----------
    // The tile's drag starts on movement alone since v16 (no
    // long-press gate), so this uses the press-and-move stream.

    @Test
    fun favoriteDrag_ontoList_movesToTab() {
        val activity = launchOfflineSidebarFixture()
        val before = awaitState("seed favorite") { URL_CLAUDE in favoriteUrls(it) }
        val beforeIds = tabsOf(before).map { it.getLong("id") }.toSet()
        val requests = servePage(activity, before.getLong("idSeq"), URL_CLAUDE, "Offline Muse")
        val claude = awaitObject("Muse tile") { device.findObject(By.desc("Muse")) }
        val src = Point(claude.visibleBounds.centerX(), claude.visibleBounds.centerY())
        val rv = tabRecycler().visibleBounds
        pressMoveDrag(src.x, src.y, rv.centerX(), rv.centerY())

        val after = awaitState("favorite moved to a tab") { s ->
            val newTab = tabsOf(s).singleOrNull { it.getLong("id") !in beforeIds }
            URL_CLAUDE !in favoriteUrls(s) && newTab != null &&
                newTab.getLong("id") == space(s).getLong("activeTabId") &&
                newTab.getString("url") == URL_CLAUDE && newTab.getString("title") == "Offline Muse"
        }
        assertTrue("Exact favorite URL requested", requests.get() > 0)
        assertEquals(beforeIds, tabsOf(after).dropLast(1).map { it.getLong("id") }.toSet())
        assertEquals(3, favoriteUrls(after).size)
        assertEquals(6, tabUrls(after).size)
        // Opening the favorite as a tab closes the sidebar behind it.
        awaitCondition("sidebar closed after the move") { !onScreen(addressField()) }
    }

    // ---- 5. Row swipes reveal the buttons; archive lands in history ---------

    @Test
    fun rowSwipes_revealButtons_pinAndArchive() {
        resetAndLaunch()
        openSidebar()

        // -- Right swipe reveals pin / favorite; tapping pin pins. --
        val seed = awaitState("seed") { true }
        val zigzagIndex = unpinnedUrls(seed).indexOf(URL_ZIGZAG)
        assertTrue("zigzag row present", zigzagIndex >= 0)
        revealAndTap(zigzagIndex, rightward = true) // pin button
        awaitState("zigzag pinned") { s ->
            tabsOf(s).first { it.getString("url") == URL_ZIGZAG }
                .optBoolean("pinned", false)
        }

        // -- Left swipe reveals archive; tapping it archives. --
        // Keep the middle-row regression alongside the last-row journey below.
        assertTrue("sidebar still open after pinning", onScreen(addressField()))
        val now = awaitState("post-pin state") { true }
        val moonIndex = unpinnedUrls(now).indexOf(URL_MOON)
        assertTrue("moon row present", moonIndex >= 0)
        revealAndTap(moonIndex, rightward = false) // archive button
        val after = awaitState("moon archived") { s ->
            URL_MOON in archiveUrls(s) && URL_MOON !in tabUrls(s)
        }
        assertEquals(listOf(URL_MOON), archiveUrls(after))
    }

    @Test
    fun lastFlowRow_pinThenArchiveNewLastRow() {
        launchOfflineSidebarFixture()
        val before = awaitState("four flow rows") { unpinnedUrls(it).size == 4 }
        assertEquals(listOf(URL_ORION, URL_MOON, URL_GOOGLE, URL_ZIGZAG), unpinnedUrls(before))
        val last = tabsOf(before).single { it.getString("url") == URL_ZIGZAG }.getLong("id")
        val previous = tabsOf(before).single { it.getString("url") == URL_GOOGLE }.getLong("id")
        revealAndTap(unpinnedUrls(before).lastIndex, rightward = true)
        val pinned = awaitState("last row stocked") { s ->
            tabsOf(s).any { it.getLong("id") == last && it.getBoolean("pinned") &&
                it.getString("pinnedUrl") == URL_ZIGZAG }
        }
        assertEquals(listOf(URL_ORION, URL_MOON, URL_GOOGLE), unpinnedUrls(pinned))
        assertEquals(tabsOf(before).map { it.getLong("id") }.sorted(), tabsOf(pinned).map { it.getLong("id") }.sorted())
        awaitSidebarReady()
        revealAndTap(unpinnedUrls(pinned).lastIndex, rightward = false)
        val after = awaitState("new last row archived") { s ->
            tabsOf(s).none { it.getLong("id") == previous } && archiveUrls(s) == listOf(URL_GOOGLE)
        }
        assertEquals(listOf(URL_ORION, URL_MOON), unpinnedUrls(after))
        assertEquals(tabsOf(pinned).filterNot { it.getLong("id") == previous }.map { it.getLong("id") },
            tabsOf(after).map { it.getLong("id") })
        assertTrue(tabsOf(after).single { it.getLong("id") == last }.getBoolean("pinned"))
    }

    /**
     * Swipe a row open and tap the revealed action button.
     *
     * Because closed rows keep their action layers INVISIBLE (see
     * MainActivity.setRowSwipeLayersVisible), only the currently
     * swiped row's action buttons appear in the accessibility tree.
     * Finding the button by its contentDescription avoids coupling
     * the test to hardcoded pixel offsets when button widths or
     * counts change; if the face were still covering it, the tap
     * would land on the face instead and the caller's state wait
     * would time out.
     */
    private fun revealAndTap(rowIndex: Int, rightward: Boolean) {
        val b = tabRecycler().visibleBounds
        val center = rowCenter(rowIndex)
        // The travel is clamped INSIDE the row's bounds. On the CI
        // emulator's small 320px-wide screen, the unclamped start of
        // the leftward swipe landed past the row's right edge, on the
        // scrim — and the page underneath read the whole motion as
        // its own left-swipe new-tab gesture and created a tab.
        // The leftward swipe also starts clear of the row's right
        // end: the row's ✕ (close) button sits there, and a stream
        // that starts on the ✕ is consumed by the button — the face
        // never sees it and no reveal happens.
        if (rightward) {
            device.swipe(
                maxOf(center.x - 100, b.left + 8), center.y,
                minOf(center.x + 200, b.right - 8), center.y, 18
            )
        } else {
            device.swipe(
                center.x + 40, center.y,
                maxOf(center.x - 200, b.left + 8), center.y, 18
            )
        }
        val desc = if (rightward) MainActivity.SWIPE_DESC_STOCK else MainActivity.SWIPE_DESC_ARCHIVE
        val actionBtn = awaitObject("revealed [$desc] action") {
            device.findObjects(By.desc(desc)).firstOrNull { obj ->
                val bounds = obj.visibleBounds
                bounds.width() > 0 && bounds.height() > 0 &&
                    center.y in bounds.top..bounds.bottom
            }
        }
        // Let the 160 ms settle animation finish so the face clears
        // the revealed button before tapping its center.
        SystemClock.sleep(300)
        actionBtn.click()
    }

    // ---- 6. Address-pill swipe opens the history page ------------------------

    // Only replace the HTTP response. Keep the app's navigation and history callbacks.
    private fun servePage(activity: MainActivity, tabId: Long, fixtureUrl: String, fixtureTitle: String):
        java.util.concurrent.atomic.AtomicInteger {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        instrumentation.runOnMainSync {
            val view = activity.acquireWebViewForTab(tabId)
            val delegate = view.webViewClient
            view.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(
                    view: android.webkit.WebView, request: android.webkit.WebResourceRequest
                ): android.webkit.WebResourceResponse? {
                    if (request.url.toString() == fixtureUrl && request.isForMainFrame) {
                        requests.incrementAndGet()
                        val html = "<!doctype html><title>$fixtureTitle</title><body>Local visit</body>"
                        return android.webkit.WebResourceResponse("text/html", "UTF-8",
                            java.io.ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                    }
                    return android.webkit.WebResourceResponse("text/plain", "UTF-8",
                        java.io.ByteArrayInputStream(ByteArray(0)))
                }

                override fun shouldOverrideUrlLoading(view: android.webkit.WebView,
                                                       request: android.webkit.WebResourceRequest): Boolean =
                    delegate.shouldOverrideUrlLoading(view, request)

                override fun onPageStarted(view: android.webkit.WebView, url: String, favicon: android.graphics.Bitmap?) {
                    delegate.onPageStarted(view, url, favicon)
                }

                override fun doUpdateVisitedHistory(view: android.webkit.WebView, url: String, isReload: Boolean) {
                    delegate.doUpdateVisitedHistory(view, url, isReload)
                }

                override fun onPageFinished(view: android.webkit.WebView, url: String) {
                    delegate.onPageFinished(view, url)
                }
            }
        }
        return requests
    }

    @Test
    fun pillSwipe_opensHistoryPage() = verifyHistory(fromFavorite = false)

    @Test
    fun favoriteVisit_pillSwipeShowsExactRecord() = verifyHistory(fromFavorite = true)

    private fun verifyHistory(fromFavorite: Boolean) {
        val activity = launchOfflineSidebarFixture()
        val fixtureHost = "history-fixture.invalid"
        val fixtureUrl = "https://$fixtureHost/visit"
        val fixtureTitle = "Offline history visit fixture"
        val before = awaitState("offline seed") { true }
        val tabId = if (fromFavorite) before.getJSONArray("favorites").getJSONObject(0).getLong("tabId")
            else space(before).getLong("activeTabId")
        val requests = servePage(activity, tabId, fixtureUrl, fixtureTitle)
        if (fromFavorite) {
            awaitObject("YouTube favorite") { device.findObject(By.desc("YouTube")) }.click()
        } else instrumentation.runOnMainSync {
            activity.addressEdit.setText(fixtureUrl)
            activity.navigateFromAddress()
        }

        val visited = awaitState("specific offline visit recorded in history", 30_000) { s ->
            val history = s.getJSONArray("history")
            val mostRecent = history.optJSONObject(0)
            val active = if (fromFavorite) s.optLong("activeFavoriteTabId") == tabId &&
                s.getJSONArray("favorites").getJSONObject(0).getString("url") == fixtureUrl
                else activeTabUrl(s) == fixtureUrl
            active && mostRecent != null &&
                mostRecent.optString("url") == fixtureUrl && mostRecent.optString("title") == fixtureTitle
        }
        assertTrue("fixture document was actually requested", requests.get() > 0)
        assertEquals(fixtureUrl, visited.getJSONArray("history").getJSONObject(0).getString("url"))

        if (fromFavorite) {
            awaitCondition("favorite visit closed sidebar") { !onScreen(addressField()) }
            openSidebar()
        } else {
            instrumentation.runOnMainSync { activity.openSidebar() }
            awaitSidebarReady()
        }
        val pill = awaitObject("address pill") { addressField() }
        val pb = pill.visibleBounds
        device.swipe(
            pb.left + (pb.width() * 0.15).toInt(), pb.centerY(),
            pb.right - 4, pb.centerY(), 25
        )

        awaitObject("history page open") { device.findObject(By.text("アーカイブ")) }
        awaitObject("history row for exact visited title") { device.findObject(By.text(fixtureTitle)) }
        awaitObject("history row for exact visited host") { device.findObject(By.text(fixtureHost)) }
    }

    // ---- 7. Tab dragged onto the shelf stocks it (v16) ----------------------
    // The shelf became a drop target in v16: a list drag released
    // over it stocks the tab (the drag's reordering is discarded),
    // judged by the finger's position latched at release, like the
    // grid drop in test 3.

    @Test
    fun tabDrag_ontoShelf_stocksTab() {
        resetAndLaunch()
        openSidebar()

        val target = stockRowCenter()
        // Drag the Moon row (list index 1) up onto the shelf.
        val src = rowCenter(1)
        longPressDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("moon stocked") { s ->
            tabsOf(s).first { it.getString("url") == URL_MOON }
                .optBoolean("pinned", false)
        }
        assertEquals(
            listOf(URL_ORION, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(after)
        )
        assertEquals("the tab stays, on the shelf", 5, tabUrls(after).size)
    }

    // ---- 8. Tile dragged onto the shelf stocks it; the tile is consumed -----
    // Tile → shelf is a MOVE (v16), the same semantics as tile →
    // list: the tile leaves the grid and lives on as a stocked tab.
    // The drag starts on movement alone, so press-and-move.

    @Test
    fun tileDrag_ontoShelf_stocksTile_tileConsumed() {
        resetAndLaunch()
        openSidebar()

        val gemini = awaitObject("Gemini tile") { device.findObject(By.desc("Gemini")) }
        val src = Point(gemini.visibleBounds.centerX(), gemini.visibleBounds.centerY())
        val target = stockRowCenter()
        pressMoveDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("gemini stocked, tile consumed") { s ->
            URL_GEMINI !in favoriteUrls(s) &&
                tabsOf(s).any {
                    it.getString("url") == URL_GEMINI && it.optBoolean("pinned", false)
                }
        }
        assertEquals(3, favoriteUrls(after).size)
        assertEquals(6, tabUrls(after).size)
    }

    // ---- 9. Stocked row dragged onto the grid registers a tile (copy) -------
    // The reverse trip: shelf → grid is a registration, so the
    // stocked tab stays where it is and a tile appears. The shelf
    // row starts its drag on vertical travel alone (horizontal is
    // the swipe-reveal's), so the finger travels straight up the
    // row's own x and releases over the grid.

    @Test
    fun stockDrag_ontoGrid_registersTile_stockStays() {
        resetAndLaunch()
        openSidebar()

        val src = stockRowCenter()
        val gmail = awaitObject("Gmail tile") { device.findObject(By.desc("Gmail")) }
        val target = Point(src.x, gmail.visibleBounds.centerY())
        pressMoveDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("stock registered as a tile, tab stays stocked") { s ->
            URL_ARCH in favoriteUrls(s) &&
                tabsOf(s).first { it.getString("url") == URL_ARCH }
                    .optBoolean("pinned", false)
        }
        assertEquals(5, favoriteUrls(after).size)
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    // ---- 10. Favorite tile dragged onto another tile reorders the grid ------

    @Test
    fun favDrag_reordersGrid() {
        resetAndLaunch()
        openSidebar()

        val yt = awaitObject("YouTube tile") { device.findObject(By.desc("YouTube")) }
        val muse = awaitObject("Muse tile") { device.findObject(By.desc("Muse")) }
        val src = Point(yt.visibleBounds.centerX(), yt.visibleBounds.centerY())
        val dst = Point(muse.visibleBounds.centerX(), muse.visibleBounds.centerY())
        pressMoveDrag(src.x, src.y, dst.x, dst.y)

        val after = awaitState("grid reordered") { s ->
            favoriteUrls(s) == listOf(URL_GMAIL, URL_GEMINI, URL_CLAUDE, URL_YOUTUBE)
        }
        assertEquals(listOf(URL_GMAIL, URL_GEMINI, URL_CLAUDE, URL_YOUTUBE), favoriteUrls(after))
    }

    // ---- 11. Stocked rows dragged within the shelf reorder it ---------------

    @Test
    fun stockDrag_reordersShelf() {
        resetAndLaunch()
        openSidebar()

        // First stock Moon so the shelf has two rows (arch, moon).
        val target = stockRowCenter()
        val moonSrc = rowCenter(1)
        longPressDrag(moonSrc.x, moonSrc.y, target.x, target.y)
        awaitState("moon stocked") { s ->
            tabsOf(s).count { it.optBoolean("pinned", false) } == 2
        }

        val archObj = awaitObject("arch stocked row") { device.findObject(By.textContains("tndd/arch")) }
        val moonObj = awaitObject("moon stocked row") { device.findObject(By.textContains("Moon")) }
        val archPt = Point(archObj.visibleBounds.centerX(), archObj.visibleBounds.centerY())
        val moonPt = Point(moonObj.visibleBounds.centerX(), moonObj.visibleBounds.centerY())
        // Drag the top stocked row down past the second row.
        val topPt = if (archPt.y < moonPt.y) archPt else moonPt
        val botPt = if (archPt.y < moonPt.y) moonPt else archPt
        val expectedOrder = if (archPt.y < moonPt.y) {
            listOf(URL_MOON, URL_ARCH)
        } else {
            listOf(URL_ARCH, URL_MOON)
        }
        pressMoveDrag(topPt.x, topPt.y, botPt.x, botPt.y + (rowHPx * 0.35f).toInt())

        val after = awaitState("shelf reordered") { s ->
            tabsOf(s).filter { it.optBoolean("pinned", false) }.map { it.getString("url") } == expectedOrder
        }
        assertEquals(
            expectedOrder,
            tabsOf(after).filter { it.optBoolean("pinned", false) }.map { it.getString("url") }
        )
    }

    private fun findSidebarText(substring: String): UiObject2? {
        val maxRight = (device.displayWidth * 0.85f).toInt()
        return device.findObjects(By.textContains(substring)).firstOrNull { obj ->
            val b = obj.visibleBounds
            b.width() > 0 && b.height() > 0 && b.right <= maxRight && b.top > (device.displayHeight * 0.25f).toInt()
        }
    }

    // ---- 12. Folder tab drag: into folder (bar intact), reorder inside, pull out ----

    @Test
    fun folderTabDrag_intoFolder_reorderWithin_and_pullOut() {
        val activity = launchOfflineSidebarFixture()
        val before = awaitState("Moon tab") { URL_MOON in tabUrls(it) }
        val moonId = tabsOf(before).single { it.getString("url") == URL_MOON }.getLong("id")
        val requests = servePage(activity, moonId, URL_MOON, "Moon offline")
        awaitObject("Moon flow row") { findSidebarText("Moon") }.click()
        awaitState("active offline Moon") { s ->
            space(s).getLong("activeTabId") == moonId && tabsOf(s).any {
                it.getLong("id") == moonId && !it.getBoolean("pinned") && it.getString("title") == "Moon offline"
            }
        }
        assertTrue(requests.get() > 0)
        openSidebar()
        createFolder("Work", listOf("Work"))

        // The drag journey begins with an empty, expanded Stock folder.
        val seeded = awaitState("empty Stock folder Work prepared") { s ->
            foldersOf(s).any { it.getString("name") == "Work" && it.optBoolean("pinned", false) }
        }
        val workId = foldersOf(seeded).first { it.getString("name") == "Work" }.getLong("id")

        // Drag Moon (flow index 1) into folder "Work".
        val workHeader = awaitObject("Work folder header") { device.findObject(By.text("Work")) }
        val moonSrc = rowCenter(1)
        pressMoveDrag(
            moonSrc.x, moonSrc.y,
            workHeader.visibleBounds.centerX(), workHeader.visibleBounds.centerY()
        )
        awaitState("moon filed into Work") { s ->
            space(s).getLong("activeTabId") == moonId && tabsOf(s).any {
                it.getLong("id") == moonId &&
                it.getString("url") == URL_MOON &&
                    it.optBoolean("pinned", false) &&
                    !it.isNull("folderId") &&
                    it.getLong("folderId") == workId
            }
        }

        // Now Work has a child tab (Moon) with a vertical colored bar.
        // Drag Google from outside onto the TOP half of Moon inside Work:
        // 1) Moon must animate downward (make-room push-aside, issue #18).
        // 2) Dropping inserts Google at slot 0 ([Google, Moon]), not coarsely appending at the end.
        val moonBefore = awaitObject("Moon inside Work") { findSidebarText("Moon") }.visibleBounds
        val googleObj = awaitObject("Google row") { findSidebarText("google -") }
        val googlePt = Point(googleObj.visibleBounds.centerX(), googleObj.visibleBounds.centerY())
        val dropTopY = moonBefore.top + 4

        val downTime = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, googlePt.x.toFloat(), googlePt.y.toFloat(), downTime)
        val steps = 24
        for (i in 1..steps) {
            inject(
                MotionEvent.ACTION_MOVE,
                googlePt.x + (moonBefore.centerX() - googlePt.x) * i / steps.toFloat(),
                googlePt.y + (dropTopY - googlePt.y) * i / steps.toFloat(),
                downTime
            )
            SystemClock.sleep(20)
        }
        SystemClock.sleep(260)
        val moonDuringHover = findSidebarText("Moon")?.visibleBounds
        assertTrue(
            "existing folder child must shift down to make room for external tab (#18): before=$moonBefore during=$moonDuringHover",
            moonDuringHover != null && moonDuringHover.top > moonBefore.top + (rowHPx / 2)
        )
        inject(MotionEvent.ACTION_UP, moonBefore.centerX().toFloat(), dropTopY.toFloat(), downTime)

        awaitState("google inserted at top slot of Work before moon") { s ->
            val inWork = tabsOf(s).filter { !it.isNull("folderId") && it.getLong("folderId") == workId }
            inWork.map { it.getString("url") } == listOf(URL_GOOGLE, URL_MOON)
        }

        // Reorder within Work: drag Google (first child) down onto Moon (second child).
        // Both tabs must stay in Work with reversed order [Moon, Google].
        val googleInWork = awaitObject("Google in Work") { findSidebarText("google -") }.visibleBounds
        val moonInWork = awaitObject("Moon in Work") { findSidebarText("Moon") }.visibleBounds
        pressMoveDrag(
            googleInWork.centerX(), googleInWork.centerY(),
            moonInWork.centerX(), moonInWork.centerY() + (rowHPx * 0.25f).toInt()
        )
        awaitState("reordered inside Work") { s ->
            val inWork = tabsOf(s).filter { !it.isNull("folderId") && it.getLong("folderId") == workId }
            inWork.map { it.getString("url") } == listOf(URL_MOON, URL_GOOGLE)
        }

        // Pull Moon downward out of Work into Flow list.
        // Wait until Moon's row bounds settle in the top slot after the reorder rebuild
        // so the press never lands on the wrong row or a mid-rebuild detached view.
        var lastMoonBounds: Rect? = null
        awaitCondition("Moon settled at top of Work") {
            val moonObj = findSidebarText("Moon")
            val googleObj2 = findSidebarText("google -")
            if (!onScreen(moonObj) || !onScreen(googleObj2)) {
                lastMoonBounds = null
                return@awaitCondition false
            }
            val mb = moonObj!!.visibleBounds
            val gb = googleObj2!!.visibleBounds
            val ordered = mb.top < gb.top
            val stable = ordered && lastMoonBounds == mb
            lastMoonBounds = mb
            stable
        }
        val moonToPull = awaitObject("Moon to pull out") { findSidebarText("Moon") }.visibleBounds
        val rv = tabRecycler().visibleBounds
        val dropY = (rv.bottom - rowHPx).coerceAtLeast(rv.top + rowHPx / 2)
        pressMoveDrag(
            moonToPull.centerX(), moonToPull.centerY(),
            rv.centerX(), dropY
        )
        awaitState("moon pulled out of Work to Flow") { s ->
            val moon = tabsOf(s).first { it.getString("url") == URL_MOON }
            !moon.optBoolean("pinned", false) && moon.isNull("folderId")
        }
    }

    // ---- 13. Folder drag: reorder downward, move Stock->Flow, unstock child safely ----

    @Test
    fun folderDrag_reorderDownward_and_moveAcrossSections() {
        launchOfflineSidebarFixture()
        createFolder("Alpha", listOf("Alpha"))
        createFolder("Beta", listOf("Alpha", "Beta"))

        val afterBoth = awaitState("Stock folder fixture [Alpha, Beta]") { s ->
            foldersOf(s).map { it.getString("name") } == listOf("Alpha", "Beta") &&
                foldersOf(s).all { it.optBoolean("pinned", false) && it.optBoolean("expanded", false) }
        }
        val alphaId = foldersOf(afterBoth).first { it.getString("name") == "Alpha" }.getLong("id")

        // File Moon into Alpha so we verify child tabs follow the folder across sections.
        val alphaHeader = awaitObject("Alpha header") { device.findObject(By.text("Alpha")) }.visibleBounds
        val moonSrc = rowCenter(1)
        pressMoveDrag(moonSrc.x, moonSrc.y, alphaHeader.centerX(), alphaHeader.centerY())
        awaitState("Moon in Alpha") { s ->
            tabsOf(s).any { it.getString("url") == URL_MOON && !it.isNull("folderId") && it.getLong("folderId") == alphaId }
        }

        // Drag Alpha downward past Beta to reorder Stock folders [Alpha, Beta] -> [Beta, Alpha].
        val alphaBounds = awaitObject("Alpha header for reorder") { device.findObject(By.text("Alpha")) }.visibleBounds
        val betaBounds = awaitObject("Beta header for reorder") { device.findObject(By.text("Beta")) }.visibleBounds
        pressMoveDrag(
            alphaBounds.centerX(), alphaBounds.centerY(),
            betaBounds.centerX(), betaBounds.centerY() + (rowHPx * 0.2f).toInt()
        )
        awaitState("Stock folders reordered to [Beta, Alpha]") { s ->
            foldersOf(s).filter { it.optBoolean("pinned", false) }.map { it.getString("name") } == listOf("Beta", "Alpha")
        }

        // Drag Alpha down into Flow section; both Alpha and its child Moon become unpinned.
        val alphaNow = awaitObject("Alpha header for Flow move") { device.findObject(By.text("Alpha")) }.visibleBounds
        val rv = tabRecycler().visibleBounds
        pressMoveDrag(
            alphaNow.centerX(), alphaNow.centerY(),
            rv.centerX(), rv.top + rowHPx / 2
        )
        awaitState("Alpha and child moved to Flow") { s ->
            val alpha = foldersOf(s).first { it.getLong("id") == alphaId }
            val moon = tabsOf(s).first { it.getString("url") == URL_MOON }
            !alpha.optBoolean("pinned", false) &&
                !moon.optBoolean("pinned", false) &&
                !moon.isNull("folderId") &&
                moon.getLong("folderId") == alphaId
        }
    }

    private fun launchOfflineSidebarFixture(): MainActivity {
        val context = instrumentation.targetContext
        val seed = BrowserState.seedForTest().apply { startupNewTabMinutes = -1 }
        seed.favorites.first().apply {
            url = "https://history-fixture.invalid/visit"
            currentUrl = url
        }
        val space = seed.currentSpace()
        val placeholder = space.tabs.first { it.pinned }
        placeholder.url = "about:blank"
        placeholder.title = "Folder fixture"
        placeholder.pinnedUrl = placeholder.url
        placeholder.pinnedTitle = placeholder.title
        space.activeTabId = placeholder.id
        java.io.File(context.filesDir, "arch-state.json").writeText(seed.toJson().toString())
        val intent = context.packageManager.getLaunchIntentForPackage(PKG)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        awaitCondition("offline fixture page loaded") {
            var loaded = false
            instrumentation.runOnMainSync {
                loaded = activity.webView.url == "about:blank" && activity.webView.progress == 100 &&
                    !activity.commandBarVisible && !activity.pageAnimBusy
            }
            loaded
        }
        instrumentation.runOnMainSync { activity.openSidebar() }
        awaitSidebarReady()
        return activity
    }

    @Test
    fun folderCreation_fromSpaceMenu_persists() {
        launchOfflineSidebarFixture()
        createFolder("Created in UI", listOf("Created in UI"))
    }

    private fun createFolder(name: String, names: List<String>) {
        // Exercise exactly one real menu opening, dialog, name input and
        // confirmation. A missing menu is a creation failure, not a drag failure.
        val menu = awaitObject("space menu button") { device.findObject(By.desc("スペースメニュー")) }
        menu.click()
        val menuChoice = awaitObject("create folder menu item") { device.findObject(By.text("フォルダを作成")) }
        menuChoice.click()
        val input = awaitObject("folder name input") { device.findObject(By.desc("フォルダ名")) }
        input.text = name
        val createButton = awaitObject("create folder button") { device.findObject(By.text("作成")) }
        createButton.click()
        val after = awaitState("folder created and persisted") { s ->
            val folders = foldersOf(s)
            folders.map { it.getString("name") } == names &&
                folders.all { it.getBoolean("pinned") && it.getBoolean("expanded") }
        }
        assertEquals(names.size, foldersOf(after).map { it.getLong("id") }.distinct().size)
        awaitCondition("folder creation dialog dismissed") { !onScreen(device.findObject(By.desc("フォルダ名"))) }
        awaitSidebarReady()
        awaitObject("created folder header visible") { device.findObject(By.text(name)) }
    }

    private companion object {
        const val PKG = "ai.muse.archproto"
        const val URL_ORION = "https://www.google.com/search?q=github+orion"
        const val URL_MOON = "https://www.moonofalabama.org/"
        const val URL_GOOGLE = "https://www.google.com/"
        const val URL_ZIGZAG = "https://github.com/ZigaoWang/zigzag"
        const val URL_CLAUDE = "https://claude.ai/"
        const val URL_GEMINI = "https://gemini.google.com/"
        const val URL_ARCH = "https://github.com/tndd/arch"
        const val URL_YOUTUBE = "https://www.youtube.com/"
        const val URL_GMAIL = "https://mail.google.com/"
    }
}
