package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 即時保存と読み込みはメインスレッドの仕組みを使わないので、端末なしで確かめられる。 */
class StateStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val compact get() = File(folder.root, "arch-state.json")
    private val full get() = File(folder.root, "arch-history.json")

    @Test fun corruptStateFile_keepsSeparateHistory() {
        compact.writeText("{broken")
        full.writeText("""[{"title":"残る","url":"https://example.invalid/","time":1}]""")
        val loaded = StateStore(folder.root).load(seedForTest = false)
        assertEquals(listOf("https://example.invalid/"), loaded.history.map { it.url })
        assertTrue(File(folder.root, "arch-state.corrupt.json").exists())
    }

    @Test fun unchangedHistory_isNotRewritten_butReplacedStateIs() {
        val store = StateStore(folder.root)
        val state = BrowserState.defaults()
        state.addHistory("A", "https://example.invalid/a", 1L)
        store.save(state, immediate = true)
        full.writeText("[]")
        store.save(state, immediate = true)
        assertEquals("変更がなければ書かない", "[]", full.readText())
        state.addHistory("B", "https://example.invalid/b", 2L)
        store.save(state, immediate = true)
        assertTrue(full.readText().contains("example.invalid"))
        assertEquals(2, org.json.JSONArray(full.readText()).length())
        // 復元した状態は、世代番号が同じでも別の履歴を持つ。
        val restored = BrowserState.defaults()
        repeat(state.historyVersion.toInt()) { restored.addHistory("C", "https://example.invalid/c", 3L) }
        assertEquals(state.historyVersion, restored.historyVersion)
        store.save(restored, immediate = true)
        assertEquals("C", org.json.JSONArray(full.readText()).getJSONObject(0).getString("title"))
        store.flushAndShutdown(null)
    }

    @Test fun interruptedHistoryClear_doesNotRestoreCompactCopy() {
        val store = StateStore(folder.root)
        val state = BrowserState.defaults()
        state.addHistory("Visit", "https://example.invalid/visit", 42L)
        store.save(state, immediate = true)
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
        store.flushAndShutdown(null)
    }
}
