package ai.muse.archproto

/** ドラッグ開始後に消えた項目を復活させず、画面外や途中で増えた項目も残す。 */
private fun <T> List<T>.insertVisible(item: T, index: Int, snapshot: List<T>?): List<T> {
    val remaining = toMutableSet().apply { remove(item) }
    val visible = (snapshot ?: this).filterTo(mutableListOf()) { remaining.remove(it) }
    visible.add(index.coerceIn(0, visible.size), item)
    return visible + remaining
}

internal fun SpaceData.moveTab(
    tab: TabData,
    pinned: Boolean,
    folder: FolderData?,
    index: Int,
    snapshot: List<TabData>? = null
): Boolean {
    if (tab !in tabs || (folder != null && (folder !in folders || folder.pinned != pinned))) return false
    val changedGroup = tab.pinned != pinned || tab.folderId != folder?.id
    if (changedGroup) {
        if (pinned) tab.pinTo(folder?.id) else tab.unpin(folder?.id)
    }
    val (members, others) = tabs.partition { it.pinned == pinned && it.folderId == folder?.id }
    val ordered = members.insertVisible(tab, index, snapshot)
    val result = if (folder != null) {
        val start = tabs.indexOf(members.first())
        others.toMutableList().apply { addAll(start, ordered) }
    } else if (pinned) {
        others.filter { it.pinned } + ordered + others.filterNot { it.pinned }
    } else {
        others.filter { it.pinned } + others.filterNot { it.pinned } + ordered
    }
    if (!changedGroup && result == tabs) return false
    tabs.clear()
    tabs.addAll(result)
    return true
}

internal fun SpaceData.moveFolder(
    folder: FolderData,
    pinned: Boolean,
    index: Int,
    snapshot: List<FolderData>? = null
): Boolean {
    if (folder !in folders) return false
    val (members, others) = folders.filterNot { it === folder }.partition { it.pinned == pinned }
    val ordered = members.insertVisible(folder, index, snapshot)
    val result = if (pinned) ordered + others else others + ordered
    if (folder.pinned == pinned && folders == result) return false
    folder.pinned = pinned
    for (tab in tabs) {
        if (tab.folderId != folder.id) continue
        if (pinned) tab.pinTo(folder.id) else tab.unpin(folder.id)
    }
    folders.clear()
    folders.addAll(result)
    return true
}

internal fun BrowserState.reorderFavorite(fav: FavoriteData, index: Int): Boolean {
    val from = favorites.indexOf(fav)
    if (from < 0) return false
    val dest = index.coerceIn(0, favorites.lastIndex)
    if (from == dest) return false
    favorites.add(dest, favorites.removeAt(from))
    return true
}

internal fun BrowserState.createFolder(name: String, color: Int, pinned: Boolean): FolderData {
    val folder = FolderData(newId(), name, expanded = true, pinned = pinned, color = color)
    currentSpace().folders += folder
    return folder
}

internal fun SpaceData.deleteFolder(folder: FolderData) {
    if (!folders.remove(folder)) return
    tabs.forEach { if (it.folderId == folder.id) it.folderId = null }
}

internal fun SpaceData.togglePin(tab: TabData): Boolean {
    if (tab !in tabs) return false
    if (tab.pinned) tab.unpin() else tab.pinTo()
    return true
}
