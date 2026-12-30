package ai.muse.archproto

import android.net.Uri
import android.view.View

internal fun MainActivity.showFolderMenu(folder: FolderData) {
    val placeholder = pickRandomFolderName(space.folders.filter { it.id != folder.id })
    showFolderConfigDialog(
        title = "フォルダを編集",
        placeholderName = placeholder,
        initialName = folder.name,
        initialColor = folder.color,
        positiveLabel = "保存",
        onDelete = {
            space.tabs.forEach { if (it.folderId == folder.id) it.folderId = null }
            space.folders.remove(folder)
            saveState()
            refreshSidebarDynamic()
        }
    ) { name, color ->
        folder.name = name
        folder.color = color
        saveState()
        refreshSidebarDynamic()
    }
}

/** Name + color popup for a new folder; defaults to Stock with a random animal placeholder. */
internal fun MainActivity.promptNewFolder(
    defaultPinned: Boolean = true,
    onCreated: ((FolderData) -> Unit)? = null
) {
    val placeholder = pickRandomFolderName(space.folders)
    val defaultColor = pickDefaultFolderColor(space.folders)
    showFolderConfigDialog(
        title = "フォルダを作成",
        placeholderName = placeholder,
        initialName = "",
        initialColor = defaultColor,
        positiveLabel = "作成"
    ) { name, color ->
        val folder = FolderData(
            id = state.newId(),
            name = name,
            expanded = true,
            pinned = defaultPinned,
            color = color
        )
        space.folders += folder
        saveState()
        refreshSidebarDynamic()
        onCreated?.invoke(folder)
    }
}

// ---- Tab pin / favorite toggles (long-press menu and swipe buttons) --------
internal fun MainActivity.togglePin(tab: TabData, source: View) {
    if (tab.pinned) {
        tab.unpin()
    } else {
        tab.pinTo()
    }
    saveState()
    animateSwipeMove(source, tab)
}

internal fun MainActivity.toggleFavorite(tab: TabData, source: View) {
    val matching = state.favorites.filter { urlMatchesFavorite(tab.url, it.url) || it.url == tab.url }
    if (matching.isNotEmpty()) {
        for (fav in matching) {
            destroyTabWebView(fav.tabId)
            if (state.activeFavoriteTabId == fav.tabId) {
                state.activeFavoriteTabId = -1L
                space.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
            }
        }
        state.favorites.removeAll(matching.toSet())
    } else {
        val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
        val name = tab.customTitle?.takeIf { it.isNotBlank() } ?: tab.title.ifBlank { host }
        val fav = state.moveTabToFavorite(tab, name) ?: return
        saveState()
        syncActiveTabPipState(forceReportMedia = false)
        animateSwipeMove(source, tab, fav)
        return
    }
    saveState()
    syncActiveTabPipState(forceReportMedia = false)
    refreshSidebarDynamic()
}

internal fun MainActivity.promptRenameTab(tab: TabData) {
    showDarkCenterInputDialog(
        title = "タブ名を変更",
        hintText = "タブ名（空欄で元のタイトルに戻す）",
        initial = tab.displayTitle,
        positiveLabel = "保存",
        selectAllOnFocus = true
    ) { name ->
        tab.customTitle = name.takeIf { it.isNotEmpty() }
        saveState()
        refreshSidebarDynamic()
    }
}

internal fun MainActivity.showMoveToFolder(tab: TabData) {
    val sp = space
    val labels = mutableListOf<String>()
    labels += "フォルダなし"
    sp.folders.forEach { labels += it.name }
    labels += "新しいフォルダ…"
    showDarkMenuDialog("フォルダへ移動", labels) { which ->
        when {
            which == 0 -> tab.folderId = null
            which == labels.lastIndex -> {
                promptNewFolder(defaultPinned = tab.pinned) { created ->
                    tab.folderId = created.id
                    tab.pinned = created.pinned
                    saveState()
                    refreshSidebarDynamic()
                }
                return@showDarkMenuDialog
            }
            else -> {
                val target = sp.folders[which - 1]
                tab.folderId = target.id
                tab.pinned = target.pinned
            }
        }
        saveState()
        refreshSidebarDynamic()
    }
}

/** 軽量 Dark Reader エンジンを全 WebView へリロード不要で即時反映する。 */
internal fun MainActivity.applyDarkMode() {
    if (isWebViewManagerInitialized()) {
        webViewManager.applyDarkModeSettings()
    }
    if (uiReady && isWebViewInitialized() && !commandBarVisible) {
        webView.postDelayed({
            if (!isDestroyed && isWebViewInitialized()) probeWebSystemBarColors(webView)
        }, 120L)
    }
}

