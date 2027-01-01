package ai.muse.archproto

import android.net.Uri
import android.view.View
import kotlin.math.abs

// ---- Drop execution for tabs, folders & favorite tiles ---------------------

internal fun MainActivity.endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
    if (!tabRecycler.containsPointer(rawX, rawY)) {
        cancelDrag()
        return
    }
    dragMove(rawX, rawY)
    val zone = drag.dragZone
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
    val onTray = zone?.kind == DropZoneKind.SHELF && stockDropTray.visibility == View.VISIBLE
    // 受け皿に離した項目が、閉じたストックに入って見えなくならないようにする。
    if (onTray) stockExpanded = true
    cleanupDragViews()

    when {
        // 0. 受け皿: 行の位置がないので、ストックの末尾に入れる。
        onTray && folder != null -> {
            finishReorder(space.moveFolder(folder, true, Int.MAX_VALUE))
        }
        onTray && tab != null -> {
            finishReorder(space.moveTab(tab, true, null, Int.MAX_VALUE))
        }
        onTray && fav != null -> {
            placeFavorite(fav, insertIndex = Int.MAX_VALUE)
        }

        // 1. Folder drags
        folder != null && shelfFolderTargetIdx != null -> {
            finishReorder(space.moveFolder(folder, true, shelfFolderTargetIdx, shelfFolderSnapshot))
        }
        folder != null && flowFolderTargetIdx != null -> {
            finishReorder(space.moveFolder(folder, false, flowFolderTargetIdx, flowFolderSnapshot))
        }
        folder != null && zone != null -> {
            when {
                zone.kind == DropZoneKind.SHELF && !folder.pinned ->
                    finishReorder(space.moveFolder(folder, true, Int.MAX_VALUE))
                zone.kind == DropZoneKind.LIST && folder.pinned ->
                    finishReorder(space.moveFolder(folder, false, 0))
            }
        }

        // 2. Tab drags
        tab != null && favTargetIdx != null -> {
            executeTabToFav(tab, favTargetIdx)
        }
        tab != null && hoveredFolderObj != null && hoveredFolderInsertIdx != null -> {
            finishReorder(space.moveTab(tab, hoveredFolderObj.pinned, hoveredFolderObj, hoveredFolderInsertIdx, hoveredFolderSnapshot))
        }
        tab != null && zone?.kind == DropZoneKind.FOLDER && zone.folder != null -> {
            finishReorder(space.moveTab(tab, zone.folder.pinned, zone.folder, zoneFolderSnapshot.size, zoneFolderSnapshot))
        }
        tab != null && shelfTargetIdx != null -> {
            finishReorder(space.moveTab(tab, true, null, shelfTargetIdx, shelfSnapshot))
        }
        tab != null && flowTargetIdx != null -> {
            finishReorder(space.moveTab(tab, false, null, flowTargetIdx, flowSnapshot))
        }
        tab != null && zone?.kind == DropZoneKind.SHELF -> {
            finishReorder(space.moveTab(tab, true, null, shelfSnapshot.size, shelfSnapshot))
        }
        tab != null && zone?.kind == DropZoneKind.LIST -> {
            finishReorder(space.moveTab(tab, false, null, flowSnapshot.size, flowSnapshot))
        }

        // 3. Favorite tile drags
        fav != null && zone?.kind == DropZoneKind.FOLDER && zone.folder != null -> {
            placeFavorite(fav, zone.folder)
        }
        fav != null && shelfTargetIdx != null -> {
            placeFavorite(fav, insertIndex = shelfTargetIdx)
        }
        fav != null && zone?.kind == DropZoneKind.SHELF -> {
            placeFavorite(fav, insertIndex = shelfTargetIdx)
        }
        fav != null && favTargetIdx != null && moved -> {
            finishReorder(state.reorderFavorite(fav, favTargetIdx))
        }
        fav != null && zone?.kind == DropZoneKind.TILE && zone.favItem != null -> {
            val anchorIdx = state.favorites.indexOf(zone.favItem)
            if (anchorIdx >= 0) finishReorder(state.reorderFavorite(fav, anchorIdx))
        }
        fav != null && zone != null -> {
            val index = flowTargetIdx?.let { target ->
                space.tabs.filter { !it.pinned && it.folderId == null }
                    .visibleInsertionIndex(target, flowSnapshot)
            }
            executeTileToFlow(fav, index)
        }

        else -> Unit
    }
}

private fun MainActivity.executeTabToFav(tab: TabData, favTargetIdx: Int?) {
    val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
    val name = tab.customTitle?.takeIf { it.isNotBlank() } ?: tab.title.ifBlank { host }
    if (state.moveTabToFavorite(tab, name, insertIndex = favTargetIdx) != null) {
        saveState()
        syncActiveTabPipState(forceReportMedia = false)
    }
    refreshSidebarDynamic()
}

private fun MainActivity.finishReorder(changed: Boolean) {
    if (changed) saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTileToFlow(fav: FavoriteData, flowTargetIdx: Int?) {
    val result = state.moveFavoriteToTab(
        fav = fav,
        pinned = false,
        folderId = null,
        insertIndex = flowTargetIdx,
        activateInSpace = true
    ) ?: return
    result.obsoleteWebViewTabId?.let { destroyTabWebView(it) }
    showTabWebView(result.tab, quietInitialLoad = false)
    saveState()
    refreshSidebarDynamic()
    closeSidebar()
    animatePageFade()
}

private fun MainActivity.placeFavorite(fav: FavoriteData, folder: FolderData? = null, insertIndex: Int? = null) {
    val result = state.moveFavoriteToTab(
        fav = fav,
        pinned = folder?.pinned ?: true,
        folderId = folder?.id,
        insertIndex = insertIndex
    ) ?: return
    result.obsoleteWebViewTabId?.let { destroyTabWebView(it) }
    if (result.shouldDisplayTab) {
        showTabWebView(result.tab, quietInitialLoad = true)
    }
    saveState()
    syncActiveTabPipState(forceReportMedia = false)
    refreshSidebarDynamic()
}
