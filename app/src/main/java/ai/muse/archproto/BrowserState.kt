package ai.muse.archproto

import android.graphics.Color
import org.json.JSONObject

/**
 * Browser state model + JSON persistence (single file in the app's private
 * storage). Spaces own their tabs / folders, while favorites (the top grid)
 * are shared across all spaces just like desktop Arc. Written with org.json
 * (framework built-in), so the app still has zero external dependencies.
 */

class TabData(
    val id: Long,
    var url: String,
    var title: String,
    var pinned: Boolean = false,
    var folderId: Long? = null,
    var lastActiveTime: Long = 0L,
    var customTitle: String? = null,
    var pinnedUrl: String? = if (pinned && !isNewTabUrl(url)) url else null,
    var pinnedTitle: String? = if (pinned && !isNewTabUrl(url) && title.isNotBlank()) title else null
) {
    val displayTitle: String
        get() = customTitle?.takeIf { it.isNotBlank() } ?: title.ifBlank { url }

    /** Origin label for a stocked tab: user rename if set, otherwise the title saved when pinned. */
    val originTitle: String
        get() = customTitle?.takeIf { it.isNotBlank() }
            ?: pinnedTitle?.takeIf { it.isNotBlank() }
            ?: pinnedUrl?.takeIf { it.isNotBlank() }
            ?: url

    /**
     * Label shown in the sidebar. For drifted stocked tabs this follows
     * desktop Arc's `{origin} / {current}` format, keeping a user rename on
     * the origin side while showing the navigated page's title on the right.
     */
    fun sidebarLabel(): String =
        if (hasDriftedFromPinnedUrl()) "$originTitle / ${title.ifBlank { url }}" else displayTitle

    /**
     * Marks this tab as stocked (pinned), optionally inside [targetFolderId],
     * capturing its current URL/title as the registered home if not already set.
     */
    fun pinTo(targetFolderId: Long? = null) {
        pinned = true
        folderId = targetFolderId
        if (pinnedUrl.isNullOrBlank() && !isNewTabUrl(url)) {
            pinnedUrl = url
        }
        if (pinnedTitle.isNullOrBlank() && title.isNotBlank()) {
            pinnedTitle = title
        }
    }

    /**
     * Moves this tab to unpinned Flow, optionally inside [targetFolderId],
     * clearing registered stock home metadata.
     */
    fun unpin(targetFolderId: Long? = null) {
        pinned = false
        folderId = targetFolderId
        pinnedUrl = null
        pinnedTitle = null
    }

    /**
     * True when this stocked (pinned) tab has navigated away from its
     * originally registered [pinnedUrl], matching desktop Arc's `/` + `−` state.
     */
    fun hasDriftedFromPinnedUrl(): Boolean {
        if (!pinned) return false
        val home = pinnedUrl?.takeIf { it.isNotBlank() && !isNewTabUrl(it) } ?: return false
        if (url.isBlank() || isNewTabUrl(url)) return false
        return normalizeComparableUrl(url) != normalizeComparableUrl(home)
    }
}

val FOLDER_COLOR_CHOICES = listOf(
    Color.rgb(0x7D, 0xA6, 0xF8), // Blue
    Color.rgb(0xEC, 0x72, 0xB8), // Pink
    Color.rgb(0xC7, 0x8A, 0xE2), // Lilac
    Color.rgb(0xAC, 0x94, 0xF4), // Purple
    Color.rgb(0x5D, 0x92, 0xC6), // Steel Blue
    Color.rgb(0x6C, 0xC7, 0xBD), // Teal
    Color.rgb(0xE0, 0x96, 0x6B), // Peach
    Color.rgb(0xD1, 0xB8, 0x66), // Gold
    Color.rgb(0x92, 0x92, 0x92)  // Gray
)

val DEFAULT_FOLDER_COLOR: Int = FOLDER_COLOR_CHOICES[0]

