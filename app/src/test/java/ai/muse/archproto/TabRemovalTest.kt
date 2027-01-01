package ai.muse.archproto

import org.junit.Assert.*
import org.junit.Test

class TabRemovalTest {
    @Test
    fun backgroundTabNeverViewed_isStillAutoClosed() {
        val state = BrowserState.defaults()
        val before = System.currentTimeMillis()
        val tab = state.openTab("https://example.invalid/", "x", background = true)
        assertTrue(tab.lastActiveTime >= before)
        val removed = state.currentSpace().removeBackgroundTabs(before = tab.lastActiveTime + 1)
        assertEquals(listOf(tab), removed.map { it.value })
    }

    @Test fun autoCloseProtectsActivePinnedAndUnknownTime() {
        val state = BrowserState.seedForTest()
        val space = state.currentSpace()
        val (pinned, stale, active, unknown, recent) = space.tabs
        listOf(pinned, stale, active).forEach { it.lastActiveTime = 10L }
        recent.lastActiveTime = 20L
        assertEquals(listOf(stale), space.removeBackgroundTabs(20L).map { it.value })
        assertEquals(listOf(pinned, active, unknown, recent), space.tabs)
        assertSame(active, space.activeTab())
    }

    @Test fun bulkUndoPreservesOrderAndRepairsDeletedFolder() {
        val state = BrowserState.seedForTest()
        val space = state.currentSpace()
        val original = space.tabs.toList()
        val folder = state.createFolder("Flow", 0, false)
        original[1].folderId = folder.id
        val removed = space.removeBackgroundTabs()
        assertEquals(listOf(original[0], original[2]), space.tabs)
        space.deleteFolder(folder)
        repeat(2) { state.restoreTabs(space, removed) }
        assertEquals(original, space.tabs)
        assertNull(original[1].folderId)
        assertSame(original[2], space.activeTab())
    }

    @Test fun undoDoesNotDiscardPinnedFallbackOrStealFavorite() {
        val state = BrowserState.defaults()
        val space = state.currentSpace()
        val tab = space.tabs.single()
        val removed = state.removeTabFromSpace(space, tab)!!
        val fallback = removed.fallbackNewTab!!
        space.togglePin(fallback)
        val favorite = state.favorites.first()
        state.selectFavorite(favorite)
        val result = state.restoreTabToSpace(space, tab, removed)!!
        assertFalse(result.shouldDisplay)
        assertNull(result.discardedTabId)
        assertSame(favorite, state.activeFavorite())
        assertEquals(listOf(tab, fallback), space.tabs)
        assertNull(state.restoreTabToSpace(space, tab, removed))
    }

    @Test fun undoReturnsOnlyRemovedPlaceholderForWebViewCleanup() {
        val state = BrowserState.defaults()
        val space = state.currentSpace()
        val tab = space.tabs.single()
        val removed = state.removeTabFromSpace(space, tab)!!
        val result = state.restoreTabToSpace(space, tab, removed)!!
        assertTrue(result.shouldDisplay)
        assertEquals(removed.fallbackNewTab!!.id, result.discardedTabId)
        assertSame(tab, space.tabs.single())
    }
}
