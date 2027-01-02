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
            space.deleteFolder(folder)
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
        val folder = state.createFolder(name, color, defaultPinned)
        saveState()
        refreshSidebarDynamic()
        onCreated?.invoke(folder)
    }
}

// ---- Tab pin / favorite toggles (long-press menu and swipe buttons) --------
internal fun MainActivity.togglePin(tab: TabData, source: View) {
    if (!space.togglePin(tab)) return
    saveState()
    animateSwipeMove(source, tab)
}

internal fun MainActivity.toggleFavorite(tab: TabData, source: View) {
    val selectedId = state.activeFavoriteTabId
    val matching = state.removeMatchingFavorites(tab.url)
    if (matching.isNotEmpty()) {
        matching.forEach { destroyTabWebView(it.tabId) }
        if (matching.any { it.tabId == selectedId }) {
            showTabWebView(state.ensureSelectedTab(), quietInitialLoad = true)
        }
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

internal fun MainActivity.selectFavorite(fav: FavoriteData, settleDelayMs: Long = 0L) {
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
        settleSelection(settleDelayMs)
        return
    }
    if (!state.selectFavorite(fav)) return
    showFavoriteWebView(fav, quietInitialLoad = false)
    saveState()
    settleSelection(settleDelayMs)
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

internal fun MainActivity.selectTab(tab: TabData, settleDelayMs: Long = 0L) {
    val alreadyActive = state.activeFavoriteTabId == -1L && space.activeTab()?.id == tab.id
    if (alreadyActive && tab.pinned) {
        if (tab.hasDriftedFromPinnedUrl()) {
            resetStockTabToHome(tab)
        }
        settleSelection(settleDelayMs)
        return
    }
    if (!state.selectTab(space, tab)) return
    showTabWebView(tab, quietInitialLoad = true)
    saveState()
    settleSelection(settleDelayMs)
    animatePageFade()
}

internal fun MainActivity.addTab(folderId: Long? = null) {
    val tab = state.openTab(folderId = folderId)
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
    val tab = state.openTab()
    showTabWebView(tab, quietInitialLoad = true)
    showCommandBar(autoFocus = true)
    saveState()
    refreshSidebarDynamic()
}

/** A favorite or a history / archive entry opened as a tab (v8). */
internal fun MainActivity.addTabWithUrl(url: String, title: String, folderId: Long? = null) {
    val tab = state.openTab(url, title, folderId)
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
    state.addArchive(tab.title.ifBlank { tab.url }, tab.url, ts, sp.id)
    saveState()
    showUndoSnackbar("「${tab.displayTitle}」をアーカイブしました") {
        if (sp !in state.spaces) return@showUndoSnackbar
        state.archive.removeAll { it.url == tab.url && it.time == ts }
        restoreRemovedTab(sp, tab, result)
    }
}

internal fun MainActivity.restoreRemovedTab(
    sp: SpaceData,
    tab: TabData,
    removed: BrowserState.RemoveTabResult
) {
    val result = state.restoreTabToSpace(sp, tab, removed) ?: return
    result.discardedTabId?.let { destroyTabWebView(it) }
    if (result.shouldDisplay) {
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

/** ダウンロードだけで終わった別ウィンドウのタブを閉じ、開いた元の画面へ戻る。 */
internal fun MainActivity.closeDownloadPopup(popupId: Long, openerId: Long) {
    val owner = state.spaces.firstOrNull { sp -> sp.tabs.any { it.id == popupId } } ?: return
    val popup = owner.tabs.first { it.id == popupId }
    if (state.activeDisplayTabId() == popupId) {
        val favorite = state.findFavoriteByTabId(openerId)
        if (favorite != null) {
            selectFavorite(favorite)
        } else {
            findTabById(openerId)?.let { selectTab(it) }
        }
    }
    removeTabFromSpace(owner, popup)
}

internal fun MainActivity.clearUnpinnedTabs() {
    val sp = space
    val removed = sp.removeBackgroundTabs()
    if (removed.isEmpty()) return
    removed.forEach { (_, tab) -> destroyTabWebView(tab.id) }
    saveState()
    refreshSidebarDynamic()
    showUndoSnackbar("${removed.size} 件のタブを削除しました") {
        state.restoreTabs(sp, removed)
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
    val tab = state.selectSpace(space)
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
