package ai.muse.archproto

import android.net.Uri
import kotlin.math.abs

// ---- Drop execution for tabs, folders & favorite tiles ---------------------

internal fun MainActivity.endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
    val zone = zoneAt(rawX, rawY)
    val tab = drag.dragTab
    val fav = drag.dragFav
    val folder = drag.dragFolder

    val favTargetIdx = drag.favInsertIdx
    val shelfTargetIdx = drag.shelfInsertIdx
    val flowTargetIdx = drag.flowInsertIdx
    val hoveredFolderId = drag.hoveredFolderId
    val hoveredFolderInsertIdx = drag.hoveredFolderInsertIdx
    val hoveredFolderSnapshot = hoveredFolderId?.let { drag.targetFolderChildTabs[it]?.toList() } ?: emptyList()
    val zoneFolderSnapshot = zone?.folder?.id?.let { drag.targetFolderChildTabs[it]?.toList() } ?: emptyList()
    val hoveredFolderObj = hoveredFolderId?.let { fid ->
        drag.targetFolderBlocks.firstOrNull { it.folder.id == fid }?.folder
    }
    val shelfSnapshot = drag.shelfSlotTabs.toList()
    val flowSnapshot = drag.flowSlotTabs.toList()

    val shelfFolderTargetIdx = drag.shelfFolderInsertIdx
    val flowFolderTargetIdx = drag.flowFolderInsertIdx
    val shelfFolderSnapshot = drag.shelfFolderBlocks.map { it.folder }
    val flowFolderSnapshot = drag.flowFolderBlocks.map { it.folder }

    val moved = abs(rawX - startRawX) > dpF(12) || abs(rawY - startRawY) > dpF(12)
    cleanupDragViews()

    when {
        // 1. Folder drags
        folder != null && shelfFolderTargetIdx != null -> {
            executeFolderSlotDrop(folder, newPinned = true, targetIdx = shelfFolderTargetIdx, sectionFolders = shelfFolderSnapshot)
        }
        folder != null && flowFolderTargetIdx != null -> {
            executeFolderSlotDrop(folder, newPinned = false, targetIdx = flowFolderTargetIdx, sectionFolders = flowFolderSnapshot)
        }
        folder != null && zone != null -> {
            executeFolderFallbackDrop(folder, zone)
        }

        // 2. Tab drags
        tab != null && favTargetIdx != null -> {
            executeTabToFav(tab, favTargetIdx)
        }
        tab != null && hoveredFolderObj != null && hoveredFolderInsertIdx != null -> {
            executeTabToFolderAt(tab, hoveredFolderObj, hoveredFolderInsertIdx, hoveredFolderSnapshot)
        }
        tab != null && zone?.kind == DropZoneKind.FOLDER && zone.folder != null -> {
            executeTabToFolderAt(tab, zone.folder, zoneFolderSnapshot.size, zoneFolderSnapshot)
        }
        tab != null && shelfTargetIdx != null -> {
            executeTabToUnfiledShelf(tab, shelfTargetIdx, shelfSnapshot)
        }
        tab != null && flowTargetIdx != null -> {
            executeTabToUnfiledFlow(tab, flowTargetIdx, flowSnapshot)
        }
        tab != null && zone?.kind == DropZoneKind.SHELF -> {
            executeTabToUnfiledShelf(tab, shelfSnapshot.size, shelfSnapshot)
        }
        tab != null && zone?.kind == DropZoneKind.LIST -> {
            executeTabToUnfiledFlow(tab, flowSnapshot.size, flowSnapshot)
        }

        // 3. Favorite tile drags
        fav != null && zone?.kind == DropZoneKind.FOLDER && zone.folder != null -> {
            executeTileToFolder(fav, zone.folder)
        }
        fav != null && shelfTargetIdx != null -> {
            executeTileToShelf(fav, shelfTargetIdx)
        }
        fav != null && zone?.kind == DropZoneKind.SHELF -> {
            executeTileToShelf(fav, shelfTargetIdx)
        }
        fav != null && favTargetIdx != null && moved -> {
            executeTileReorder(fav, favTargetIdx)
        }
        fav != null && zone?.kind == DropZoneKind.TILE && zone.favItem != null -> {
            val anchorIdx = state.favorites.indexOf(zone.favItem)
            if (anchorIdx >= 0) executeTileReorder(fav, anchorIdx)
        }
        fav != null && zone != null -> {
            destroyTabWebView(fav.tabId)
            if (state.activeFavoriteTabId == fav.tabId) state.activeFavoriteTabId = -1L
            state.favorites.remove(fav)
            saveState()
            addTabWithUrl(fav.effectiveUrl, fav.displayTitle)
        }

        else -> Unit
    }
}

