package ai.muse.archproto

import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Gesture journey tests: the gesture paths that kept breaking on
 * the real device, driven black-box through UiAutomator — real input
 * events through the same pipeline a finger uses — with every verdict
 * read back from the app's own persisted state file plus on-screen
 * checks where the screen itself is the claim.
 *
 * Two gesture instruments:
 * - UiDevice.swipe for the plain swipes (sidebar summon, row reveals,
 *   the address pill): a fast down-move-up is all those handlers read.
 * - A hand-injected MotionEvent stream for the drags, in two shapes.
 *   The long-press shape holds still past the framework timeout
 *   first, then travels in small steps: rows, folders and tiles are
 *   picked up by the long press (#138). The press-and-move shape
 *   starts travelling at once and must NOT pick anything up: that
 *   movement belongs to scrolling.
 *
 * Waiting is always "poll until the state/screen says so", never a
 * fixed sleep long enough to hope. Every test starts from the seed
 * state: resetAppState() (@Before) closes the screens the previous test
 * left and removes the saved state, so the order of tests does not matter.
 * The CI driver additionally runs each test method as its own
 * `am instrument` invocation with `pm clear` in between, which also
 * resets what the helper does not touch (WebView data, permissions).
 *
 * What this layer proves: each gesture is accepted, moves what it
 * should, and lands the state where the spec says. What it cannot
 * prove: how the drag feels under a real finger on the Fold — the
 * emulator's touch path is not the device's, so the final call on
 * feel stays with the real device.
 */
class GestureJourneyTest : UiJourneyTestBase() {

    private companion object {
        const val STOCK_TRAY_TEXT = "ここに離してストックへ"
    }

    // ---- Persisted state plumbing -------------------------------------------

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
        // No data clearing here: resetAppState() (@Before) removed the saved
        // state, so the launch below is a first launch onto the seed.
        val ctx = instrumentation.targetContext
        val intent = ctx.packageManager.getLaunchIntentForPackage(PKG)!!
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        intent.putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        ctx.startActivity(intent)
        awaitCondition("app window appeared") {
            device.hasObject(By.pkg(PKG).depth(0))
        }
        // The seed page's first finish persists the state file; its
        // presence is the "app is really up" signal the tests build on.
        val seed = awaitState("seed state written", 30_000) { true }
        val offline = ctx.applicationContext as OfflineApplication
        awaitCondition("active seed page requested locally") {
            offline.requested(space(seed).getLong("activeTabId"), URL_MOON)
        }
    }

    private fun onScreen(obj: UiObject2?): Boolean =
        obj?.visibleBounds?.isEmpty == false

    private fun awaitObject(
        desc: String,
        timeoutMs: Long = 15_000,
        finder: () -> UiObject2?
    ): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val obj = finder()
            if (onScreen(obj)) return obj!!
            SystemClock.sleep(100)
        }
        fail("Timed out waiting for UI [$desc]")
        throw AssertionError("unreachable")
    }

    private fun addressField(): UiObject2? =
        device.findObject(By.desc(MainActivity.ADDRESS_PILL_DESC))

    private fun openSidebar() {
        // 項目を選んだ直後は、波紋を見せてから閉じる。閉じ切る前に開く操作をすると打ち消される。
        awaitCondition("sidebar closed before reopening") {
            val bounds = addressField()?.visibleBounds
            bounds == null || bounds.isEmpty
        }
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe((w * 0.15).toInt(), h / 2, (w * 0.65).toInt(), h / 2, 20)
        awaitSidebarReady()
    }

    private fun awaitSidebarReady() {
        // A generic EditText is also present on live webpages and in system
        // dialogs. Require Arch's actual sidebar marker in the foreground.
        var lastBounds: Pair<Rect, Rect>? = null
        awaitCondition("Arch sidebar and space menu visible and settled", pollMs = 250) {
            val field = addressField()?.visibleBounds
            val menu = device.findObject(By.desc("スペースメニュー"))?.visibleBounds
            if (device.currentPackageName != PKG || field == null || field.isEmpty ||
                menu == null || menu.isEmpty) {
                lastBounds = null
                return@awaitCondition false
            }
            val current = field to menu
            val settled = lastBounds == current
            lastBounds = current
            settled
        }
    }

    private fun tabRecycler(): UiObject2 =
        awaitObject("tab list") {
            device.findObject(By.clazz("androidx.recyclerview.widget.RecyclerView"))
        }

    private fun flowBounds(): Rect {
        val list = tabRecycler().visibleBounds
        val newTab = awaitObject("new tab row") { device.findObject(By.text("新しいタブ")) }
        list.top = requireNotNull(newTab.parent).visibleBounds.bottom
        device.findObject(By.desc("スペースを追加"))?.let { list.bottom = it.visibleBounds.top }
        return list
    }

    /** Centre of the index-th visible row of the tab list. */
    private fun rowCenter(index: Int): Point {
        val b = flowBounds()
        return Point(b.centerX(), b.top + ((index + 0.5f) * rowHPx).toInt())
    }

    /** Centre of the stocked (shelf) row, found by its title text. */
    private fun stockRowCenter(): Point {
        val obj = awaitObject("stocked row") {
            findSidebarText("tndd/arch")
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

    /** Press and move at once — no hold. This is a scroll, never a drag. */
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
    fun settingsShowsInstalledBuildIdentity() {
        val ctx = instrumentation.targetContext
        resetAndLaunch()
        openSidebar()
        awaitObject("site controls") { device.findObject(By.desc("サイト設定")) }.click()
        // 小さい画面では「全体」の欄がシートの下に隠れるため、見えるまで送る。
        awaitObject("site sheet list") {
            device.findObject(By.clazz(android.widget.ScrollView::class.java).hasDescendant(By.text("このサイト")))
        }.scrollUntil(androidx.test.uiautomator.Direction.DOWN, Until.hasObject(By.desc("すべての設定")))
        // シートはせり上がって表示されるため、動いている途中の位置をタップしない。
        var lastGear: Rect? = null
        awaitCondition("detailed settings button settled", pollMs = 500) {
            val bounds = device.findObject(By.desc("すべての設定"))?.visibleBounds
            val settled = bounds != null && !bounds.isEmpty && bounds == lastGear
            lastGear = bounds
            settled
        }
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

    @Test
    fun dragAtEdges_scrollsBothWaysAndDropsOnGrid() {
        val activity = launchOfflineSidebarFixture(extraTabs = 30)
        val before = awaitState("long list") { unpinnedUrls(it).size > 30 }
        val grid = awaitObject("Gemini tile") { device.findObject(By.desc("Gemini")) }.visibleBounds
        // 小さい画面ではタブ行が下端の自動スクロール域にしか見えないため、グリッドの分だけ先に送る。
        instrumentation.runOnMainSync { activity.tabRecycler.scrollBy(0, activity.favBox.height) }
        instrumentation.waitForIdleSync()
        val src = rowCenter(1)
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Int, y: Int) = inject(action, x.toFloat(), y.toFloat(), down)
        fun holdAtEdge(direction: Int) {
            // 一覧の高さは表示直後に変わることがあるため、その時点の端を測り直して指を置き続ける。
            // 急な移動の直後は Android が先読みした座標を届け、同じ座標を送る間は戻らないので 1px 揺らす。
            var jitter = 0
            awaitCondition("drag reaches edge $direction") {
                var reached = false
                val list = Rect()
                instrumentation.runOnMainSync {
                    assertTrue(activity.tabRecycler.getGlobalVisibleRect(list))
                    reached = activity.dragInProgress && !activity.tabRecycler.canScrollVertically(direction) &&
                        activity.tabRecycler.canScrollVertically(-direction)
                }
                if (!reached) {
                    jitter = 1 - jitter
                    val edge = if (direction > 0) list.bottom - 5 else list.top + 5
                    send(MotionEvent.ACTION_MOVE, src.x, edge - direction * jitter)
                }
                reached
            }
        }
        send(MotionEvent.ACTION_DOWN, src.x, src.y)
        try {
            SystemClock.sleep(900)
            send(MotionEvent.ACTION_MOVE, src.x, src.y + rowHPx / 3)
            holdAtEdge(1)
            holdAtEdge(-1)
            send(MotionEvent.ACTION_MOVE, grid.centerX(), grid.centerY())
        } finally {
            send(MotionEvent.ACTION_UP, grid.centerX(), grid.centerY())
        }
        val after = awaitState("Moon moved to grid") { URL_MOON in favoriteUrls(it) }
        assertEquals(unpinnedUrls(before) - URL_MOON, unpinnedUrls(after))
        assertEquals(1, favoriteUrls(after).count { it == URL_MOON })
    }

    @Test
    fun dragFromTopEdge_waitsForMoveTowardEdge_andScrollsOutsideList() {
        val activity = launchOfflineSidebarFixture(extraTabs = 30)
        awaitState("long list") { unpinnedUrls(it).size > 30 }
        instrumentation.runOnMainSync { activity.tabRecycler.scrollBy(0, activity.favBox.height + rowHPx * 10) }
        instrumentation.waitForIdleSync()
        val list = Rect()
        var start = 0
        fun offset(): Int {
            var value = 0
            instrumentation.runOnMainSync { value = activity.tabRecycler.computeVerticalScrollOffset() }
            return value
        }
        instrumentation.runOnMainSync {
            assertTrue(activity.tabRecycler.getGlobalVisibleRect(list))
            start = activity.tabRecycler.computeVerticalScrollOffset()
        }
        val density = activity.resources.displayMetrics.density
        val x = list.centerX()
        val pressY = list.top + (16 * density).toInt()
        val insideY = list.top + (48 * density).toInt()
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Int) = inject(action, x.toFloat(), y.toFloat(), down)
        send(MotionEvent.ACTION_DOWN, pressY)
        try {
            SystemClock.sleep(900)
            send(MotionEvent.ACTION_MOVE, insideY)
            SystemClock.sleep(700)
            var dragging = false
            instrumentation.runOnMainSync { dragging = activity.dragInProgress }
            assertTrue("row lifted", dragging)
            assertEquals("moving away from the edge must not scroll", start, offset())
            var jitter = 0
            awaitCondition("list scrolls to the top while the pointer is above it") {
                jitter = 1 - jitter
                send(MotionEvent.ACTION_MOVE, list.top - 10 - jitter)
                offset() == 0
            }
        } finally {
            send(MotionEvent.ACTION_CANCEL, insideY)
        }
    }

    @Test
    fun quickVerticalSwipe_onTabRows_scrollsWithoutReordering() {
        val activity = launchOfflineSidebarFixture(extraTabs = 30)
        val address = Rect()
        fun visible(view: android.view.View) = view.isAttachedToWindow && view.getGlobalVisibleRect(Rect())
        instrumentation.runOnMainSync {
            assertTrue(activity.addressPillText.getGlobalVisibleRect(address))
            assertTrue(visible(activity.favBox))
            assertTrue(visible(activity.pinnedBox))
        }
        val before = awaitState("long list") { unpinnedUrls(it).size > 30 }
        val order = tabsOf(before).map { it.getLong("id") }
        awaitCondition("first row visible") { findSidebarText("github orion") != null }

        // グリッドも一緒に流れるため、最初の行を画面外へ出すには一覧全体の高さを使う。
        val list = tabRecycler().visibleBounds
        pressMoveDrag(list.centerX(), list.bottom - rowHPx / 2, list.centerX(), list.top + rowHPx / 2)

        awaitCondition("list scrolled past the first row") { findSidebarText("github orion") == null }
        awaitCondition("only the address stays fixed") {
            var scrolled = false
            instrumentation.runOnMainSync {
                val after = Rect()
                scrolled = activity.addressPillText.getGlobalVisibleRect(after) && after == address &&
                    !visible(activity.favBox) && !visible(activity.pinnedBox)
            }
            scrolled
        }
        assertFalse(
            "a quick swipe must not move rows",
            stateBecomes(1_500) { s -> tabsOf(s).map { it.getLong("id") } != order }
        )
    }

    /** 画面内に全体が見えているタブ行を上から返す。 */
    private fun visibleTabRows(activity: MainActivity): List<Pair<TabData, Rect>> {
        val rows = mutableListOf<Pair<TabData, Rect>>()
        instrumentation.runOnMainSync {
            val list = activity.tabRecycler.flowViewport()
            for (i in 0 until activity.tabRecycler.childCount) {
                val child = activity.tabRecycler.getChildAt(i)
                val tab = (activity.tabRecycler.getChildViewHolder(child) as? TabRowHolder)?.tab ?: continue
                val rect = screenRect(child)
                if (list.contains(rect)) rows += tab to rect
            }
        }
        return rows.sortedBy { it.second.top }
    }

    private fun scrollList(activity: MainActivity, dy: () -> Int) {
        instrumentation.runOnMainSync { activity.tabRecycler.scrollBy(0, dy()) }
        instrumentation.waitForIdleSync()
        assertTrue("folder header is off screen", device.findObject(By.text("Reading")) == null)
    }

    private fun folderIdsByTab(state: JSONObject): Map<Long, Long> =
        tabsOf(state).associate { it.getLong("id") to it.optLong("folderId") }

    @Test
    fun folderTabReorder_withHeaderOffscreen_keepsTabInFolder() {
        val activity = launchOfflineSidebarFixture(flowFolder = "Reading", folderTabs = 30)
        val before = awaitState("folder seeded") { s -> folderIdsByTab(s).values.count { it > 0 } == 31 }
        scrollList(activity) { activity.favBox.height + rowHPx * 12 }
        val rows = visibleTabRows(activity)
        val (dragged, from) = rows[rows.size / 2]
        val (target, to) = rows[rows.size / 2 - 1]
        longPressDrag(from.centerX(), from.centerY(), to.centerX(), to.top + to.height() / 4)
        val after = awaitState("rows swapped") { s ->
            val ids = tabsOf(s).map { it.getLong("id") }
            ids.indexOf(dragged.id) < ids.indexOf(target.id)
        }
        assertEquals(folderIdsByTab(before), folderIdsByTab(after))
    }

    @Test
    fun tabDrag_intoFolder_withHeaderOffscreen_joinsFolder() {
        val activity = launchOfflineSidebarFixture(flowFolder = "Reading", folderTabs = 30)
        awaitState("folder seeded") { s -> folderIdsByTab(s).values.count { it > 0 } == 31 }
        scrollList(activity) { 100_000 }
        val rows = visibleTabRows(activity)
        val (dragged, from) = rows.first { it.first.folderId == null }
        val folderRows = rows.filter { it.first.folderId != null }
        val (neighbor, to) = folderRows[folderRows.size - 2]
        val folderId = requireNotNull(neighbor.folderId)
        longPressDrag(from.centerX(), from.centerY(), to.centerX(), to.centerY())
        awaitState("tab joined the folder") { folderIdsByTab(it)[dragged.id] == folderId }
    }

    @Test
    fun folderLongPress_withoutMoving_opensMenu() {
        launchOfflineSidebarFixture(flowFolder = "Reading")
        val header = awaitObject("folder header") { device.findObject(By.text("Reading")) }
        val center = header.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        longPressDrag(center.x, center.y, center.x, center.y)
        awaitObject("folder menu") { device.findObject(By.text("名前と色を変更")) }.click()
        awaitObject("folder editor") { device.findObject(By.text("フォルダを編集")) }
    }

    @Test
    fun tabLongPress_withoutMoving_opensMenuAndCloses() {
        resetAndLaunch()
        openSidebar()
        awaitState("active moon") { activeTabUrl(it) == URL_MOON }
        val before = tabsOf(awaitState("seeded") { true }).size
        val row = rowCenter(1)
        longPressDrag(row.x, row.y, row.x, row.y)
        awaitObject("rename item") { device.findObject(By.text("名前を変更")) }
        awaitObject("close item") { device.findObject(By.text("タブを閉じる")) }.click()
        awaitState("tab closed") { tabsOf(it).size == before - 1 }
    }

    @Test
    fun tileLongPress_withoutMoving_deletesTile() {
        resetAndLaunch()
        openSidebar()
        val gmail = awaitObject("Gmail tile") { device.findObject(By.desc("Gmail")) }
        val center = gmail.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        longPressDrag(center.x, center.y, center.x, center.y)
        awaitObject("delete item") { device.findObject(By.text("タイルを削除")) }.click()
        awaitState("tile deleted") { favoriteUrls(it).size == 3 }
    }

    // ---- 3. Tab dragged onto the favorites grid moves (same as swipe) -------

    @Test
    fun tabDrag_ontoFavoritesGrid_movesTabWithoutCopy() {
        resetAndLaunch()
        openSidebar()

        val before = awaitState("active moon") { activeTabUrl(it) == URL_MOON }
        val moonId = space(before).getLong("activeTabId")

        // The Gmail tile's label sits inside the favorites grid; the
        // dragged row's centre landing there is the drop.
        val gmail = awaitObject("Gmail tile") { device.findObject(By.desc("Gmail")) }
        val target = gmail.visibleBounds.let { Point(it.centerX(), it.centerY()) }

        // Drag the Moon row (list index 1) up onto the grid.
        val src = rowCenter(1)
        longPressDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("favorite moved without copy") { s ->
            URL_MOON in favoriteUrls(s) && URL_MOON !in tabUrls(s)
        }
        assertTrue("動かしたらメニューは閉じる", device.wait(Until.gone(By.text("名前を変更")), 3_000))
        assertEquals(5, favoriteUrls(after).size)
        assertEquals(moonId, after.getLong("activeFavoriteTabId"))
        val favorites = after.getJSONArray("favorites")
        val moved = (0 until favorites.length()).map { favorites.getJSONObject(it) }
            .single { it.getString("url") == URL_MOON }
        assertEquals(moonId, moved.getLong("tabId"))
    }

    // ---- 4. Favorite tile dragged onto the list moves & preserves tabId -----

    @Test
    fun favoriteDrag_ontoList_movesToTab() {
        val activity = launchOfflineSidebarFixture()
        val before = awaitState("seed favorite") { URL_CLAUDE in favoriteUrls(it) }
        val beforeIds = tabsOf(before).map { it.getLong("id") }.toSet()
        val claudeFav = (0 until before.getJSONArray("favorites").length())
            .map { before.getJSONArray("favorites").getJSONObject(it) }
            .single { it.getString("url") == URL_CLAUDE }
        val claudeTabId = claudeFav.getLong("tabId")
        val requests = servePage(activity, claudeTabId, URL_CLAUDE, "Offline Muse")
        val claude = awaitObject("Muse tile") { device.findObject(By.desc("Muse")) }
        val src = claude.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        val rv = flowBounds()
        longPressDrag(src.x, src.y, rv.centerX(), rv.centerY())

        val after = awaitState("favorite moved to a tab") { s ->
            val newTab = tabsOf(s).singleOrNull { it.getLong("id") !in beforeIds }
            URL_CLAUDE !in favoriteUrls(s) && newTab != null &&
                newTab.getLong("id") == claudeTabId &&
                newTab.getLong("id") == space(s).getLong("activeTabId") &&
                newTab.getString("url") == URL_CLAUDE && newTab.getString("title") == "Offline Muse"
        }
        assertTrue("Exact favorite URL requested", requests.get() > 0)
        assertEquals(
            beforeIds,
            tabsOf(after).map { it.getLong("id") }.filter { it != claudeTabId }.toSet()
        )
        assertEquals(3, favoriteUrls(after).size)
        assertEquals(6, tabUrls(after).size)
        // Opening the favorite as a tab closes the sidebar behind it.
        awaitCondition("sidebar closed after the move") { !onScreen(addressField()) }
    }

    // ---- 5. Row swipes reveal the buttons; archive lands in history ---------

    @Test
    fun rowSwipe_unstockMovesBackToFlow() {
        resetAndLaunch()
        openSidebar()
        val before = awaitState("stock") { tabsOf(it).any { row -> row.optBoolean("pinned") } }
        val url = tabsOf(before).single { it.optBoolean("pinned") }.getString("url")
        val center = stockRowCenter()
        val bounds = flowBounds()
        device.swipe(maxOf(bounds.left + 8, center.x - 100), center.y, bounds.right - 8, center.y, 18)
        tapRevealedAction(center, MainActivity.SWIPE_DESC_UNSTOCK)
        val after = awaitState("unstocked") { url in unpinnedUrls(it) }
        assertEquals(tabUrls(before), tabUrls(after))
        assertEquals(activeTabUrl(before), activeTabUrl(after))
    }

    @Test
    fun rowSwipe_gridMovesActiveTabWithoutCopy() {
        resetAndLaunch()
        openSidebar()
        val before = awaitState("active moon") { activeTabUrl(it) == URL_MOON }
        val id = space(before).getLong("activeTabId")
        revealAndTap(unpinnedUrls(before).indexOf(URL_MOON), rightward = true, grid = true)
        val after = awaitState("moved to grid") {
            URL_MOON in favoriteUrls(it) && URL_MOON !in tabUrls(it)
        }
        assertEquals(id, after.getLong("activeFavoriteTabId"))
        val favorites = after.getJSONArray("favorites")
        val moved = (0 until favorites.length()).map { favorites.getJSONObject(it) }
            .single { it.getString("url") == URL_MOON }
        assertEquals(id, moved.getLong("tabId"))
        assertEquals(tabUrls(before) - URL_MOON, tabUrls(after))
        assertEquals(archiveUrls(before), archiveUrls(after))
        assertTrue(activeTabUrl(after) != null)
    }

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
    private fun revealAndTap(rowIndex: Int, rightward: Boolean, grid: Boolean = false) {
        val b = flowBounds()
        val center = Point(b.centerX(), b.top + ((rowIndex + 0.5f) * rowHPx).toInt())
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
        val desc = when {
            grid -> MainActivity.SWIPE_DESC_GRID
            rightward -> MainActivity.SWIPE_DESC_STOCK
            else -> MainActivity.SWIPE_DESC_ARCHIVE
        }
        tapRevealedAction(center, desc)
    }

    private fun tapRevealedAction(center: Point, desc: String) {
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

    private fun servePage(activity: MainActivity, tabId: Long, fixtureUrl: String, fixtureTitle: String) =
        (activity.application as OfflineApplication).serve(tabId, fixtureUrl, fixtureTitle)

    @Test
    fun pillSwipe_opensHistoryPage() = verifyHistory(fromFavorite = false)

    @Test
    fun favoriteVisit_pillSwipeShowsExactRecord() = verifyHistory(fromFavorite = true)

    private fun verifyHistory(fromFavorite: Boolean) {
        val activity = launchOfflineSidebarFixture()
        val fixtureHost = "history-fixture.invalid"
        val fixtureUrl = "https://$fixtureHost/visit"
        val fixtureTitle = "Offline history visit İİx"
        val before = awaitState("offline seed") { true }
        val tabId = if (fromFavorite) before.getJSONArray("favorites").getJSONObject(0).getLong("tabId")
            else space(before).getLong("activeTabId")
        val requests = servePage(activity, tabId, fixtureUrl, fixtureTitle)
        if (fromFavorite) {
            awaitObject("YouTube favorite") { device.findObject(By.desc("YouTube")) }.click()
        } else instrumentation.runOnMainSync {
            activity.openInActiveTab(fixtureUrl)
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
        // 指はアドレス欄の文字の右端を越えて動かす。
        device.swipe(
            pb.left + (pb.width() * 0.15).toInt(), pb.centerY(),
            (device.displayWidth * 0.8).toInt(), pb.centerY(), 25
        )

        awaitObject("history page open") { device.findObject(By.text("履歴").selected(true)) }
        awaitObject("history row for exact visited title") { device.findObject(By.text(fixtureTitle)) }
        awaitObject("history row for exact visited host") { device.findObject(By.text(fixtureHost)) }

        awaitObject("archive option") { device.findObject(By.text("アーカイブ")) }.click()
        awaitObject("archive switch") { device.findObject(By.text("アーカイブ").selected(true)) }
        awaitObject("history option") { device.findObject(By.text("履歴")) }.click()
        awaitObject("returned to history") { device.findObject(By.text(fixtureTitle)) }
        if (!fromFavorite) {
            // 同じタイトルが背面のサイドバーにもあるため、履歴ページ内の行を指定する。
            val bounds = Rect()
            awaitCondition("history swipe target") {
                instrumentation.runOnMainSync {
                    val views = ArrayList<android.view.View>()
                    activity.historyController.page.findViewsWithText(
                        views, fixtureTitle, android.view.View.FIND_VIEWS_WITH_TEXT
                    )
                    bounds.setEmpty()
                    val title = views.firstOrNull() ?: return@runOnMainSync
                    if (title.getGlobalVisibleRect(bounds)) {
                        // 可視範囲はルート基準。UiDevice の画面座標にはウィンドウの位置も含める。
                        val origin = IntArray(2)
                        title.rootView.getLocationOnScreen(origin)
                        bounds.offset(origin[0], origin[1])
                    } else {
                        bounds.setEmpty()
                    }
                }
                !bounds.isEmpty
            }
            // #108: 左スワイプでアーカイブボタン露出し、アーカイブ後も履歴に残って左側アイコンが付く。
            val x = device.displayWidth / 3
            device.swipe(x * 2, bounds.centerY(), x, bounds.centerY(), 18)
            awaitObject("archive action") { device.findObject(By.desc("アーカイブ")) }.click()
            awaitObject("archived badge on history row") { device.findObject(By.desc("アーカイブ済み")) }
            awaitObject("history kept after archive") { device.findObject(By.text(fixtureTitle)) }
            // #141: 右スワイプで削除ボタンを出して削除し、Undo で復元する。
            device.swipe(x, bounds.centerY(), x * 2, bounds.centerY(), 18)
            awaitObject("delete history button") { device.findObject(By.desc("履歴を削除")) }.click()
            awaitObject("undo removal") { device.findObject(By.text("元に戻す")) }.click()
            awaitObject("restored history") { device.findObject(By.text(fixtureTitle)) }
        }
        val search = awaitObject("history search") { device.findObject(By.clazz("android.widget.EditText")) }
        search.text = "no-match-98765"
        awaitObject("empty search") { device.findObject(By.text("一致する項目がありません")) }
        search.text = "x"
        awaitObject("matching Unicode title") { device.findObject(By.text(fixtureTitle)) }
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
        val src = gemini.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        val target = stockRowCenter()
        longPressDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("gemini stocked, tile consumed") { s ->
            URL_GEMINI !in favoriteUrls(s) &&
                tabsOf(s).any {
                    it.getString("url") == URL_GEMINI && it.optBoolean("pinned", false)
                }
        }
        assertEquals(3, favoriteUrls(after).size)
        assertEquals(6, tabUrls(after).size)
    }

    // ---- 9. Stocked row dragged onto the grid moves (same as swipe) ---------

    @Test
    fun stockDrag_ontoGrid_movesStockWithoutCopy() {
        resetAndLaunch()
        openSidebar()

        val before = awaitState("seed stock") { tabsOf(it).any { row -> row.optBoolean("pinned") } }
        val archId = tabsOf(before).single { it.getString("url") == URL_ARCH }.getLong("id")

        val src = stockRowCenter()
        val gmail = awaitObject("Gmail tile") { device.findObject(By.desc("Gmail")) }
        val target = Point(src.x, gmail.visibleBounds.centerY())
        longPressDrag(src.x, src.y, target.x, target.y)

        val after = awaitState("stock moved to tile without copy") { s ->
            URL_ARCH in favoriteUrls(s) && URL_ARCH !in tabUrls(s)
        }
        assertEquals(5, favoriteUrls(after).size)
        assertEquals(4, tabUrls(after).size)
        val moved = (0 until after.getJSONArray("favorites").length())
            .map { after.getJSONArray("favorites").getJSONObject(it) }
            .single { it.getString("url") == URL_ARCH }
        assertEquals(archId, moved.getLong("tabId"))
    }

    // ---- 10. Favorite tile dragged onto another tile reorders the grid ------

    @Test
    fun favDrag_reordersGrid() {
        resetAndLaunch()
        openSidebar()

        val yt = awaitObject("YouTube tile") { device.findObject(By.desc("YouTube")) }
        val muse = awaitObject("Muse tile") { device.findObject(By.desc("Muse")) }
        val src = yt.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        val dst = muse.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        longPressDrag(src.x, src.y, dst.x, dst.y)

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

        val archObj = awaitObject("arch stocked row") { findSidebarText("tndd/arch") }
        val moonObj = awaitObject("moon stocked row") { findSidebarText("Moon") }
        val archPt = archObj.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        val moonPt = moonObj.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        // Drag the top stocked row down past the second row.
        val topPt = if (archPt.y < moonPt.y) archPt else moonPt
        val botPt = if (archPt.y < moonPt.y) moonPt else archPt
        val expectedOrder = if (archPt.y < moonPt.y) {
            listOf(URL_MOON, URL_ARCH)
        } else {
            listOf(URL_ARCH, URL_MOON)
        }
        longPressDrag(topPt.x, topPt.y, botPt.x, botPt.y + (rowHPx * 0.35f).toInt())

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
        return device.findObjects(By.clazz("android.widget.TextView").textContains(substring)).firstOrNull { obj ->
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
        longPressDrag(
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
        val googlePt = googleObj.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        val dropTopY = moonBefore.top + 4

        val downTime = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, googlePt.x.toFloat(), googlePt.y.toFloat(), downTime)
        SystemClock.sleep(900)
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
        longPressDrag(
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
        awaitCondition("Moon settled at top of Work", pollMs = 250) {
            val mb = findSidebarText("Moon")?.visibleBounds
            val gb = findSidebarText("google -")?.visibleBounds
            if (mb == null || mb.isEmpty || gb == null || gb.isEmpty) {
                lastMoonBounds = null
                return@awaitCondition false
            }
            val ordered = mb.top < gb.top
            val stable = ordered && lastMoonBounds == mb
            lastMoonBounds = mb
            stable
        }
        val moonToPull = awaitObject("Moon to pull out") { findSidebarText("Moon") }.visibleBounds
        val rv = flowBounds()
        val dropY = (rv.bottom - rowHPx).coerceAtLeast(rv.top + rowHPx / 2)
        longPressDrag(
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
        longPressDrag(moonSrc.x, moonSrc.y, alphaHeader.centerX(), alphaHeader.centerY())
        awaitState("Moon in Alpha") { s ->
            tabsOf(s).any { it.getString("url") == URL_MOON && !it.isNull("folderId") && it.getLong("folderId") == alphaId }
        }

        // Drag Alpha downward past Beta to reorder Stock folders [Alpha, Beta] -> [Beta, Alpha].
        val alphaBounds = awaitObject("Alpha header for reorder") { device.findObject(By.text("Alpha")) }.visibleBounds
        val betaBounds = awaitObject("Beta header for reorder") { device.findObject(By.text("Beta")) }.visibleBounds
        longPressDrag(
            alphaBounds.centerX(), alphaBounds.centerY(),
            betaBounds.centerX(), betaBounds.centerY() + (rowHPx * 0.2f).toInt()
        )
        awaitState("Stock folders reordered to [Beta, Alpha]") { s ->
            foldersOf(s).filter { it.optBoolean("pinned", false) }.map { it.getString("name") } == listOf("Beta", "Alpha")
        }

        // Drag Alpha down into Flow section; both Alpha and its child Moon become unpinned.
        val alphaNow = awaitObject("Alpha header for Flow move") { device.findObject(By.text("Alpha")) }.visibleBounds
        val rv = flowBounds()
        longPressDrag(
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

    // ---- 14. 空のストックへのドラッグ移動 (#127) ------------------------------
    // 空のストックは高さがないので、ドラッグ中だけ区切り線の上に受け皿が出る。
    // 離す位置はスペース見出しの高さ(区切り線より上)。

    @Test
    fun emptyStock_tabDrag_showsTray_and_stocksTab() {
        launchOfflineSidebarFixture(emptyStock = true)
        val target = stockTrayPoint()
        val src = rowCenter(1)
        val moonUrl = unpinnedUrls(awaitState("flow rows") { true })[1]

        dragToStockTray(src, target)

        val after = awaitState("tab stocked") { s ->
            tabsOf(s).any { it.getString("url") == moonUrl && it.optBoolean("pinned", false) }
        }
        assertEquals(1, tabsOf(after).count { it.optBoolean("pinned", false) })
        assertTrayGone()
    }

    @Test
    fun emptyStock_folderDrag_showsTray_and_stocksFolder() {
        launchOfflineSidebarFixture(emptyStock = true, flowFolder = "Work")
        // 閉じたストックへ落としても、移した先が見えるように開くことまで確認する。
        collapseStock()
        val target = stockTrayPoint()
        val header = awaitObject("flow folder header") { device.findObject(By.text("Work")) }.visibleBounds

        dragToStockTray(Point(header.centerX(), header.centerY()), target)

        awaitState("folder and child stocked") { s ->
            foldersOf(s).single().optBoolean("pinned", false) &&
                tabsOf(s).single { it.getString("url") == URL_MOON }.optBoolean("pinned", false)
        }
        assertTrayGone()
        awaitObject("Stock expanded again") { device.findObject(By.desc("ストックを閉じる")) }
        awaitObject("stocked folder visible") { device.findObject(By.text("Work")) }
    }

    @Test
    fun emptyStock_tileDrag_showsTray_and_stocksTile() {
        launchOfflineSidebarFixture(emptyStock = true)
        val target = stockTrayPoint()
        val gemini = awaitObject("Gemini tile") { device.findObject(By.desc("Gemini")) }.visibleBounds

        dragToStockTray(Point(gemini.centerX(), gemini.centerY()), target)

        awaitState("tile stocked") { s ->
            URL_GEMINI !in favoriteUrls(s) &&
                tabsOf(s).any { it.getString("url") == URL_GEMINI && it.optBoolean("pinned", false) }
        }
        assertTrayGone()
    }

    // 閉じたストックには落とす先の行がないので、項目があっても受け皿を出す。
    @Test
    fun collapsedStock_tabDrag_showsTray_and_appendsToStock() {
        launchOfflineSidebarFixture()
        collapseStock()
        val target = stockTrayPoint()
        val before = awaitState("flow rows") { true }
        val stocked = tabsOf(before).filter { it.optBoolean("pinned", false) }.map { it.getString("url") }
        val movedUrl = unpinnedUrls(before)[1]

        dragToStockTray(rowCenter(1), target)

        val expected = stocked + movedUrl
        awaitState("tab appended to collapsed Stock") { s ->
            tabsOf(s).filter { it.optBoolean("pinned", false) }.map { it.getString("url") } == expected
        }
        assertTrayGone()
        awaitObject("Stock expanded again") { device.findObject(By.desc("ストックを閉じる")) }
    }

    private fun collapseStock() {
        awaitObject("collapse Stock") { device.findObject(By.desc("ストックを閉じる")) }.click()
        awaitObject("Stock collapsed") { device.findObject(By.desc("ストックを開く")) }
    }

    /** 見出し行の高さ。スペースメニューのボタンが同じ行にある。 */
    private fun stockTrayPoint(): Point {
        val menu = awaitObject("space menu") { device.findObject(By.desc("スペースメニュー")) }.visibleBounds
        assertFalse("tray must be hidden before the drag", device.hasObject(By.text(STOCK_TRAY_TEXT)))
        return Point(flowBounds().centerX(), menu.centerY())
    }

    /** 受け皿の上で指を止め、表示を確認してから離す。 */
    private fun dragToStockTray(src: Point, dst: Point) {
        val downTime = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, src.x.toFloat(), src.y.toFloat(), downTime)
        SystemClock.sleep(900)
        val steps = 28
        for (i in 1..steps) {
            inject(
                MotionEvent.ACTION_MOVE,
                src.x + (dst.x - src.x) * i / steps.toFloat(),
                src.y + (dst.y - src.y) * i / steps.toFloat(),
                downTime
            )
            SystemClock.sleep(20)
        }
        val shown = device.wait(Until.hasObject(By.text(STOCK_TRAY_TEXT)), 5_000)
        inject(MotionEvent.ACTION_UP, dst.x.toFloat(), dst.y.toFloat(), downTime)
        assertTrue("tray visible while dragging over empty Stock", shown)
    }

    private fun assertTrayGone() {
        assertTrue(
            "tray hides after the drop",
            device.wait(Until.gone(By.text(STOCK_TRAY_TEXT)), 5_000)
        )
    }

    private fun launchOfflineSidebarFixture(
        emptyStock: Boolean = false,
        flowFolder: String? = null,
        extraTabs: Int = 0,
        folderTabs: Int = 0
    ): MainActivity {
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
        if (emptyStock) {
            placeholder.pinned = false
            placeholder.pinnedUrl = null
            placeholder.pinnedTitle = null
        }
        if (flowFolder != null) {
            val folder = FolderData(seed.newId(), flowFolder, pinned = false)
            space.folders += folder
            space.tabs.single { it.url == URL_MOON }.folderId = folder.id
            repeat(folderTabs) {
                space.tabs += TabData(seed.newId(), "about:blank", "Child ${it + 1}").apply { folderId = folder.id }
            }
        }
        repeat(extraTabs) { space.tabs += TabData(seed.newId(), "about:blank", "Extra ${it + 1}") }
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
}
