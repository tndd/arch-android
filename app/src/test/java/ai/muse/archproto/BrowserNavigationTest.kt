package ai.muse.archproto

import org.junit.Assert.*
import org.junit.Test

class BrowserNavigationTest {
    private val state = BrowserState.seedForTest()
    private val first = state.currentSpace()
    private val favorite = state.favorites.first()

    @Test fun deletingCurrentSpaceWhileViewingFavoriteSelectsVisibleTab() {
        val next = state.createSpace("Next", 0)
        state.selectFavorite(favorite)
        assertNull(state.deleteCurrentSpace(next))
        assertSame(favorite, state.activeFavorite())
        val visible = state.deleteCurrentSpace(first)!!
        assertSame(next, state.currentSpace())
        assertSame(next.tabs.single(), visible)
        assertEquals(visible.id, state.activeDisplayTabId())
        assertNull(state.activeFavorite())
        assertNull(state.deleteCurrentSpace(next))
        assertNull(state.selectSpace(first))
        assertFalse(state.selectTab(first, first.tabs.first()))
        assertEquals(visible.id, BrowserState.fromJson(state.toJson())!!.activeDisplayTabId())
    }

    @Test fun switchingToEmptySpaceRepairsSelectionAndDoesNotLeakFavorite() {
        val empty = SpaceData(state.newId(), "Empty", 0)
        state.spaces += empty
        state.selectFavorite(favorite)
        val tab = state.selectSpace(empty)!!
        assertSame(tab, empty.tabs.single())
        assertEquals(tab.id, empty.activeTabId)
        assertEquals(tab.id, state.activeDisplayTabId())
        assertFalse(state.selectTab(empty, first.tabs.first()))
        assertSame(tab, state.selectSpace(empty))
    }

    @Test fun backgroundTabDoesNotStealFavoriteAndForegroundUsesFolder() {
        val active = first.activeTab()!!
        state.selectFavorite(favorite)
        val background = state.openTab("https://example.org", "Example", background = true)
        assertSame(background, first.tabs[first.tabs.indexOf(active) + 1])
        assertEquals(active.id, first.activeTabId)
        assertSame(favorite, state.activeFavorite())
        val folder = FolderData(state.newId(), "Read", expanded = false)
        first.folders += folder
        val foreground = state.openTab(folderId = folder.id)
        assertTrue(folder.expanded)
        assertTrue(foreground.pinned)
        assertEquals(folder.id, foreground.folderId)
        assertEquals(foreground.id, state.activeDisplayTabId())
        assertNull(state.openTab(folderId = -42L).folderId)
    }

    @Test fun folderOfTabIsFoundOnlyForTabsInsideFolder() {
        val folder = FolderData(state.newId(), "Read")
        first.folders += folder
        val inside = state.openTab("https://example.org", "Example", folder.id)
        assertSame(folder, state.folderOfTab(inside.id))
        assertNull(state.folderOfTab(first.tabs.first().id))
        assertNull(state.folderOfTab(favorite.tabId))
        first.folders -= folder
        assertNull(state.folderOfTab(inside.id))
    }

    @Test fun removingSelectedFavoriteRevealsSpaceAndRejectsStaleSelection() {
        state.selectFavorite(favorite)
        assertFalse(state.addFavorite("Duplicate", favorite.url))
        assertEquals(listOf(favorite), state.removeMatchingFavorites(favorite.url))
        assertFalse(state.selectFavorite(favorite))
        assertEquals(first.activeTabId, state.activeDisplayTabId())
    }
}
