package ai.muse.archproto

import org.junit.Assert.*
import org.junit.Test

class HistoryMutationTest {
    @Test fun undoAfterNavigationPreservesOrderAndVersion() {
        val state = BrowserState.defaults()
        state.addHistory("Old", "https://example.org/1", 1)
        val removed = state.removeHistoryEntries { it.time == 1L }
        assertEquals(2L, state.historyVersion)
        state.addHistory("New", "https://example.org/2", 2)
        state.restoreHistoryEntries(removed)
        assertEquals(listOf(2L, 1L), state.history.map { it.time })
        assertEquals(4L, state.historyVersion)
        state.restoreHistoryEntries(state.removeHistoryEntries { false })
        assertEquals(4L, state.historyVersion)
    }

    @Test fun undoAtCapacityDropsOldestVisit() {
        val state = BrowserState.defaults()
        repeat(MAX_HISTORY_ENTRIES) { state.addHistory("Page", "https://example.org/$it", it.toLong()) }
        val removed = state.removeHistoryEntries { true }
        state.addHistory("New", "https://example.org/new", MAX_HISTORY_ENTRIES.toLong())
        state.restoreHistoryEntries(removed)
        assertEquals(MAX_HISTORY_ENTRIES, state.history.size)
        assertEquals(1L, state.history.last().time)
        assertEquals(MAX_HISTORY_ENTRIES.toLong(), state.history.first().time)
    }
}