private val FOLDER_ANIMAL_NAMES = listOf(
    "Fox", "Otter", "Lynx", "Crow", "Koi", "Wren", "Puma", "Mink",
    "Wolf", "Bear", "Deer", "Hawk", "Owl", "Seal", "Frog", "Crab",
    "Duck", "Swan", "Moth", "Wasp", "Dove", "Lark", "Newt", "Toad",
    "Goat", "Hare", "Mole", "Vole", "Kiwi", "Ibex", "Oryx", "Pika"
)

fun pickRandomFolderName(existing: Collection<FolderData>): String {
    val used = existing.mapTo(HashSet()) { it.name.lowercase() }
    val candidates = FOLDER_ANIMAL_NAMES.filter { it.lowercase() !in used }
    return (if (candidates.isNotEmpty()) candidates else FOLDER_ANIMAL_NAMES).random()
}

fun pickDefaultFolderColor(existing: Collection<FolderData>): Int {
    val used = existing.mapTo(HashSet()) { it.color }
    val candidates = FOLDER_COLOR_CHOICES.filter { it !in used }
    return (if (candidates.isNotEmpty()) candidates else FOLDER_COLOR_CHOICES).first()
}

class FolderData(
    val id: Long,
    var name: String,
    var expanded: Boolean = true,
    var pinned: Boolean = true,
    var color: Int = DEFAULT_FOLDER_COLOR
)

class FavoriteData(
    var name: String,
    var url: String,
    var tabId: Long = -1L,
    var currentUrl: String = url,
    var currentTitle: String = name
) {
    val effectiveUrl: String
        get() = currentUrl.ifBlank { url }

    val displayTitle: String
        get() = currentTitle.ifBlank { name }
}

/** One visited page (title / url / epoch millis), newest first. */
class HistoryEntry(
    var title: String,
    var url: String,
    var time: Long
)

/** One archived tab: closed, but kept so it can be reopened as a tab. */
class ArchiveEntry(
    var title: String,
    var url: String,
    var time: Long
)

class SpaceData(
    val id: Long,
    var name: String,
    var color: Int,
    val tabs: MutableList<TabData> = mutableListOf(),
    val folders: MutableList<FolderData> = mutableListOf(),
    var activeTabId: Long = -1L
) {
    fun activeTab(): TabData? =
        tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
}

const val MIN_TEXT_ZOOM = 70
const val MAX_TEXT_ZOOM = 180
const val TEXT_ZOOM_STEP = 10
const val MAX_HISTORY_ENTRIES = 3000

const val SITE_PERM_LOCATION = "location"
const val SITE_PERM_CAMERA = "camera"
const val SITE_PERM_MICROPHONE = "microphone"

const val THEME_MODE_SYSTEM = "system"
const val THEME_MODE_DARK = "dark"
const val THEME_MODE_LIGHT = "light"