internal fun MainActivity.selectFavorite(fav: FavoriteData) {
    val alreadyActive = state.activeFavoriteTabId == fav.tabId
    if (alreadyActive) {
        val home = fav.url
        val liveUrl = if (isWebViewInitialized()) webView.url ?: fav.effectiveUrl else fav.effectiveUrl
        val homeNorm = normalizeComparableUrl(home)
        val drifted = homeNorm.isNotEmpty() && (
            normalizeComparableUrl(fav.effectiveUrl) != homeNorm ||
                normalizeComparableUrl(liveUrl) != homeNorm
            )
        if (drifted) {
            fav.currentUrl = home
            fav.currentTitle = fav.name
            val target = acquireWebViewForTab(fav.tabId)
            webViewManager.switchVisibleWebView(target)
            webViewManager.loadUrlWithSecurityPolicy(target, home)
            hapticTick(favBox)
            showInfoSnackbar("ホームに戻しました")
            saveState()
            refreshSidebarDynamic()
        }
        closeSidebar()
        return
    }
    state.activeFavoriteTabId = fav.tabId
    showFavoriteWebView(fav, quietInitialLoad = false)
    saveState()
    refreshSidebarDynamic()
    closeSidebar()
    animatePageFade()
}

internal fun MainActivity.resetStockTabToHome(tab: TabData) {
    val home = tab.pinnedUrl?.takeIf { it.isNotBlank() && !isNewTabUrl(it) } ?: return
    tab.url = home
    tab.pinnedTitle?.takeIf { it.isNotBlank() }?.let { tab.title = it }
    val isActive = state.activeFavoriteTabId == -1L && space.activeTab()?.id == tab.id
    if (isActive) {
        val target = acquireWebViewForTab(tab.id)
        webViewManager.switchVisibleWebView(target)
        webViewManager.loadUrlWithSecurityPolicy(target, home)
    } else {
        // Release drifted background WebView so next tap loads the registered URL fresh.
        destroyTabWebView(tab.id)
    }
    hapticTick(pinnedBox)
    showInfoSnackbar("登録ページに戻しました")
    saveState()
    refreshSidebarDynamic()
}

internal fun MainActivity.selectTab(tab: TabData) {
    val alreadyActive = state.activeFavoriteTabId == -1L && space.activeTab()?.id == tab.id
    if (alreadyActive && tab.pinned) {
        if (tab.hasDriftedFromPinnedUrl()) {
            resetStockTabToHome(tab)
        }
        closeSidebar()
        return
    }
    state.activeFavoriteTabId = -1L
    space.activeTabId = tab.id
    showTabWebView(tab, quietInitialLoad = true)
    saveState()
    refreshSidebarDynamic()
    closeSidebar()
    animatePageFade()
}

internal fun MainActivity.addTab(folderId: Long? = null) {
    val folder = folderId?.let { id -> space.folders.firstOrNull { it.id == id } }
    if (folder != null) folder.expanded = true
    val folderPinned = folder?.pinned ?: false
    val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE, pinned = folderPinned, folderId = folderId)
    state.activeFavoriteTabId = -1L
    space.tabs += tab
    space.activeTabId = tab.id
    showTabWebView(tab, quietInitialLoad = true)
    saveState()
    refreshSidebarDynamic()
    closeSidebar()
    showCommandBar(autoFocus = true)
}

/** Open a fresh new-tab search screen on launch or after returning from
 *  background past the configured timeout, reusing the active tab if it
 *  is already an empty new tab. */
internal fun MainActivity.openStartupNewTab() {
    val activeFav = state.activeFavorite()
    val active = space.activeTab()
    if (activeFav == null && active != null && isNewTabUrl(active.url)) {
        showTabWebView(active, quietInitialLoad = true)
        showCommandBar(autoFocus = true)
        return
    }
    if (activeFav != null) {
        commandBarOriginFavoriteTabId = activeFav.tabId
        commandBarOriginSpaceId = -1L
        commandBarOriginTabId = -1L
    } else if (active != null) {
        commandBarOriginFavoriteTabId = -1L
        commandBarOriginSpaceId = space.id
        commandBarOriginTabId = active.id
    }
    state.activeFavoriteTabId = -1L
    val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
    space.tabs += tab
    space.activeTabId = tab.id
    showTabWebView(tab, quietInitialLoad = true)
    showCommandBar(autoFocus = true)
    saveState()
    refreshSidebarDynamic()
}

/** A favorite or a history / archive entry opened as a tab (v8). */
internal fun MainActivity.addTabWithUrl(url: String, title: String) {
    val tab = TabData(state.newId(), url, title)
    state.activeFavoriteTabId = -1L
    space.tabs += tab
    space.activeTabId = tab.id
    showTabWebView(tab, quietInitialLoad = false)
    saveState()
    refreshSidebarDynamic()
    closeSidebar()
    animatePageFade()
}

/** Close for real (the ✕ button and the menu): no record is kept,
 *  with a short floating Undo snackbar in case of an accidental tap. */
