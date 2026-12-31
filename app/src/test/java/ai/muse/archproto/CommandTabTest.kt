package ai.muse.archproto

import org.junit.Assert.*
import org.junit.Test

class CommandTabTest {
    @Test fun leavingOnlyBlankForAnotherSpaceKeepsItSelectable() {
        val state = BrowserState.defaults()
        val source = state.currentSpace()
        val blank = source.tabs.single()
        val target = TabData(state.newId(), "https://example.org", "Target")
        state.spaces += SpaceData(state.newId(), "Other", 0, mutableListOf(target), activeTabId = target.id)
        assertNull(state.discardCommandBlank(target.id))
        assertSame(blank, source.tabs.single())
        assertEquals(blank.id, source.activeTabId)
    }

    @Test fun leavingTemporaryBlankRepairsSelectionBeforeSwitch() {
        val state = BrowserState.defaults()
        val source = state.currentSpace()
        val page = source.tabs.single().apply { url = "https://example.org" }
        val blank = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
        source.tabs += blank
        source.activeTabId = blank.id
        assertNull(state.discardCommandBlank(blank.id))
        assertEquals(blank.id, state.discardCommandBlank(state.favorites.first().tabId))
        assertEquals(page.id, source.activeTabId)
        assertSame(page, source.tabs.single())
    }

    @Test fun preservesPinnedAndHiddenBlanks() {
        val state = BrowserState.defaults()
        val source = state.currentSpace()
        val blank = source.tabs.single()
        val page = TabData(state.newId(), "https://example.org", "Page")
        source.tabs += page
        blank.pinned = true
        assertNull(state.discardCommandBlank(page.id))
        blank.pinned = false
        state.activeFavoriteTabId = state.favorites.first().tabId
        assertNull(state.discardCommandBlank(page.id))
        assertEquals(2, source.tabs.size)
    }

    @Test fun repairsStaleSelectionOnLoad() {
        val state = BrowserState.defaults()
        state.currentSpace().activeTabId = 999999L
        val loaded = BrowserState.fromJson(state.toJson())!!.currentSpace()
        assertEquals(loaded.tabs.first().id, loaded.activeTabId)
    }
}