class BrowserState(
    val spaces: MutableList<SpaceData>,
    var currentSpaceId: Long,
    @Volatile var adBlock: Boolean = true,
    var darkMode: Boolean = false,
    var appThemeMode: String = THEME_MODE_SYSTEM,
    var backgroundPlayback: Boolean = true,
    var rightEdgeForwardGesture: Boolean = true,
    var autoCloseHours: Int = 24,
    var startupNewTabMinutes: Int = 15,
    var lastPausedAt: Long = 0L,
    var textZoom: Int = 100,
    val domainTextZooms: MutableMap<String, Int> = mutableMapOf(),
    val domainDesktopModes: MutableMap<String, Boolean> = mutableMapOf(),
    val domainDarkModes: MutableMap<String, Boolean> = mutableMapOf(),
    val sitePermissions: MutableMap<String, MutableMap<String, Boolean>> = mutableMapOf(),
    var searchEngine: String = "google",
    var desktopMode: Boolean = false,
    val favorites: MutableList<FavoriteData> = mutableListOf(),
    val history: MutableList<HistoryEntry> = mutableListOf(),
    val archive: MutableList<ArchiveEntry> = mutableListOf(),
    var activeFavoriteTabId: Long = -1L,
    internal var idSeq: Long = 1000L
) {
    /** 履歴変更を検知して不要な arch-history.json 書き直しを避けるための世代番号。 */
    internal var historyVersion: Long = 0L
        private set

    fun markHistoryModified() {
        historyVersion++
    }

    fun clearHistory() {
        history.clear()
        markHistoryModified()
    }

    init {
        ensureInvariants()
    }

    internal fun removeHistoryEntries(matches: (HistoryEntry) -> Boolean): List<HistoryEntry> {
        val removed = history.filter(matches)
        if (removed.isNotEmpty()) {
            history.removeAll(removed.toSet())
            markHistoryModified()
        }
        return removed
    }

    internal fun restoreHistoryEntries(removed: List<HistoryEntry>) {
        if (removed.isEmpty()) return
        history.addAll(removed)
        history.sortByDescending { it.time }
        if (history.size > MAX_HISTORY_ENTRIES) history.subList(MAX_HISTORY_ENTRIES, history.size).clear()
        markHistoryModified()
    }

    fun newId(): Long = idSeq++

    internal fun discardCommandBlank(targetId: Long): Long? {
        if (activeFavorite() != null) return null
        val source = currentSpace()
        val tab = source.activeTab() ?: return null
        if (source.tabs.size <= 1 || tab.id == targetId || tab.pinned || !isNewTabUrl(tab.url)) return null
        return removeTabFromSpace(source, tab)?.let { tab.id }
    }

    internal data class RemoveTabResult(
        val originalIndex: Int,
        val wasActiveInSpace: Boolean,
        val wasDisplayed: Boolean,
        val fallbackNewTab: TabData?,
        val nextDisplayedTab: TabData?
    )

    internal data class MoveFavoriteResult(
        val tab: TabData,
        val obsoleteWebViewTabId: Long?,
        val shouldDisplayTab: Boolean
    )

    /** WebView と履歴を維持するため、移動元の ID をタイルに引き継ぐ。 */
    internal fun moveTabToFavorite(
        tab: TabData,
        name: String,
        insertIndex: Int? = null
    ): FavoriteData? {
        val space = currentSpace()
        val index = space.tabs.indexOf(tab)
        if (index < 0) return null
        if (favorites.any { urlMatchesFavorite(tab.url, it.url) || it.url == tab.url }) return null
        val selected = space.activeTab() == tab
        val displayed = activeDisplayTabId() == tab.id
        space.tabs.removeAt(index)
        if (space.tabs.isEmpty()) space.tabs += TabData(newId(), NEW_TAB_URL, NEW_TAB_TITLE)
        if (selected) space.activeTabId = space.tabs[minOf(index, space.tabs.lastIndex)].id
        val favorite = FavoriteData(name, tab.url, tabId = tab.id)
        val pos = (insertIndex ?: favorites.size).coerceIn(0, favorites.size)
        favorites.add(pos, favorite)
        if (displayed) activeFavoriteTabId = favorite.tabId
        return favorite
    }

    /**
     * タイルを現在スペースのタブ（フロー／ストック／フォルダ）へ戻す。
     * 同一URLの既存タブがない場合は `fav.tabId` をそのまま引き継ぎ、WebView と履歴を維持する。
     */
    internal fun moveFavoriteToTab(
        fav: FavoriteData,
        pinned: Boolean = false,
        folderId: Long? = null,
        insertIndex: Int? = null,
        activateInSpace: Boolean = false,
        now: Long = System.currentTimeMillis()
    ): MoveFavoriteResult? {
        if (fav !in favorites) return null
        val sp = currentSpace()
        val wasActiveFav = activeFavoriteTabId == fav.tabId
        val existing = if (pinned || folderId != null) sp.tabs.firstOrNull { it.url == fav.url } else null
        val targetTab: TabData
        var obsoleteId: Long? = null

        if (existing != null) {
            targetTab = existing
            obsoleteId = fav.tabId
            if (pinned) existing.pinTo(folderId) else existing.unpin(folderId)
            if (folderId != null) {
                sp.tabs.remove(existing)
                sp.tabs += existing
            } else if (pinned && insertIndex != null) {
                val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null && it.id != existing.id }
                val unfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null && it.id != existing.id }.toMutableList()
                unfiledPinned.add(insertIndex.coerceIn(0, unfiledPinned.size), existing)
                val rest = sp.tabs.filter { !it.pinned }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedFolderTabs)
                sp.tabs.addAll(unfiledPinned)
                sp.tabs.addAll(rest)
            }
        } else {
            targetTab = TabData(
                id = fav.tabId,
                url = fav.effectiveUrl,
                title = fav.displayTitle,
                pinned = pinned,
                folderId = folderId,
                lastActiveTime = now,
                pinnedUrl = if (pinned) fav.url else null,
                pinnedTitle = if (pinned) fav.name else null
            )
            if (pinned && folderId == null) {
                val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null }
                val unfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null }.toMutableList()
                val pos = (insertIndex ?: unfiledPinned.size).coerceIn(0, unfiledPinned.size)
                unfiledPinned.add(pos, targetTab)
                val rest = sp.tabs.filter { !it.pinned }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedFolderTabs)
                sp.tabs.addAll(unfiledPinned)
                sp.tabs.addAll(rest)
            } else {
                sp.tabs += targetTab
            }
        }

        favorites.remove(fav)
        val shouldDisplay = wasActiveFav || activateInSpace
        if (shouldDisplay) {
            activeFavoriteTabId = -1L
            sp.activeTabId = targetTab.id
        } else if (sp.activeTab() == null) {
            sp.activeTabId = targetTab.id
        }
        return MoveFavoriteResult(
            tab = targetTab,
            obsoleteWebViewTabId = obsoleteId,
            shouldDisplayTab = shouldDisplay
        )
    }

    /**
     * スペースからタブを削除する。お気に入り表示中に裏のスペースタブを閉じた場合は
     * `activeFavoriteTabId` を壊さず、表示中の WebView も奪わない。
     */
    internal fun removeTabFromSpace(space: SpaceData, tab: TabData): RemoveTabResult? {
        val idx = space.tabs.indexOf(tab)
        if (idx < 0) return null
        val wasActiveInSpace = space.activeTab()?.id == tab.id
        val wasDisplayed = activeFavoriteTabId == -1L && currentSpaceId == space.id && wasActiveInSpace
        space.tabs.removeAt(idx)
        var fallback: TabData? = null
        var nextDisplayed: TabData? = null
        when {
            space.tabs.isEmpty() -> {
                val fresh = TabData(newId(), NEW_TAB_URL, NEW_TAB_TITLE)
                space.tabs += fresh
                space.activeTabId = fresh.id
                fallback = fresh
                if (wasDisplayed) nextDisplayed = fresh
            }
            wasActiveInSpace -> {
                val next = space.tabs[minOf(idx, space.tabs.lastIndex)]
                space.activeTabId = next.id
                if (wasDisplayed) nextDisplayed = next
            }
        }
        return RemoveTabResult(
            originalIndex = idx,
            wasActiveInSpace = wasActiveInSpace,
            wasDisplayed = wasDisplayed,
            fallbackNewTab = fallback,
            nextDisplayedTab = nextDisplayed
        )
    }

    /** 削除・アーカイブ直後の Undo 復元。表示を切り替えるべきときのみ true を返す。 */
    internal fun restoreTabToSpace(
        space: SpaceData,
        tab: TabData,
        originalIndex: Int,
        wasActiveInSpace: Boolean,
        wasDisplayed: Boolean,
        fallbackNewTab: TabData?
    ): Boolean {
        if (fallbackNewTab != null && isNewTabUrl(fallbackNewTab.url)) {
            space.tabs.remove(fallbackNewTab)
        }
        if (space.tabs.none { it.id == tab.id }) {
            val fid = tab.folderId
            if (fid != null) {
                val folder = space.folders.firstOrNull { it.id == fid }
                if (folder == null || folder.pinned != tab.pinned) {
                    tab.folderId = null
                }
            }
            space.tabs.add(originalIndex.coerceIn(0, space.tabs.size), tab)
        }
        if (wasActiveInSpace) {
            space.activeTabId = tab.id
        }
        if (wasDisplayed && currentSpaceId == space.id) {
            activeFavoriteTabId = -1L
            return true
        }
        return false
    }

    /**
     * 読み込み後・初期化後の不変条件を保証する：
     * - `idSeq` を全 space/folder/tab/favorite ID の最大値 + 1 以上へ自動引き上げ（ID衝突防止）
     * - `currentSpaceId` が存在しない場合は先頭スペースへ正規化
     * - 全お気に入りに一意な永続 `tabId` を割り当て
     */
    fun ensureInvariants() {
        var maxId = 0L
        for (sp in spaces) {
            if (sp.id > maxId) maxId = sp.id
            for (f in sp.folders) if (f.id > maxId) maxId = f.id
            for (t in sp.tabs) if (t.id > maxId) maxId = t.id
        }
        for (fav in favorites) {
            if (fav.tabId > maxId) maxId = fav.tabId
        }
        if (idSeq <= maxId) {
            idSeq = maxId + 1L
        }
        if (spaces.isNotEmpty() && spaces.none { it.id == currentSpaceId }) {
            currentSpaceId = spaces.first().id
        }
        ensureFavoriteTabIds()
    }

    /** 生存している全タブ ID（全スペースのタブ + 全お気に入り）を返す。 */
    fun allValidTabIds(): Set<Long> {
        val ids = HashSet<Long>()
        for (sp in spaces) {
            for (t in sp.tabs) ids += t.id
        }
        for (fav in favorites) {
            if (fav.tabId > 0L) ids += fav.tabId
        }
        return ids
    }

    /** Guarantees every favorite tile owns a unique persistent tab ID. */
    fun ensureFavoriteTabIds() {
        val used = mutableSetOf<Long>()
        for (sp in spaces) {
            for (t in sp.tabs) used += t.id
        }
        for (f in favorites) {
            if (f.tabId <= 0L || f.tabId in used) {
                var candidate = newId()
                while (candidate in used) candidate = newId()
                f.tabId = candidate
            }
            used += f.tabId
            if (f.currentUrl.isBlank()) f.currentUrl = f.url
            if (f.currentTitle.isBlank()) f.currentTitle = f.name
        }
        if (activeFavoriteTabId > 0L && favorites.none { it.tabId == activeFavoriteTabId }) {
            activeFavoriteTabId = -1L
        }
    }

    fun activeFavorite(): FavoriteData? =
        if (activeFavoriteTabId > 0L) favorites.firstOrNull { it.tabId == activeFavoriteTabId } else null

    fun findFavoriteByTabId(tabId: Long): FavoriteData? =
        if (tabId > 0L) favorites.firstOrNull { it.tabId == tabId } else null

    fun activeDisplayUrl(): String? =
        activeFavorite()?.effectiveUrl ?: currentSpace().activeTab()?.url

    fun activeDisplayTitle(): String? =
        activeFavorite()?.displayTitle ?: currentSpace().activeTab()?.displayTitle

    fun activeDisplayTabId(): Long? =
        activeFavorite()?.tabId ?: currentSpace().activeTab()?.id

    /** Effective zoom for [url]: per-domain override if present, otherwise default [textZoom]. */
    fun effectiveTextZoomForUrl(url: String?): Int {
        val domain = normalizeZoomDomain(url) ?: return textZoom.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        return (domainTextZooms[domain] ?: textZoom).coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
    }

    /** Explicit per-domain zoom for [url], or null if using the default [textZoom]. */
    fun domainTextZoomForUrl(url: String?): Int? {
        val domain = normalizeZoomDomain(url) ?: return null
        return domainTextZooms[domain]?.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
    }

    /** True when [url]'s domain has a saved custom zoom override. */
    fun hasCustomDomainZoom(url: String?): Boolean = domainTextZoomForUrl(url) != null

    /**
     * Sets the zoom level for [url]'s domain. If the clamped value equals the
     * default [textZoom], any domain override is removed so the map stays clean.
     */
    fun setDomainTextZoom(url: String?, zoom: Int): Boolean {
        val domain = normalizeZoomDomain(url) ?: return false
        val clamped = zoom.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        if (clamped == textZoom) {
            domainTextZooms.remove(domain)
        } else {
            domainTextZooms[domain] = clamped
        }
        return true
    }

    /** Removes the per-domain zoom override for [url], reverting to [textZoom]. */
    fun resetDomainTextZoom(url: String?): Boolean {
        val domain = normalizeZoomDomain(url) ?: return false
        return domainTextZooms.remove(domain) != null
    }

    /** Updates the default zoom and removes redundant per-domain overrides matching it. */
    fun setDefaultTextZoom(zoom: Int) {
        textZoom = zoom.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        domainTextZooms.entries.removeAll { it.value == textZoom }
    }

    /** Clears all per-domain zoom overrides and returns how many were removed. */
    fun clearAllDomainTextZooms(): Int {
        val count = domainTextZooms.size
        domainTextZooms.clear()
        return count
    }

    /** Effective desktop mode for [url]: per-domain override if present, otherwise global [desktopMode]. */
    fun isDesktopModeForUrl(url: String?): Boolean {
        val domain = normalizeZoomDomain(url) ?: return desktopMode
        return domainDesktopModes[domain] ?: desktopMode
    }

    /** Toggles desktop mode for [url]'s domain, pruning when it matches global [desktopMode]. */
    fun toggleDomainDesktopMode(url: String?): Boolean? {
        val domain = normalizeZoomDomain(url) ?: return null
        val next = !isDesktopModeForUrl(url)
        if (next == desktopMode) {
            domainDesktopModes.remove(domain)
        } else {
            domainDesktopModes[domain] = next
        }
        return next
    }

    /** Updates global desktop mode and removes redundant per-domain overrides matching it. */
    fun setDefaultDesktopMode(enabled: Boolean) {
        desktopMode = enabled
        domainDesktopModes.entries.removeAll { it.value == enabled }
    }

    /** Effective Web dark mode for [url]: per-domain override if present, otherwise global [darkMode]. */
    fun isDarkModeForUrl(url: String?): Boolean {
        val domain = normalizeZoomDomain(url) ?: return darkMode
        return domainDarkModes[domain] ?: darkMode
    }

    /** Explicit per-domain dark mode override for [url], or null if following global [darkMode]. */
    fun domainDarkModeForUrl(url: String?): Boolean? {
        val domain = normalizeZoomDomain(url) ?: return null
        return domainDarkModes[domain]
    }

    /** Toggles Web dark mode for [url]'s domain, pruning when it matches global [darkMode]. */
    fun toggleDomainDarkMode(url: String?): Boolean? {
        val domain = normalizeZoomDomain(url) ?: return null
        val next = !isDarkModeForUrl(url)
        if (next == darkMode) {
            domainDarkModes.remove(domain)
        } else {
            domainDarkModes[domain] = next
        }
        return next
    }

    /** Updates global Web dark mode and removes redundant per-domain overrides matching it. */
    fun setDefaultDarkMode(enabled: Boolean) {
        darkMode = enabled
        domainDarkModes.entries.removeAll { it.value == enabled }
    }

    /** Newest first; a reload of the newest entry just refreshes it. */
    fun addHistory(title: String, url: String, time: Long) {
        val last = history.firstOrNull()
        if (last != null && last.url == url) {
            last.title = title
            last.time = time
        } else {
            history.add(0, HistoryEntry(title, url, time))
        }
        while (history.size > MAX_HISTORY_ENTRIES) history.removeAt(history.lastIndex)
        markHistoryModified()
    }

    fun getSitePermission(host: String?, permissionKey: String): Boolean? {
        val key = host?.trim()?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: return null
        return sitePermissions[key]?.get(permissionKey)
    }

    fun setSitePermission(host: String?, permissionKey: String, granted: Boolean) {
        val key = host?.trim()?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: return
        sitePermissions.getOrPut(key) { mutableMapOf() }[permissionKey] = granted
    }

    fun removeSitePermission(host: String, permissionKey: String? = null) {
        val key = host.trim().lowercase().removePrefix("www.")
        if (permissionKey == null) {
            sitePermissions.remove(key)
        } else {
            sitePermissions[key]?.remove(permissionKey)
            if (sitePermissions[key].isNullOrEmpty()) sitePermissions.remove(key)
        }
    }

    fun clearAllSitePermissions() {
        sitePermissions.clear()
    }

    /** Newest first, capped; the oldest fall off. */
    fun addArchive(title: String, url: String, time: Long) {
        archive.add(0, ArchiveEntry(title, url, time))
        while (archive.size > 100) archive.removeAt(archive.lastIndex)
    }

    fun currentSpace(): SpaceData =
        spaces.firstOrNull { it.id == currentSpaceId } ?: spaces.first()

    /** True when [url] matches any favorite tile (root host or specific path prefix). */
    fun isFavoriteUrl(url: String): Boolean =
        favorites.any { urlMatchesFavorite(url, it.url) }

    /**
     * Whether opening the app at [now] should show a fresh new-tab search
     * screen instead of resuming the previous page.
     * - [isViewIntent] == true      : never intercept external URL opens
     * - [startupNewTabMinutes] < 0  : disabled (always resume previous page)
     * - [startupNewTabMinutes] == 0 : always open a new-tab search screen
     * - [startupNewTabMinutes] > 0  : open a new-tab search screen on a cold
     *   start after a previous session ([isColdStart] && [hasPriorSession]),
     *   or on a warm resume once at least that many minutes have elapsed
     *   since [lastPausedAt].
     */
    fun shouldOpenStartupNewTab(
        now: Long,
        isViewIntent: Boolean = false,
        isColdStart: Boolean = false,
        hasPriorSession: Boolean = lastPausedAt > 0L
    ): Boolean {
        if (isViewIntent) return false
        val minutes = startupNewTabMinutes
        if (minutes < 0) return false
        if (minutes == 0) return true
        if (isColdStart && hasPriorSession) return true
        if (lastPausedAt <= 0L) return false
        return (now - lastPausedAt) >= minutes.toLong() * 60_000L
    }

    fun toJson(): JSONObject = serializeBrowserState(this)

    companion object {
        private fun defaultFavorites(): MutableList<FavoriteData> = mutableListOf(
            FavoriteData("YouTube", "https://www.youtube.com/"),
            FavoriteData("Gmail", "https://mail.google.com/"),
            FavoriteData("Gemini", "https://gemini.google.com/"),
            FavoriteData("Muse", "https://claude.ai/")
        )

        /** Clean first-run state for end users: opens directly onto the Arc-style Command Bar. */
        fun defaults(): BrowserState {
            val main = SpaceData(1L, "Main", 0xFF5B8CFF.toInt())
            main.tabs += TabData(2L, NEW_TAB_URL, NEW_TAB_TITLE)
            main.activeTabId = 2L
            return BrowserState(
                mutableListOf(main), 1L,
                adBlock = true, darkMode = false,
                favorites = defaultFavorites(), idSeq = 100L
            )
        }

        /** Deterministic multi-tab seed used by instrumentation tests (via EXTRA_SEED_FOR_TEST). */
        fun seedForTest(): BrowserState {
            val main = SpaceData(1L, "Main", 0xFF5B8CFF.toInt())
            main.tabs += TabData(2L, "https://github.com/tndd/arch", "/ tndd/arch: A…", pinned = true)
            main.tabs += TabData(3L, "https://www.google.com/search?q=github+orion", "github orion -…")
            main.tabs += TabData(4L, "https://www.moonofalabama.org/", "Moon of Alaba…")
            main.tabs += TabData(5L, "https://www.google.com/", "google - Googl…")
            main.tabs += TabData(6L, "https://github.com/ZigaoWang/zigzag", "ZigaoWang/zig…")
            main.activeTabId = 4L
            return BrowserState(
                mutableListOf(main), 1L,
                adBlock = true, darkMode = false,
                favorites = defaultFavorites(), idSeq = 100L
            )
        }

        fun fromJson(root: JSONObject): BrowserState? = deserializeBrowserState(root)
    }
}

