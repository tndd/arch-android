package ai.muse.archproto

/** 表示中のお気に入りを変更せず、スペース内の選択だけを補完する。 */
internal fun BrowserState.ensureSelectedTab(space: SpaceData = currentSpace()): TabData {
    val tab = space.activeTab() ?: TabData(newId(), NEW_TAB_URL, NEW_TAB_TITLE).also { space.tabs += it }
    space.activeTabId = tab.id
    return tab
}

internal fun BrowserState.selectSpace(space: SpaceData): TabData? {
    if (space !in spaces) return null
    val tab = ensureSelectedTab(space)
    selectTab(space, tab)
    return tab
}

internal fun BrowserState.selectTab(space: SpaceData, tab: TabData): Boolean {
    if (space !in spaces || tab !in space.tabs) return false
    currentSpaceId = space.id
    space.activeTabId = tab.id
    activeFavoriteTabId = -1L
    return true
}

internal fun BrowserState.selectFavorite(favorite: FavoriteData): Boolean {
    if (favorite !in favorites) return false
    activeFavoriteTabId = favorite.tabId
    return true
}

internal fun BrowserState.createSpace(name: String, color: Int): SpaceData {
    val space = SpaceData(newId(), name, color)
    spaces += space
    ensureSelectedTab(space)
    return space
}

/** 削除確認の間に対象が変わった場合は操作しない。 */
internal fun BrowserState.deleteCurrentSpace(target: SpaceData): TabData? {
    if (spaces.size <= 1 || currentSpace() !== target) return null
    val index = spaces.indexOf(target)
    spaces.removeAt(index)
    return selectSpace(spaces[minOf(index, spaces.lastIndex)])
}

internal fun BrowserState.openTab(
    url: String = NEW_TAB_URL,
    title: String = NEW_TAB_TITLE,
    folderId: Long? = null,
    background: Boolean = false,
    // 裏で開いたタブも、開いた時点から自動削除までの時間を数える。
    lastActiveTime: Long = if (background) System.currentTimeMillis() else 0L
): TabData {
    val space = currentSpace()
    val folder = folderId?.let { id -> space.folders.firstOrNull { it.id == id } }
    folder?.expanded = true
    val tab = TabData(newId(), url, title, folder?.pinned ?: false, folder?.id, lastActiveTime)
    val activeIndex = space.tabs.indexOfFirst { it.id == space.activeTabId }
    if (background && activeIndex >= 0) {
        space.tabs.add(activeIndex + 1, tab)
    } else {
        space.tabs += tab
        if (background) ensureSelectedTab(space) else selectTab(space, tab)
    }
    return tab
}

/** 現在のスペースで [tabId] のタブが属するフォルダ。お気に入りや未分類のタブは null。 */
internal fun BrowserState.folderOfTab(tabId: Long): FolderData? {
    val space = currentSpace()
    val folderId = space.tabs.firstOrNull { it.id == tabId }?.folderId ?: return null
    return space.folders.firstOrNull { it.id == folderId }
}

internal fun BrowserState.addFavorite(name: String, url: String): Boolean {
    if (isFavoriteUrl(url)) return false
    favorites += FavoriteData(name, url, tabId = newId())
    return true
}

/** タイルを今のページでピンし直す。同じページのタイルがほかにあれば何もしない。 */
internal fun BrowserState.repinFavorite(fav: FavoriteData): Boolean {
    if (!fav.hasDrifted()) return false
    val target = fav.effectiveUrl
    if (favorites.any { it !== fav && (urlMatchesFavorite(target, it.url) || it.url == target) }) return false
    fav.url = target
    return true
}

internal fun BrowserState.removeFavorite(fav: FavoriteData) {
    if (fav.tabId == activeFavoriteTabId) selectSpace(currentSpace())
    favorites.remove(fav)
}

internal fun BrowserState.removeMatchingFavorites(url: String): List<FavoriteData> {
    val removed = favorites.filter { urlMatchesFavorite(url, it.url) || it.url == url }
    if (removed.any { it.tabId == activeFavoriteTabId }) selectSpace(currentSpace())
    favorites.removeAll(removed.toSet())
    return removed
}
