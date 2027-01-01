package ai.muse.archproto

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class StateRestoreTest {
    @Before fun resetState() = resetAppState()

    @Test
    fun interruptedHistoryClear_doesNotRestoreCompactCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "history-clear").apply { mkdirs() }
        val store = StateStore(dir)
        try {
            val state = BrowserState.defaults()
            state.addHistory("Visit", "https://example.invalid/visit", 42L)
            store.save(state, immediate = true)
            val compact = File(dir, "arch-state.json")
            val full = File(dir, "arch-history.json")
            val oldCompact = compact.readText()
            val oldFull = full.readText()
            state.clearHistory()
            store.save(state, immediate = true)
            val emptyCompact = compact.readText()

            // 全履歴の更新直後、メインファイルの置換前にプロセスが終了した状態。
            compact.writeText(oldCompact)
            assertTrue(store.load(false).history.isEmpty())
            full.writeText("broken")
            assertEquals(42L, store.load(false).history.single().time)
            compact.writeText(emptyCompact)
            full.writeText(oldFull)
            assertTrue(store.load(false).history.isEmpty())
        } finally {
            store.flushAndShutdown(null)
            dir.deleteRecursively()
        }
    }

    @Test
    fun activityRestart_restoresSavedStateFromPrivateFile() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.filesDir, "arch-state.json")
        assertFalse("保存状態が無いところから始める", file.exists())
        fun launch() = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            )
        ) as MainActivity

        val first = launch()
        instrumentation.runOnMainSync {
            val state = first.state
            state.startupNewTabMinutes = -1
            state.autoCloseHours = 0
            state.spaces.clear()
            state.spaces += SpaceData(41, "Work", -65536,
                tabs = mutableListOf(
                    TabData(33, "https://example.invalid/a", "A", pinned = true, folderId = 61),
                    TabData(21, "https://example.invalid/b?x=2", "B")
                ),
                folders = mutableListOf(FolderData(61, "Later", expanded = false)), activeTabId = 21)
            state.spaces += SpaceData(15, "Home", -16711936,
                tabs = mutableListOf(
                    TabData(51, "https://example.invalid/c", "C"),
                    TabData(44, NEW_TAB_URL, NEW_TAB_TITLE)
                ), activeTabId = 44)
            state.currentSpaceId = 15
            state.favorites.clear()
            state.favorites += FavoriteData("Docs", "https://example.invalid/docs", 82)
            state.addHistory("Visit", "https://example.invalid/visit", 1700000000001L)
            state.addArchive("Old", "https://example.invalid/old", 1700000000002L)
            first.saveState()
        }
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline &&
            (!file.exists() || JSONObject(file.readText()).optLong("currentSpaceId") != 15L)
        ) SystemClock.sleep(50)
        assertEquals(15L, JSONObject(file.readText()).getLong("currentSpaceId"))
        instrumentation.runOnMainSync { first.finish() }
        val finishDeadline = SystemClock.uptimeMillis() + 10000
        var destroyed = false
        while (!destroyed && SystemClock.uptimeMillis() < finishDeadline) {
            instrumentation.runOnMainSync { destroyed = first.isDestroyed }
            if (!destroyed) SystemClock.sleep(50)
        }
        assertTrue("previous Activity destroyed", destroyed)
        assertEquals(2, JSONObject(file.readText()).getJSONArray("spaces").length())
        val next = launch()
        instrumentation.runOnMainSync {
            val state = next.state
            assertNotSame(first.state, state)
            assertEquals(listOf(41L to "Work", 15L to "Home"), state.spaces.map { it.id to it.name })
            assertEquals(15L, state.currentSpaceId)
            assertEquals(listOf(21L, 44L), state.spaces.map { it.activeTabId })
            assertEquals(44L, state.currentSpace().activeTab()?.id)
            assertEquals(listOf(
                listOf(33L to "https://example.invalid/a", 21L to "https://example.invalid/b?x=2"),
                listOf(51L to "https://example.invalid/c", 44L to NEW_TAB_URL)
            ), state.spaces.map { space -> space.tabs.map { it.id to it.url } })
            val work = state.spaces.first()
            assertEquals(61L, work.folders.single().id)
            assertEquals("Later", work.folders.single().name)
            assertFalse(work.folders.single().expanded)
            assertTrue(work.tabs.first().pinned)
            assertEquals(61L, work.tabs.first().folderId)
            assertEquals(Triple(82L, "Docs", "https://example.invalid/docs"),
                state.favorites.single().let { Triple(it.tabId, it.name, it.url) })
            assertEquals(Triple("Visit", "https://example.invalid/visit", 1700000000001L),
                state.history.single().let { Triple(it.title, it.url, it.time) })
            assertEquals(Triple("Old", "https://example.invalid/old", 1700000000002L),
                state.archive.single().let { Triple(it.title, it.url, it.time) })
        }
    }
}
