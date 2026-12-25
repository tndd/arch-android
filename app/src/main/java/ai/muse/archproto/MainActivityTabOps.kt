package ai.muse.archproto

import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.Toast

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
internal fun MainActivity.togglePin(tab: TabData) {
    if (tab.incognito) {
        Toast.makeText(this, "シークレットタブはストックできません", Toast.LENGTH_SHORT).show()
        return
    }
    if (tab.pinned) {
        tab.pinned = false
        tab.folderId = null
        tab.pinnedUrl = null
        tab.pinnedTitle = null
    } else {
        tab.pinned = true
        tab.folderId = null
        if (tab.pinnedUrl.isNullOrBlank() && !isNewTabUrl(tab.url)) {
            tab.pinnedUrl = tab.url
        }
        if (tab.pinnedTitle.isNullOrBlank() && tab.title.isNotBlank()) {
            tab.pinnedTitle = tab.title
        }
    }
    saveState()
    refreshSidebarDynamic()
}

internal fun MainActivity.toggleFavorite(tab: TabData) {
    if (tab.incognito) {
        Toast.makeText(this, "シークレットタブはお気に入りに追加できません", Toast.LENGTH_SHORT).show()
        return
    }
    val matching = state.favorites.filter { it.url == tab.url }
    if (matching.isNotEmpty()) {
        for (fav in matching) {
            destroyTabWebView(fav.tabId)
            if (state.activeFavoriteTabId == fav.tabId) {
                state.activeFavoriteTabId = -1L
                space.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
            }
        }
        state.favorites.removeAll { it.url == tab.url }
    } else {
        val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
        state.favorites += FavoriteData(tab.title.ifBlank { host }, tab.url, tabId = state.newId())
    }
    saveState()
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

/** Algorithmic darkening only (API 33+); no CSS-filter inversion. */
internal fun MainActivity.applyDarkMode() {
    if (Build.VERSION.SDK_INT >= 33) {
        for (wv in webViewPool.values) {
            wv.settings.isAlgorithmicDarkeningAllowed = state.darkMode
        }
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
            webView = target
            target.visibility = View.VISIBLE
            target.onResume()
            target.loadUrl(home)
            hapticTick(favBox)
            Toast.makeText(this, "ホームに戻しました", Toast.LENGTH_SHORT).show()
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
        webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        target.loadUrl(home)
    } else {
        // Release drifted background WebView so next tap loads the registered URL fresh.
        destroyTabWebView(tab.id)
    }
    hapticTick(pinnedBox)
    Toast.makeText(this, "登録ページに戻しました", Toast.LENGTH_SHORT).show()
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

/** Opens an ephemeral incognito tab that is never persisted or recorded in history. */
internal fun MainActivity.addIncognitoTab(url: String? = null, title: String? = null) {
    val targetUrl = url?.takeIf { it.isNotBlank() } ?: NEW_TAB_URL
    val targetTitle = title?.takeIf { it.isNotBlank() } ?: if (isNewTabUrl(targetUrl)) "シークレットタブ" else targetUrl
    val tab = TabData(
        id = state.newId(),
        url = targetUrl,
        title = targetTitle,
        incognito = true
    )
    state.activeFavoriteTabId = -1L
    space.tabs += tab
    space.activeTabId = tab.id
    showTabWebView(tab, quietInitialLoad = true)
    refreshSidebarDynamic()
    closeSidebar()
    if (isNewTabUrl(targetUrl)) {
        showCommandBar(autoFocus = true)
    } else {
        animatePageFade()
    }
    val isolated = WebViewPoolManager.isMultiProfileSupported()
    Toast.makeText(
        this,
        if (isolated) "シークレットタブ（履歴・状態は保存されません）" else "シークレットタブ（履歴は保存されません / Cookie共有）",
        Toast.LENGTH_SHORT
    ).show()
}

/** Close for real (the ✕ button and the menu): no record is kept,
 *  with a short floating Undo snackbar in case of an accidental tap. */
internal fun MainActivity.closeTab(tab: TabData) {
    val sp = space
    val idx = sp.tabs.indexOf(tab)
    if (idx < 0) return
    if (tab.incognito) {
        removeTab(tab)
        Toast.makeText(this, "シークレットタブを破棄しました", Toast.LENGTH_SHORT).show()
        return
    }
    val wasActive = sp.activeTab()?.id == tab.id
    val fallbackNewTab = removeTab(tab)
    showUndoSnackbar("「${tab.displayTitle}」を閉じました") {
        restoreRemovedTab(sp, tab, idx, wasActive, fallbackNewTab)
    }
}

/** Archive (the left-swipe button): the tab closes, but a record
 *  is kept on the history page, from which it can be reopened. */
internal fun MainActivity.archiveTab(tab: TabData) {
    val sp = space
    val idx = sp.tabs.indexOf(tab)
    if (idx < 0) return
    if (tab.incognito) {
        removeTab(tab)
        Toast.makeText(this, "シークレットタブを破棄しました（アーカイブなし）", Toast.LENGTH_SHORT).show()
        return
    }
    val wasActive = sp.activeTab()?.id == tab.id
    val ts = System.currentTimeMillis()
    state.addArchive(tab.title.ifBlank { tab.url }, tab.url, ts)
    val fallbackNewTab = removeTab(tab)
    showUndoSnackbar("「${tab.displayTitle}」をアーカイブしました") {
        state.archive.removeAll { it.url == tab.url && it.time == ts }
        restoreRemovedTab(sp, tab, idx, wasActive, fallbackNewTab)
    }
}

internal fun MainActivity.restoreRemovedTab(
    sp: SpaceData,
    tab: TabData,
    originalIdx: Int,
    wasActive: Boolean,
    fallbackNewTab: TabData?
) {
    if (fallbackNewTab != null && isNewTabUrl(fallbackNewTab.url)) {
        sp.tabs.remove(fallbackNewTab)
        destroyTabWebView(fallbackNewTab.id)
    }
    if (sp.tabs.none { it.id == tab.id }) {
        // Ensure folder link is still valid if the folder was deleted or moved before undo.
        val fid = tab.folderId
        if (fid != null) {
            val folder = sp.folders.firstOrNull { it.id == fid }
            if (folder == null || folder.pinned != tab.pinned) {
                tab.folderId = null
            }
        }
        sp.tabs.add(originalIdx.coerceIn(0, sp.tabs.size), tab)
    }
    if (wasActive) {
        sp.activeTabId = tab.id
        if (state.currentSpaceId == sp.id) {
            showTabWebView(tab, quietInitialLoad = false)
        }
    }
    saveState()
    refreshSidebarDynamic()
}

internal fun MainActivity.removeTab(tab: TabData): TabData? {
    val sp = space
    val idx = sp.tabs.indexOf(tab)
    if (idx < 0) return null
    val wasActive = sp.activeTab()?.id == tab.id
    sp.tabs.removeAt(idx)
    destroyTabWebView(tab.id)
    var createdFallback: TabData? = null
    when {
        sp.tabs.isEmpty() -> {
            val fresh = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
            sp.tabs += fresh
            sp.activeTabId = fresh.id
            createdFallback = fresh
            showTabWebView(fresh, quietInitialLoad = true)
        }
        wasActive -> {
            val next = sp.tabs[minOf(idx, sp.tabs.lastIndex)]
            sp.activeTabId = next.id
            showTabWebView(next, quietInitialLoad = true)
        }
    }
    saveState()
    refreshSidebarDynamic()
    return createdFallback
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
        hideCommandBar()
        val alreadyPooled = webViewPool.containsKey(activeFav.tabId)
        val target = acquireWebViewForTab(activeFav.tabId)
        if (isWebViewInitialized() && webView !== target) {
            webView.visibility = View.GONE
            if (!webViewManager.shouldKeepPlaying(webView)) {
                webView.onPause()
            }
        }
        webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        target.translationX = 0f
        target.alpha = 1f
        applyTextZoomForWebView(target, url)
        if (!alreadyPooled || target.url != url) {
            target.loadUrl(url)
        }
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
            tab.title = if (tab.incognito) "シークレットタブ" else NEW_TAB_TITLE
            showTabWebView(tab, quietInitialLoad = true)
        } else {
            hideCommandBar()
            val alreadyPooled = webViewPool.containsKey(tab.id)
            val target = acquireWebViewForTab(tab.id)
            if (isWebViewInitialized() && webView !== target) {
                webView.visibility = View.GONE
                if (!webViewManager.shouldKeepPlaying(webView)) {
                    webView.onPause()
                }
            }
            webView = target
            target.visibility = View.VISIBLE
            target.onResume()
            target.translationX = 0f
            target.alpha = 1f
            applyTextZoomForWebView(target, url)
            if (!alreadyPooled || target.url != url) {
                target.loadUrl(url)
            }
        }
    }
    if (tab?.incognito != true) saveState()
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
