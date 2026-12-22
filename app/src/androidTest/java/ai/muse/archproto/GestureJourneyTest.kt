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
    private val rowHPx: Int get() = (50 * density).toInt() // tabRowH in MainActivity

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
        val favs = space(state).getJSONArray("favorites")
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
        awaitObject("sidebar open") { addressField() }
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
    private fun stockRowCenter(): Point = shelfRowCenterByText("tndd/arch")

    /** Centre of a stocked (shelf) row whose title carries [part]. */
    private fun shelfRowCenterByText(part: String): Point {
        val obj = awaitObject("stocked row [$part]") {
            device.findObject(By.textContains(part))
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
        // the threshold — a new example.com tab appears and activates.
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe((w * 0.85).toInt(), h / 2, (w * 0.15).toInt(), h / 2, 25)
        val afterFirst = awaitState("swipe-created tab") { s ->
            tabUrls(s).size == 6 && activeTabUrl(s) == "https://example.com/"
        }
        assertEquals(6, tabUrls(afterFirst).size)
        // A creation names no position, so the new tab takes the
        // head of the flow (v20) — not the end.
        assertEquals(
            "swipe-created tab appears at the head of the flow",
            "https://example.com/", unpinnedUrls(afterFirst).first()
        )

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

    // ---- 3. Tab dragged onto the favorites grid MOVES there (v22) ----------
    // Until v21 this drop was a registration: the tile appeared
    // and the tab stayed (a copy). The user reversed that rule —
    // a drag carries the thing itself, so a tab carried onto the
    // grid leaves the flow and lives on as a tile, the same shape
    // as the tile trips in the other direction (tests 4, 8).

    @Test
    fun tabDrag_ontoFavoritesGrid_movesTabToGrid_tabLeavesFlow() {
        resetAndLaunch()
        openSidebar()

        // The Gmail tile's label sits inside the favorites grid; the
        // dragged row's centre landing there is the drop.
        val gmail = awaitObject("Gmail tile") { device.findObject(By.text("Gmail")) }
        val target = Point(gmail.visibleBounds.centerX(), gmail.visibleBounds.centerY())

        // Drag the Moon row (list index 1) up onto the grid.
        val src = rowCenter(1)
        longPressDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("tab moved onto the grid") { s ->
            URL_MOON in favoriteUrls(s) && URL_MOON !in tabUrls(s)
        }
        assertEquals(5, favoriteUrls(after).size)
        assertEquals(
            "the tab left the flow: it IS the tile now",
            4, tabUrls(after).size
        )
    }

    // ---- 4. Favorite tile dragged onto the list moves (not a copy) ----------
    // The tile's drag starts on movement alone since v16 (no
    // long-press gate), so this uses the press-and-move stream.

    @Test
    fun favoriteDrag_ontoList_movesToTab() {
        resetAndLaunch()
        openSidebar()

        val claude = awaitObject("Muse tile") { device.findObject(By.text("Muse")) }
        val src = Point(claude.visibleBounds.centerX(), claude.visibleBounds.centerY())
        val rv = tabRecycler().visibleBounds
        pressMoveDrag(src.x, src.y, rv.centerX(), rv.centerY())

        val after = awaitState("favorite moved to a tab") { s ->
            URL_CLAUDE !in favoriteUrls(s) && URL_CLAUDE in tabUrls(s)
        }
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
        // The tab archived here is Moon (index 1), not the last row:
        // the sidebar's floating New Tab button overlaps the bottom
        // row's right end (measured on screen at [116,569][250,618]
        // against the last row's [16,570][252,620]), so a tap aimed
        // at the last row's archive button lands on New Tab instead —
        // which is exactly what the state showed (a fresh
        // example.com tab) in three consecutive CI runs.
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

    /**
     * Swipe a row open in the given direction, then tap the revealed
     * button at the x the lambda computes from the list's bounds (the
     * tap's y is the row's centre). The buttons live under the row's
     * face, so a successful tap is itself the proof of the reveal:
     * if the face were still covering them, the tap would land on the
     * face instead and the caller's state wait would time out.
     */
    /**
     * Swipe a row open and tap the revealed action button.
     *
     * The tap is a coordinate computed from the app's own layout
     * constants (read from MainActivity): a rightward reveal snaps
     * the face to +144dp, exposing two 72dp buttons — pin first, its
     * centre at rowLeft + 36dp; a leftward reveal snaps to −84dp,
     * one archive button centred at rowRight − 42dp.
     *
     * Finding the button by its label in the UI tree was tried and
     * abandoned: every row carries a hidden button layer whose
     * visibleBounds UiAutomator reports at full size even while the
     * face covers it (bounds account for clipping, not occlusion),
     * so the search kept returning other rows' buried buttons and
     * the click selected their tabs instead. The state assertion
     * after the tap is the verdict on whether it landed.
     */
    private fun revealAndTap(rowIndex: Int, rightward: Boolean) {
        val b = tabRecycler().visibleBounds
        val center = rowCenter(rowIndex)
        // The travel is clamped INSIDE the row's bounds. On the CI
        // emulator's small 320px-wide screen, the unclamped start of
        // the leftward swipe landed past the row's right edge, on the
        // scrim — and the page underneath read the whole motion as
        // its own left-swipe new-tab gesture and created a tab. The
        // hierarchy dump of that failure is what showed the sidebar
        // open, the row unrevealed, and the swipe's start point
        // outside the row.
        // The leftward swipe also starts clear of the row's right
        // end: the row's ✕ (close) button sits there, and a stream
        // that starts on the ✕ is consumed by the button — the face
        // never sees it and no reveal happens (also from CI state:
        // the tap after such a swipe simply re-selected the row).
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
        // The settle animation is 160 ms in the app (and scaled to
        // zero on the CI emulator); this waits for the face to come
        // to rest, not for state — the state assertions do that.
        SystemClock.sleep(700)
        if (rightward) {
            device.click(b.left + (36 * density).toInt(), center.y)
        } else {
            device.click(b.right - (42 * density).toInt(), center.y)
        }
    }

    // ---- 6. Address-pill swipe opens the history page ------------------------

    @Test
    fun pillSwipe_opensHistoryPage() {
        resetAndLaunch()
        openSidebar()

        // Make one real visit so the history has a row to show: tap
        // the YouTube favorite (loads in the active tab and records).
        val youtube = awaitObject("YouTube tile") { device.findObject(By.text("YouTube")) }
        youtube.click()
        val visited = awaitState("visit recorded in history", 30_000) { s ->
            s.optJSONArray("history")?.length()?.let { it >= 1 } == true
        }
        val visitedHost = android.net.Uri.parse(
            visited.getJSONArray("history").getJSONObject(0).getString("url")
        ).host ?: ""

        openSidebar()

        // Rightward swipe across the address pill, finger-tracked like
        // the new-page drag: past ~35% of the width it commits.
        val pill = awaitObject("address pill") { addressField() }
        val pb = pill.visibleBounds
        device.swipe(
            pb.left + 40, pb.centerY(),
            (device.displayWidth * 0.62).toInt(), pb.centerY(), 25
        )

        // The history page is up: its archive toggle exists only there.
        awaitObject("history page open") { device.findObject(By.text("アーカイブ")) }
        // And the recorded visit is listed (its URL line carries the host).
        if (visitedHost.isNotEmpty()) {
            awaitObject("history row for the visit") {
                device.findObject(By.textContains(visitedHost))
            }
        }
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

        val gemini = awaitObject("Gemini tile") { device.findObject(By.text("Gemini")) }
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

    // ---- 9. Stocked row dragged onto the grid MOVES there (v22) ------------
    // The reverse trip, under the same rule as test 3: until v21
    // this was a registration (the stocked tab stayed, a tile
    // appeared); since v22 both directions of the grid trip are
    // moves, so the stocked tab leaves the shelf and lives on as
    // a tile. The shelf row starts its drag on vertical travel
    // alone (horizontal is the swipe-reveal's), so the finger
    // travels straight up the row's own x and releases over the
    // grid.

    @Test
    fun stockDrag_ontoGrid_movesTabToGrid_stockLeaves() {
        resetAndLaunch()
        openSidebar()

        val src = stockRowCenter()
        val gmail = awaitObject("Gmail tile") { device.findObject(By.text("Gmail")) }
        val target = Point(src.x, gmail.visibleBounds.centerY())
        pressMoveDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("stock moved onto the grid") { s ->
            URL_ARCH in favoriteUrls(s) && URL_ARCH !in tabUrls(s)
        }
        assertEquals(5, favoriteUrls(after).size)
        assertEquals(
            "the tab is gone from the shelf: it IS the tile now",
            4, tabUrls(after).size
        )
    }

    // ---- 10-12. Stocked row dragged into the flow lands where it drops (v20) -
    // The reverse of test 7, and the round trip's missing half: a
    // stocked tab dragged down into the flow must take the position
    // of the row it is dropped on — the same drop-point-to-index
    // rule the flow's own reorder uses (test 2). Before v20 this
    // path had no test at all, and on the real device the tab
    // arrived at the same place (the end) wherever it was dropped:
    // the drop point never reached the insertion index. The three
    // drops below pin the top, the middle and the bottom of the
    // flow. The shelf row starts on vertical travel alone, so
    // press-and-move, like test 9.

    @Test
    fun stockDrag_ontoFlowTop_landsAtTop() {
        resetAndLaunch()
        openSidebar()

        val src = stockRowCenter()
        // Release over the UPPER half of the first flow row: the
        // stocked tab takes that row's place, ahead of it.
        val dst = rowCenter(0)
        pressMoveDrag(src.x, src.y, dst.x, dst.y - (rowHPx * 0.3f).toInt())

        val after = awaitState("stock landed at the top of the flow") { s ->
            unpinnedUrls(s).firstOrNull() == URL_ARCH &&
                !tabsOf(s).first { it.getString("url") == URL_ARCH }
                    .optBoolean("pinned", false)
        }
        assertEquals(
            listOf(URL_ARCH, URL_ORION, URL_MOON, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(after)
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    @Test
    fun stockDrag_ontoFlowMiddle_landsInMiddle() {
        resetAndLaunch()
        openSidebar()

        val src = stockRowCenter()
        // Release over the LOWER half of the second flow row: the
        // stocked tab lands directly after it.
        val dst = rowCenter(1)
        pressMoveDrag(src.x, src.y, dst.x, dst.y + (rowHPx * 0.3f).toInt())

        val after = awaitState("stock landed in the middle of the flow") { s ->
            unpinnedUrls(s).indexOf(URL_ARCH) == 2 &&
                !tabsOf(s).first { it.getString("url") == URL_ARCH }
                    .optBoolean("pinned", false)
        }
        assertEquals(
            listOf(URL_ORION, URL_MOON, URL_ARCH, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(after)
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    @Test
    fun stockDrag_ontoFlowBottom_landsAtBottom() {
        resetAndLaunch()
        openSidebar()

        val src = stockRowCenter()
        // Release over the LOWER half of the last flow row: the
        // stocked tab lands after it, at the end of the flow.
        val dst = rowCenter(3)
        pressMoveDrag(src.x, src.y, dst.x, dst.y + (rowHPx * 0.3f).toInt())

        val after = awaitState("stock landed at the bottom of the flow") { s ->
            unpinnedUrls(s).lastOrNull() == URL_ARCH &&
                !tabsOf(s).first { it.getString("url") == URL_ARCH }
                    .optBoolean("pinned", false)
        }
        assertEquals(
            listOf(URL_ORION, URL_MOON, URL_GOOGLE, URL_ZIGZAG, URL_ARCH),
            unpinnedUrls(after)
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    // ---- 13. Tile dragged into the flow takes the drop position (v20) ------
    // A drag always names its position: a tile dropped on a flow
    // row becomes a tab AT that row (here, ahead of the first
    // row), not at a fixed end. Only the position-less creations
    // (button, page swipe, tile tap) default to the head of the
    // flow. The tile is consumed (a move, v11) and the new tab
    // opens, closing the sidebar behind it.

    @Test
    fun tileDrag_ontoFlowRow_landsAtDropPosition() {
        resetAndLaunch()
        openSidebar()

        val claude = awaitObject("Muse tile") { device.findObject(By.text("Muse")) }
        val src = Point(claude.visibleBounds.centerX(), claude.visibleBounds.centerY())
        val dst = rowCenter(0)
        pressMoveDrag(src.x, src.y, dst.x, dst.y - (rowHPx * 0.3f).toInt())

        val after = awaitState("tile landed at the drop position") { s ->
            URL_CLAUDE !in favoriteUrls(s) &&
                unpinnedUrls(s).firstOrNull() == URL_CLAUDE
        }
        assertEquals(
            listOf(URL_CLAUDE, URL_ORION, URL_MOON, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(after)
        )
        assertEquals(3, favoriteUrls(after).size)
        assertEquals(6, tabUrls(after).size)
        awaitCondition("sidebar closed after the move") { !onScreen(addressField()) }
    }

    // ---- 14. Stock → flow after a round trip lands at the drop point (v20) --
    // The device bug behind tests 10-12's late arrival: a tab that
    // had been stocked and un-stocked left a detached row view in
    // the shelf registry, and drop zones were built from that stale
    // view in preference to the live list row — so on a device
    // where tabs round-trip, drops onto such rows fell through to
    // the bare-list zone and landed at the end wherever they were
    // released. A fresh seed has no stale entries, which is why
    // the plain stock → flow tests cannot see it. This test makes
    // the round trip first (Moon: flow → shelf → flow), then drops
    // the stocked Arch tab onto Moon's row: it must land beside
    // Moon, at the drop point.

    @Test
    fun stockDrag_afterRoundTrip_landsAtDropPoint() {
        resetAndLaunch()
        openSidebar()

        // Moon makes the round trip: stock it (test 7's drag)...
        val moonRow = rowCenter(1)
        longPressDrag(moonRow.x, moonRow.y, stockRowCenter().x, stockRowCenter().y)
        awaitState("moon stocked") { s ->
            tabsOf(s).first { it.getString("url") == URL_MOON }
                .optBoolean("pinned", false)
        }
        // ...and bring it back onto the top of the flow.
        val moonShelf = shelfRowCenterByText("Moon")
        val top = rowCenter(0)
        pressMoveDrag(moonShelf.x, moonShelf.y, top.x, top.y - (rowHPx * 0.3f).toInt())
        awaitState("moon back at the top of the flow") { s ->
            unpinnedUrls(s).firstOrNull() == URL_MOON
        }

        // Now drop the stocked Arch tab onto the LOWER half of
        // Moon's row: it must land directly after Moon — the drop
        // point, not the end of the flow.
        val src = stockRowCenter()
        val dst = rowCenter(0)
        pressMoveDrag(src.x, src.y, dst.x, dst.y + (rowHPx * 0.3f).toInt())

        val after = awaitState("arch landed beside moon after the round trip") { s ->
            unpinnedUrls(s) == listOf(URL_MOON, URL_ARCH, URL_ORION, URL_GOOGLE, URL_ZIGZAG)
        }
        assertEquals(
            listOf(URL_MOON, URL_ARCH, URL_ORION, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(after)
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    // ---- 15. A row drag released at the list's top does not open history (v21)
    // The list's history-swipe observer only ever sees a row's
    // stream after the RecyclerView intercepts it for the drag —
    // its DOWN went to the row. Judging the intercepted UP
    // against the observer's stale DOWN point (0,0 on a fresh
    // sidebar) read this release — far right, near the top — as a
    // rightward swipe and opened the history page over the drop.
    // The observer now judges only streams whose DOWN it saw.

    @Test
    fun rowDrag_releaseUpperRight_doesNotOpenHistory() {
        resetAndLaunch()
        openSidebar()

        val rv = tabRecycler().visibleBounds
        val src = rowCenter(0)
        // Long-press drag the first row to the list's upper right
        // and release there: against a (0,0) origin this is a long,
        // horizontally dominant travel.
        longPressDrag(src.x, src.y, rv.right - 16, rv.top + (rowHPx * 0.2f).toInt())

        // Give a misfired history page time to appear, then check
        // it did not: its 履歴 header exists only there (the rows'
        // own アーカイブ buttons would match an archive search
        // even with the page closed, so they cannot be the marker).
        SystemClock.sleep(1_500)
        assertFalse(
            "history page must not open over a row drag",
            onScreen(device.findObject(By.text("履歴")))
        )
        assertTrue("sidebar still open after the drag", onScreen(addressField()))
    }

    // ---- 16. Tile onto the flow head with an EMPTY shelf lands in the flow (v21)
    // An empty shelf's drop zone used to extend one row down,
    // past the divider into the first flow row's upper half, and
    // the shelf is judged before the rows — so this exact drop
    // (tile onto the upper half of the first row, the head of the
    // flow) was read as stocking. The zone now stops at the list.

    @Test
    fun tileDrag_ontoFlowHead_emptyShelf_landsInFlowNotStock() {
        resetAndLaunch()
        openSidebar()

        // Empty the shelf first: the stocked Arch tab joins the
        // flow at its head (test 10's drag).
        val stock = stockRowCenter()
        val head = rowCenter(0)
        pressMoveDrag(stock.x, stock.y, head.x, head.y - (rowHPx * 0.3f).toInt())
        awaitState("shelf emptied, arch at the flow head") { s ->
            unpinnedUrls(s).firstOrNull() == URL_ARCH &&
                tabsOf(s).none { it.optBoolean("pinned", false) }
        }

        // Now the tile onto the UPPER half of the first flow row.
        val claude = awaitObject("Muse tile") { device.findObject(By.text("Muse")) }
        val src = Point(claude.visibleBounds.centerX(), claude.visibleBounds.centerY())
        val dst = rowCenter(0)
        pressMoveDrag(src.x, src.y, dst.x, dst.y - (rowHPx * 0.3f).toInt())

        val after = awaitState("tile landed at the flow head, not stocked") { s ->
            URL_CLAUDE !in favoriteUrls(s) &&
                unpinnedUrls(s).firstOrNull() == URL_CLAUDE &&
                tabsOf(s).none { it.optBoolean("pinned", false) }
        }
        assertEquals(
            listOf(URL_CLAUDE, URL_ARCH, URL_ORION, URL_MOON, URL_GOOGLE, URL_ZIGZAG),
            unpinnedUrls(after)
        )
        assertEquals(3, favoriteUrls(after).size)
        awaitCondition("sidebar closed after the move") { !onScreen(addressField()) }
    }

    // ---- 17. Stocked tab dropped on a folder header is filed there (v21)
    // Folder zones are built from the live header view matched by
    // holder, not from a bind-time registry that recycling rots
    // (an off-screen folder's entry could point at another
    // folder's header and win the hit-test). The recycling rot
    // itself needs a long folder list scrolled past the viewport
    // to reproduce black-box; this pins the path it feeds —
    // create a folder from the header icon, drop the stocked tab
    // on its header, and the tab is filed into that folder.

    @Test
    fun stockDrag_ontoFolderHeader_filesTab() {
        resetAndLaunch()
        openSidebar()

        // Create the folder from the folder icon at the left end
        // of the Clear divider (v22; it sat in the space header
        // until v21). Found by its content description either way.
        val folderButton = awaitObject("folder button") {
            device.findObject(By.desc("フォルダを作成"))
        }
        folderButton.click()
        awaitObject("folder dialog") { device.findObject(By.text("作成")) }
        // The dialog's input is the lower of the two EditTexts on
        // screen (the address pill is the upper one).
        val inputs = device.findObjects(By.clazz("android.widget.EditText"))
            .filter { onScreen(it) }
        assertTrue("dialog input present", inputs.isNotEmpty())
        inputs.maxByOrNull { it.visibleBounds.top }!!.setText("テスト")
        device.findObject(By.text("作成")).click()
        val created = awaitState("folder created") { s ->
            space(s).optJSONArray("folders")?.length() == 1
        }
        val folderId = space(created).getJSONArray("folders")
            .getJSONObject(0).getLong("id")

        // Drop the stocked Arch tab onto the folder header (the
        // first item in the list, above the unfiled rows).
        val header = awaitObject("folder header") { device.findObject(By.text("テスト")) }
        val hb = header.visibleBounds
        val src = stockRowCenter()
        pressMoveDrag(src.x, src.y, hb.centerX(), hb.centerY())

        val after = awaitState("arch filed into the folder") { s ->
            tabsOf(s).first { it.getString("url") == URL_ARCH }
                .optLong("folderId", -1L) == folderId
        }
        assertFalse(
            "filed tab leaves the shelf",
            tabsOf(after).first { it.getString("url") == URL_ARCH }
                .optBoolean("pinned", false)
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    // ---- 18. Tile dragged onto another tile reorders the grid (v22 audit) --
    // The grid's own reorder (v16) had no test at all until this
    // audit — the path existed, but nothing pinned it, which is
    // how a reorder can read as "still not there" on the device
    // with no failing test anywhere. Dropping a tile on the RIGHT
    // half of another tile lands it directly after that tile; the
    // drop point is offset from the anchor's centre for the same
    // reason as test 2's — exactly on the centre is the boundary
    // between before and after, not a side.

    @Test
    fun tileDrag_ontoTile_reordersGrid() {
        resetAndLaunch()
        openSidebar()

        val youtube = awaitObject("YouTube tile") { device.findObject(By.text("YouTube")) }
        val gmail = awaitObject("Gmail tile") { device.findObject(By.text("Gmail")) }
        val src = Point(youtube.visibleBounds.centerX(), youtube.visibleBounds.centerY())
        val dst = Point(
            gmail.visibleBounds.centerX() + (40 * density).toInt(),
            gmail.visibleBounds.centerY()
        )
        pressMoveDrag(src.x, src.y, dst.x, dst.y)

        val after = awaitState("grid reordered") { s ->
            favoriteUrls(s) == listOf(URL_GMAIL, URL_YOUTUBE, URL_GEMINI, URL_CLAUDE)
        }
        assertEquals(
            listOf(URL_GMAIL, URL_YOUTUBE, URL_GEMINI, URL_CLAUDE),
            favoriteUrls(after)
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    // ---- 19. Tile dragged onto an EMPTY grid cell moves to the end (v22) ---
    // The grid pads itself to at least 2x2, so an under-full grid
    // shows empty cells — drawn places in its geometry. Until v21
    // they had no drop zone: a tile carried onto one flew home,
    // and a reorder aimed at an empty cell read as the reorder
    // not working. The empty cell names the grid's end. Setup:
    // stocking the Gemini tile (test 8's trip) leaves three
    // favorites and one empty cell at the grid's end; the YouTube
    // tile dropped onto it takes the last place.

    @Test
    fun tileDrag_ontoEmptyCell_movesToGridEnd() {
        resetAndLaunch()
        openSidebar()

        val gemini = awaitObject("Gemini tile") { device.findObject(By.text("Gemini")) }
        val gSrc = Point(gemini.visibleBounds.centerX(), gemini.visibleBounds.centerY())
        val shelf = stockRowCenter()
        pressMoveDrag(gSrc.x, gSrc.y, shelf.x, shelf.y)
        awaitState("gemini stocked, grid down to three") { s ->
            favoriteUrls(s) == listOf(URL_YOUTUBE, URL_GMAIL, URL_CLAUDE)
        }

        val empty = awaitObject("empty grid cell") { device.findObject(By.text("＋")) }
        val dst = Point(empty.visibleBounds.centerX(), empty.visibleBounds.centerY())
        val youtube = awaitObject("YouTube tile") { device.findObject(By.text("YouTube")) }
        val src = Point(youtube.visibleBounds.centerX(), youtube.visibleBounds.centerY())
        pressMoveDrag(src.x, src.y, dst.x, dst.y)

        val after = awaitState("tile moved to the grid end") { s ->
            favoriteUrls(s) == listOf(URL_GMAIL, URL_CLAUDE, URL_YOUTUBE)
        }
        assertEquals(
            listOf(URL_GMAIL, URL_CLAUDE, URL_YOUTUBE),
            favoriteUrls(after)
        )
        assertEquals("no tab is created or lost", 6, tabUrls(after).size)
    }

    // ---- 20. Stocked row dragged onto another stocked row reorders it (v22) -
    // The shelf's own reorder had no test either (the audit's
    // third area). Setup stocks Moon (test 7's trip), so the
    // shelf holds [Arch, Moon]; dragging Arch onto the LOWER
    // half of Moon's row lands it directly after Moon. The
    // verdict is the pinned order in the persisted state — the
    // order the shelf renders and a cold start reloads.

    @Test
    fun stockDrag_ontoStockRow_reordersShelf() {
        resetAndLaunch()
        openSidebar()

        val moonRow = rowCenter(1)
        longPressDrag(moonRow.x, moonRow.y, stockRowCenter().x, stockRowCenter().y)
        awaitState("moon stocked, shelf is [arch, moon]") { s ->
            tabsOf(s).filter { it.optBoolean("pinned", false) }
                .map { it.getString("url") } == listOf(URL_ARCH, URL_MOON)
        }

        val src = stockRowCenter()
        val moonShelf = shelfRowCenterByText("Moon")
        pressMoveDrag(
            src.x, src.y,
            moonShelf.x, moonShelf.y + (rowHPx * 0.3f).toInt()
        )

        val after = awaitState("shelf reordered") { s ->
            tabsOf(s).filter { it.optBoolean("pinned", false) }
                .map { it.getString("url") } == listOf(URL_MOON, URL_ARCH)
        }
        assertEquals(
            listOf(URL_MOON, URL_ARCH),
            tabsOf(after).filter { it.optBoolean("pinned", false) }
                .map { it.getString("url") }
        )
        assertEquals("no tab is created or lost", 5, tabUrls(after).size)
    }

    // ---- 21. Flow reorder after round trips, read back cold (v22 audit) ----
    // Test 14 pins a stock → flow landing after a round trip;
    // this pins the FLOW's own reorder after the same
    // contamination, then re-reads the verdict the way a cold
    // start does: the activity is recreated with no data clear,
    // so the state is loaded back from the persisted file.
    // (saveState writes that file on every change, and every
    // assertion in this suite reads the file, never memory —
    // the file IS the restart's source.)

    @Test
    fun flowReorder_afterRoundTrip_persistsAcrossRecreate() {
        resetAndLaunch()
        openSidebar()

        // The round trip (test 14's shape): Moon stocks, then
        // returns to the head of the flow.
        val moonRow = rowCenter(1)
        longPressDrag(moonRow.x, moonRow.y, stockRowCenter().x, stockRowCenter().y)
        awaitState("moon stocked") { s ->
            tabsOf(s).first { it.getString("url") == URL_MOON }
                .optBoolean("pinned", false)
        }
        val moonShelf = shelfRowCenterByText("Moon")
        val top = rowCenter(0)
        pressMoveDrag(moonShelf.x, moonShelf.y, top.x, top.y - (rowHPx * 0.3f).toInt())
        awaitState("moon back at the flow head") { s ->
            unpinnedUrls(s) == listOf(URL_MOON, URL_ORION, URL_GOOGLE, URL_ZIGZAG)
        }

        // The flow's own reorder, on the round-tripped state:
        // drag the head row (Moon) down onto the third row.
        val src = rowCenter(0)
        val dst = rowCenter(2)
        longPressDrag(src.x, src.y, dst.x, dst.y + (rowHPx * 0.3f).toInt())
        val reordered = awaitState("flow reordered after the round trip") { s ->
            unpinnedUrls(s) == listOf(URL_ORION, URL_GOOGLE, URL_MOON, URL_ZIGZAG)
        }
        assertEquals(
            listOf(URL_ORION, URL_GOOGLE, URL_MOON, URL_ZIGZAG),
            unpinnedUrls(reordered)
        )

        // Cold re-read: recreate the activity (no data clear) so
        // the state comes back from the persisted file, and the
        // reordered order must survive the reload.
        val ctx = instrumentation.targetContext
        val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(intent)
        assertTrue(
            "app window reappeared after recreate",
            device.wait(Until.hasObject(By.pkg(PKG).depth(0)), 15_000)
        )
        val cold = awaitState("state reloaded after recreate") { true }
        assertEquals(
            "the reorder survives a cold reload of the persisted state",
            listOf(URL_ORION, URL_GOOGLE, URL_MOON, URL_ZIGZAG),
            unpinnedUrls(cold)
        )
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
