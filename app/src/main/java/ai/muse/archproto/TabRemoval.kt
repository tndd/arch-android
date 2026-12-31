package ai.muse.archproto

/** 一括削除と自動クローズでは、各スペースの選択中タブと固定タブを保護する。 */
internal fun SpaceData.removeBackgroundTabs(before: Long? = null): List<IndexedValue<TabData>> {
    val active = activeTab()
    val removed = tabs.withIndex().filter { (_, tab) ->
        tab !== active && !tab.pinned &&
            (before == null || (tab.lastActiveTime > 0L && tab.lastActiveTime < before))
    }
    if (removed.isNotEmpty()) {
        tabs.removeAll(removed.mapTo(hashSetOf()) { it.value })
        if (active != null) activeTabId = active.id
    }
    return removed
}

internal fun BrowserState.restoreTabs(space: SpaceData, removed: List<IndexedValue<TabData>>) {
    if (space !in spaces) return
    val live = allValidTabIds().toMutableSet()
    for ((index, tab) in removed) {
        if (!live.add(tab.id)) continue
        space.restoreAt(index, tab)
    }
}

private fun SpaceData.restoreAt(index: Int, tab: TabData) {
    if (tab.folderId != null && folders.none { it.id == tab.folderId && it.pinned == tab.pinned }) {
        tab.folderId = null
    }
    tabs.add(index.coerceIn(0, tabs.size), tab)
}

internal data class RestoredTab(val shouldDisplay: Boolean, val discardedTabId: Long?)

internal fun BrowserState.restoreTabToSpace(
    space: SpaceData,
    tab: TabData,
    removed: BrowserState.RemoveTabResult
): RestoredTab? {
    if (space !in spaces || tab.id in allValidTabIds()) return null
    val discarded = removed.fallbackNewTab?.takeIf {
        !it.pinned && it.folderId == null && isNewTabUrl(it.url) && space.tabs.remove(it)
    }
    space.restoreAt(removed.originalIndex, tab)
    val display = removed.wasDisplayed && currentSpaceId == space.id && activeFavorite() == null
    if (removed.wasActiveInSpace && (display || currentSpaceId != space.id || activeFavorite() != null)) {
        space.activeTabId = tab.id
    } else if (discarded?.id == space.activeTabId) {
        space.activeTabId = tab.id
    }
    return RestoredTab(display || activeDisplayTabId() == tab.id, discarded?.id)
}
