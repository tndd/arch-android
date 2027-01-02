package ai.muse.archproto

import org.junit.Assert.*
import org.junit.Test

class SidebarOrderingTest {
    private val state = BrowserState.seedForTest()
    private val space = state.currentSpace()

    @Test fun staleDragCannotResurrectOrDuplicateTabs() {
        val (pinned, removed, active, visible, hidden) = space.tabs
        space.tabs.remove(removed)
        val snapshot = listOf(removed, pinned, visible, visible, active)
        assertTrue(space.moveTab(active, false, null, 1, snapshot))
        assertEquals(listOf(pinned, visible, active, hidden), space.tabs)
        assertFalse(space.moveTab(removed, true, null, 0))
        assertFalse(space.moveTab(active, false, null, 1, snapshot))
        assertEquals(active.id, state.activeDisplayTabId())
    }

    @Test fun dragInMiddlePreservesOffscreenOrder() {
        val rows = List(10) { TabData(state.newId(), "about:blank", "Row $it") }
        space.tabs.clear()
        space.tabs.addAll(rows)
        assertTrue(space.moveTab(rows[4], false, null, 2, rows.subList(3, 6)))
        assertEquals(rows.take(4) + rows[5] + rows[4] + rows.drop(6), space.tabs)
        assertTrue(space.moveTab(rows[9], false, null, 1, rows.subList(1, 4)))
        assertEquals(rows.take(2) + rows[9] + rows.subList(2, 4), space.tabs.take(5))
        assertEquals(rows.subList(6, 9), space.tabs.takeLast(3))
    }

    @Test fun folderMovesKeepChildrenAndSelection() {
        val folder = FolderData(state.newId(), "Read")
        val hidden = FolderData(state.newId(), "Other", pinned = false)
        space.folders.addAll(listOf(folder, hidden))
        val active = space.activeTab()!!
        val ids = state.allValidTabIds()
        assertTrue(space.moveTab(active, true, folder, 0))
        assertEquals(active.url, active.pinnedUrl)
        assertTrue(space.moveFolder(folder, false, 0, listOf(FolderData(900, "gone"))))
        assertEquals(listOf(folder, hidden), space.folders)
        assertFalse(active.pinned)
        assertNull(active.pinnedUrl)
        assertEquals(folder.id, active.folderId)
        assertFalse(space.moveTab(active, true, folder, 0))
        assertTrue(space.moveTab(active, false, null, Int.MAX_VALUE))
        assertSame(active, space.tabs.last())
        assertNull(active.folderId)
        assertEquals(ids, state.allValidTabIds())
        assertEquals(active.id, state.activeDisplayTabId())
    }

    @Test fun favoriteReorderAndFlowInsertionRetainIdentity() {
        val fav = state.favorites.first()
        state.activeFavoriteTabId = fav.tabId
        val ids = state.allValidTabIds()
        assertTrue(state.reorderFavorite(fav, 500))
        assertSame(fav, state.favorites.last())
        assertNull(state.moveFavoriteToTab(fav, folderId = 9999L))
        assertSame(fav, state.activeFavorite())
        val result = state.moveFavoriteToTab(fav, insertIndex = 1)!!
        assertSame(result.tab, space.tabs.filterNot { it.pinned }[1])
        assertTrue(result.shouldDisplayTab)
        assertEquals(fav.tabId, state.activeDisplayTabId())
        assertEquals(ids, state.allValidTabIds())
    }

    @Test fun existingPageBecomesPinnedWithoutDuplicate() {
        val fav = state.favorites.first()
        val active = space.activeTab()!!
        active.url = fav.url
        val result = state.moveFavoriteToTab(fav, pinned = true, insertIndex = 0)!!
        assertSame(active, space.tabs.first())
        assertEquals(1, space.tabs.count { it === active })
        assertEquals(fav.tabId, result.obsoleteWebViewTabId)
        assertEquals(active.url, active.pinnedUrl)
    }
}