internal fun MainActivity.closeTab(tab: TabData) {
    val sp = space
    val result = removeTab(tab) ?: return
    showUndoSnackbar("「${tab.displayTitle}」を閉じました") {
        restoreRemovedTab(sp, tab, result)
    }
}

/** Archive (the left-swipe button): the tab closes, but a record
 *  is kept on the history page, from which it can be reopened. */
internal fun MainActivity.archiveTab(tab: TabData) {
    val sp = space
    val ts = System.currentTimeMillis()
    val result = removeTab(tab) ?: return
    state.addArchive(tab.title.ifBlank { tab.url }, tab.url, ts)
    saveState()
    showUndoSnackbar("「${tab.displayTitle}」をアーカイブしました") {
        state.archive.removeAll { it.url == tab.url && it.time == ts }
        restoreRemovedTab(sp, tab, result)
    }
}

internal fun MainActivity.restoreRemovedTab(
    sp: SpaceData,
    tab: TabData,
    removed: BrowserState.RemoveTabResult
) {
    val fallback = removed.fallbackNewTab
    if (fallback != null && isNewTabUrl(fallback.url)) {
        destroyTabWebView(fallback.id)
    }
    val shouldShow = state.restoreTabToSpace(
        space = sp,
        tab = tab,
        originalIndex = removed.originalIndex,
        wasActiveInSpace = removed.wasActiveInSpace,
        wasDisplayed = removed.wasDisplayed,
        fallbackNewTab = fallback
    )
    if (shouldShow) {
        showTabWebView(tab, quietInitialLoad = false)
    }
    saveState()
    refreshSidebarDynamic()
}

internal fun MainActivity.removeTab(tab: TabData): BrowserState.RemoveTabResult? =
    removeTabFromSpace(space, tab)

internal fun MainActivity.removeTabFromSpace(sp: SpaceData, tab: TabData): BrowserState.RemoveTabResult? {
    val result = state.removeTabFromSpace(sp, tab) ?: return null
    destroyTabWebView(tab.id)
    result.nextDisplayedTab?.let { next ->
        showTabWebView(next, quietInitialLoad = true)
    }
    saveState()
    refreshSidebarDynamic()
    return result
}

internal fun MainActivity.clearUnpinnedTabs() {
    val sp = space
    val active = sp.activeTab()
    val removed = sp.tabs.mapIndexedNotNull { idx, t ->
        if (!t.pinned && t !== active) idx to t else null
    }
    if (removed.isEmpty()) return
    removed.forEach { (_, t) -> destroyTabWebView(t.id) }
    sp.tabs.retainAll { it.pinned || it === active }
    if (active != null) sp.activeTabId = active.id
    saveState()
    refreshSidebarDynamic()
    showUndoSnackbar("${removed.size} 件のタブを削除しました") {
        for ((idx, t) in removed) {
            if (sp.tabs.none { it.id == t.id }) {
                val fid = t.folderId
                if (fid != null) {
                    val folder = sp.folders.firstOrNull { it.id == fid }
                    if (folder == null || folder.pinned != t.pinned) {
                        t.folderId = null
                    }
                }
                sp.tabs.add(idx.coerceIn(0, sp.tabs.size), t)
            }
        }
        saveState()
        refreshSidebarDynamic()
    }
}

internal fun MainActivity.openInActiveTab(url: String) {
    val activeFav = state.activeFavorite()
    if (activeFav != null && !isNewTabUrl(url)) {
        activeFav.currentUrl = url
        webViewManager.activateWebView(
            tabId = activeFav.tabId,
            url = url,
            quietInitialLoad = false,
            forceLoadIfUrlDiffers = true
        )
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        return
    }
    state.activeFavoriteTabId = -1L
    val tab = space.activeTab()
    if (tab != null) {
        if (tab.id == swipeGuardId && url != swipeGuardUrl) {
            swipeGuardId = -1L
            swipeGuardUrl = null
        }
        tab.url = url
        if (tab.pinned && tab.pinnedUrl.isNullOrBlank() && !isNewTabUrl(url)) {
            tab.pinnedUrl = url
        }
        if (isNewTabUrl(url)) {
            tab.title = NEW_TAB_TITLE
            showTabWebView(tab, quietInitialLoad = true)
        } else {
            webViewManager.activateWebView(
                tabId = tab.id,
                url = url,
                quietInitialLoad = false,
                forceLoadIfUrlDiffers = true
            )
        }
    }
    saveState()
    refreshSidebarDynamic()
    closeSidebar()
}

internal fun MainActivity.searchUrlFor(query: String): String =
    CommandSearch.buildSearchUrl(query, state.searchEngine)

internal fun MainActivity.navigateFromAddress() {
    val raw = addressEdit.text.toString().trim()
    if (raw.isEmpty()) return
    val url = CommandSearch.resolveNavigationUrl(raw, state.searchEngine)
    openInActiveTab(url)
}