/**
 * Returns true when [tabUrl] represents a page covered by favorite tile [favUrl]:
 * - Hosts are compared case-insensitively with leading `www.` / `m.` stripped.
 * - If the favorite points at the site root (`""` or `"/"`), any page on the
 *   same host matches (so redirects like `mail.google.com/mail/u/0/#inbox` or
 *   `m.youtube.com/watch?v=...` still match the tile instead of duplicating).
 * - If the favorite points at a specific path (e.g. `github.com/tndd/arch`),
 *   only that exact path or subpaths under it match (so `github.com/other/repo`
 *   stays visible as a regular tab).
 */
fun urlMatchesFavorite(tabUrl: String, favUrl: String): Boolean {
    if (tabUrl.isBlank() || favUrl.isBlank() || isNewTabUrl(tabUrl)) return false
    fun stripHostPrefix(host: String): String {
        val noWww = host.removePrefix("www.")
        // m.com のような2ラベルドメイン本体を削らないよう、ドットが2つ以上ある場合のみ m. を除去する。
        return if (noWww.startsWith("m.") && noWww.count { it == '.' } >= 2) noWww.removePrefix("m.") else noWww
    }
    val tabHost = UrlPolicy.extractHost(tabUrl)?.let(::stripHostPrefix) ?: return false
    val favHost = UrlPolicy.extractHost(favUrl)?.let(::stripHostPrefix) ?: return false
    if (tabHost.isEmpty() || favHost.isEmpty() || tabHost != favHost) return false
    val tabUri = try { java.net.URI(tabUrl) } catch (_: Exception) { null }
    val favUri = try { java.net.URI(favUrl) } catch (_: Exception) { null }
    val favPath = (favUri?.path ?: favUrl.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')).trimEnd('/')
    if (favPath.isEmpty()) return true
    val tabPath = (tabUri?.path ?: tabUrl.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')).trimEnd('/')
    return tabPath == favPath || tabPath.startsWith("$favPath/")
}

/**
 * Extracts a normalized domain key for per-domain settings (lowercase host
 * without leading `www.`). Returns null for non-HTTP(S) / internal URLs.
 */
fun normalizeZoomDomain(url: String?): String? {
    if (url.isNullOrBlank() || isNewTabUrl(url)) return null
    val trimmed = url.trim()
    val scheme = trimmed.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return null
    return UrlPolicy.normalizeDomainKey(trimmed)
}

/**
 * Normalizes a URL for equality checks between a stocked tab's live URL and its
 * registered [TabData.pinnedUrl]: lowercases scheme/host and strips a lone
 * trailing slash, while preserving path/query/fragment differences.
 */
fun normalizeComparableUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return try {
        val uri = java.net.URI(trimmed)
        val scheme = uri.scheme?.lowercase() ?: return trimmed.trimEnd('/')
        val host = uri.host?.lowercase() ?: return trimmed.trimEnd('/')
        val port = if (uri.port > 0 &&
            !((scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443))
        ) ":${uri.port}" else ""
        val path = (uri.rawPath ?: "").trimEnd('/')
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        val frag = uri.rawFragment?.let { "#$it" } ?: ""
        "$scheme://$host$port$path$query$frag"
    } catch (_: Exception) {
        trimmed.trimEnd('/')
    }
}