private fun MainActivity.executeTabToFav(tab: TabData, favTargetIdx: Int?) {
    if (state.favorites.none { it.url == tab.url }) {
        val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
        val entry = FavoriteData(tab.title.ifBlank { host }, tab.url, tabId = state.newId())
        val pos = (favTargetIdx ?: state.favorites.size).coerceIn(0, state.favorites.size)
        state.favorites.add(pos, entry)
    }
    saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTabToFolderAt(
    tab: TabData,
    folder: FolderData,
    targetIdx: Int,
    folderSnapshot: List<TabData>
) {
    val sp = space
    val wasPinned = tab.pinned
    val wasFolderId = tab.folderId
    tab.pinned = folder.pinned
    tab.folderId = folder.id
    if (folder.pinned) {
        if (tab.pinnedUrl.isNullOrBlank() && !isNewTabUrl(tab.url)) tab.pinnedUrl = tab.url
        if (tab.pinnedTitle.isNullOrBlank() && tab.title.isNotBlank()) tab.pinnedTitle = tab.title
    } else {
        tab.pinnedUrl = null
        tab.pinnedTitle = null
    }

    val remaining = folderSnapshot.filter { it.id != tab.id }.toMutableList()
    val pos = targetIdx.coerceIn(0, remaining.size)
    remaining.add(pos, tab)

    // Keep any offscreen/hidden tabs in the same folder right after the visible slice.
    val placedIds = remaining.mapTo(HashSet()) { it.id }
    val extraInFolder = sp.tabs.filter {
        it.folderId == folder.id && it.pinned == folder.pinned && it.id !in placedIds
    }
    val reorderedFolderTabs = remaining + extraInFolder
    val folderTabIds = reorderedFolderTabs.mapTo(HashSet()) { it.id }

    // Replace in-place at the first index where this folder's tabs appear (or append if empty).
    val firstIdx = sp.tabs.indexOfFirst { it.id in folderTabIds }
    val others = sp.tabs.filter { it.id !in folderTabIds }.toMutableList()
    val insertAt = if (firstIdx >= 0) firstIdx.coerceIn(0, others.size) else others.size
    others.addAll(insertAt, reorderedFolderTabs)

    val unchanged = wasPinned == folder.pinned &&
        wasFolderId == folder.id &&
        others.map { it.id } == sp.tabs.map { it.id }
    if (!unchanged) {
        sp.tabs.clear()
        sp.tabs.addAll(others)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeTabToUnfiledShelf(
    tab: TabData,
    targetIdx: Int,
    shelfSnapshot: List<TabData>
) {
    val sp = space
    val wasPinned = tab.pinned
    val wasFolderId = tab.folderId
    tab.pinned = true
    tab.folderId = null
    if (tab.pinnedUrl.isNullOrBlank() && !isNewTabUrl(tab.url)) tab.pinnedUrl = tab.url
    if (tab.pinnedTitle.isNullOrBlank() && tab.title.isNotBlank()) tab.pinnedTitle = tab.title

    val remainingUnfiled = shelfSnapshot.filter { it.id != tab.id }.toMutableList()
    val pos = targetIdx.coerceIn(0, remainingUnfiled.size)
    remainingUnfiled.add(pos, tab)

    val unfiledIds = remainingUnfiled.mapTo(HashSet()) { it.id }
    val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null && it.id != tab.id }
    val otherUnfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null && it.id !in unfiledIds }
    val unpinnedTabs = sp.tabs.filter { !it.pinned && it.id != tab.id }

    val newTabs = mutableListOf<TabData>()
    newTabs += pinnedFolderTabs
    newTabs += remainingUnfiled
    newTabs += otherUnfiledPinned
    newTabs += unpinnedTabs

    val unchanged = wasPinned && wasFolderId == null && newTabs.map { it.id } == sp.tabs.map { it.id }
    if (!unchanged) {
        sp.tabs.clear()
        sp.tabs.addAll(newTabs)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeTabToUnfiledFlow(
    tab: TabData,
    targetIdx: Int,
    flowSnapshot: List<TabData>
) {
    val sp = space
    val wasPinned = tab.pinned
    val wasFolderId = tab.folderId
    tab.pinned = false
    tab.folderId = null
    tab.pinnedUrl = null
    tab.pinnedTitle = null

    val remainingUnfiled = flowSnapshot.filter { it.id != tab.id }.toMutableList()
    val pos = targetIdx.coerceIn(0, remainingUnfiled.size)
    remainingUnfiled.add(pos, tab)

    val unfiledIds = remainingUnfiled.mapTo(HashSet()) { it.id }
    val pinnedTabs = sp.tabs.filter { it.pinned && it.id != tab.id }
    val flowFolderTabs = sp.tabs.filter { !it.pinned && it.folderId != null && it.id != tab.id }
    val otherUnfiledFlow = sp.tabs.filter { !it.pinned && it.folderId == null && it.id !in unfiledIds }

    val newTabs = mutableListOf<TabData>()
    newTabs += pinnedTabs
    newTabs += flowFolderTabs
    newTabs += remainingUnfiled
    newTabs += otherUnfiledFlow

    val unchanged = !wasPinned && wasFolderId == null && newTabs.map { it.id } == sp.tabs.map { it.id }
    if (!unchanged) {
        sp.tabs.clear()
        sp.tabs.addAll(newTabs)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeFolderSlotDrop(
    folder: FolderData,
    newPinned: Boolean,
    targetIdx: Int,
    sectionFolders: List<FolderData>
) {
    val sp = space
    val fromPinned = folder.pinned
    folder.pinned = newPinned
    sp.tabs.forEach {
        if (it.folderId == folder.id) {
            it.pinned = newPinned
            if (newPinned) {
                if (it.pinnedUrl.isNullOrBlank() && !isNewTabUrl(it.url)) it.pinnedUrl = it.url
                if (it.pinnedTitle.isNullOrBlank() && it.title.isNotBlank()) it.pinnedTitle = it.title
            } else {
                it.pinnedUrl = null
                it.pinnedTitle = null
            }
        }
    }

    val remainingFolders = sectionFolders
        .filter { it.id != folder.id }
        .toMutableList()
    val insertOrderIdx = targetIdx.coerceIn(0, remainingFolders.size)
    remainingFolders.add(insertOrderIdx, folder)

    val otherSection = sp.folders.filter { it.id != folder.id && it.pinned != newPinned }
    val newAllFolders = mutableListOf<FolderData>()
    if (newPinned) {
        newAllFolders += remainingFolders
        newAllFolders += otherSection
    } else {
        newAllFolders += otherSection
        newAllFolders += remainingFolders
    }
    // Preserve any folders not visible in the viewport snapshot.
    val placedIds = newAllFolders.mapTo(HashSet()) { it.id }
    newAllFolders += sp.folders.filter { it.id !in placedIds }

    val unchanged = fromPinned == newPinned && newAllFolders.map { it.id } == sp.folders.map { it.id }
    if (!unchanged) {
        sp.folders.clear()
        sp.folders.addAll(newAllFolders)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeFolderFallbackDrop(folder: FolderData, zone: DropZone) {
    val sp = space
    when (zone.kind) {
        DropZoneKind.SHELF -> {
            if (!folder.pinned) {
                folder.pinned = true
                sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = true }
                sp.folders.remove(folder)
                sp.folders += folder
                saveState()
                refreshSidebarDynamic()
            }
        }
        DropZoneKind.LIST -> {
            if (folder.pinned) {
                folder.pinned = false
                sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = false }
                sp.folders.remove(folder)
                val firstFlowIdx = sp.folders.indexOfFirst { !it.pinned }
                if (firstFlowIdx < 0) sp.folders += folder else sp.folders.add(firstFlowIdx, folder)
                saveState()
                refreshSidebarDynamic()
            }
        }
        else -> Unit
    }
}

private fun MainActivity.executeTileReorder(fav: FavoriteData, targetIndex: Int) {
    val from = state.favorites.indexOf(fav)
    if (from < 0) return
    val dest = targetIndex.coerceIn(0, state.favorites.lastIndex)
    if (from == dest) return
    state.favorites.removeAt(from)
    state.favorites.add(dest, fav)
    saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTileToFolder(fav: FavoriteData, folder: FolderData) {
    val sp = space
    val existing = sp.tabs.firstOrNull { it.url == fav.url }
    if (existing != null) {
        sp.tabs.remove(existing)
        existing.pinned = folder.pinned
        existing.folderId = folder.id
        if (folder.pinned) {
            if (existing.pinnedUrl.isNullOrBlank() && !isNewTabUrl(existing.url)) existing.pinnedUrl = existing.url
        } else {
            existing.pinnedUrl = null
        }
        sp.tabs += existing
    } else {
        val tab = TabData(
            state.newId(),
            fav.url,
            fav.name,
            pinned = folder.pinned,
            folderId = folder.id,
            pinnedUrl = if (folder.pinned) fav.url else null,
            pinnedTitle = if (folder.pinned) fav.name else null
        )
        sp.tabs += tab
        if (sp.activeTab() == null) sp.activeTabId = tab.id
    }
    destroyTabWebView(fav.tabId)
    if (state.activeFavoriteTabId == fav.tabId) {
        state.activeFavoriteTabId = -1L
        sp.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
    }
    state.favorites.remove(fav)
    saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTileToShelf(fav: FavoriteData, insertIndex: Int? = null) {
    val sp = space
    val existing = sp.tabs.firstOrNull { it.url == fav.url }
    val wasActiveFav = state.activeFavoriteTabId == fav.tabId
    when {
        existing != null && existing.pinned -> Unit
        existing != null -> {
            existing.pinned = true
            existing.folderId = null
            if (existing.pinnedUrl.isNullOrBlank() && !isNewTabUrl(existing.url)) existing.pinnedUrl = existing.url
            destroyTabWebView(fav.tabId)
            if (wasActiveFav) {
                state.activeFavoriteTabId = -1L
                sp.activeTabId = existing.id
                showTabWebView(existing, quietInitialLoad = true)
            }
            state.favorites.remove(fav)
            if (insertIndex != null) {
                val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null && it.id != existing.id }
                val unfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null && it.id != existing.id }.toMutableList()
                unfiledPinned.add(insertIndex.coerceIn(0, unfiledPinned.size), existing)
                val rest = sp.tabs.filter { !it.pinned }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedFolderTabs)
                sp.tabs.addAll(unfiledPinned)
                sp.tabs.addAll(rest)
            }
        }
        else -> {
            val tab = TabData(state.newId(), fav.url, fav.name, pinned = true, pinnedUrl = fav.url, pinnedTitle = fav.name)
            val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null }
            val unfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null }.toMutableList()
            val pos = (insertIndex ?: unfiledPinned.size).coerceIn(0, unfiledPinned.size)
            unfiledPinned.add(pos, tab)
            val rest = sp.tabs.filter { !it.pinned }
            sp.tabs.clear()
            sp.tabs.addAll(pinnedFolderTabs)
            sp.tabs.addAll(unfiledPinned)
            sp.tabs.addAll(rest)
            if (sp.activeTab() == null) sp.activeTabId = tab.id
            destroyTabWebView(fav.tabId)
            if (wasActiveFav) {
                state.activeFavoriteTabId = -1L
                sp.activeTabId = tab.id
                showTabWebView(tab, quietInitialLoad = true)
            }
            state.favorites.remove(fav)
        }
    }
    saveState()
    refreshSidebarDynamic()
}
