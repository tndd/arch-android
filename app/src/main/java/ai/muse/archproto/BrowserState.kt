package ai.muse.archproto

import android.graphics.Color
import org.json.JSONArray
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
    var pinnedTitle: String? = if (pinned && title.isNotBlank()) title else null,
    var incognito: Boolean = false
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
     * True when this stocked (pinned) tab has navigated away from its
     * originally registered [pinnedUrl], matching desktop Arc's `/` + `−` state.
     */
    fun hasDriftedFromPinnedUrl(): Boolean {
        if (!pinned || incognito) return false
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

/** Domain-to-space automatic routing rule (Arc's Air Traffic Control). */
class AirTrafficRule(
    var domainPattern: String,
    var spaceId: Long
)

class BrowserState(
    val spaces: MutableList<SpaceData>,
    var currentSpaceId: Long,
    var adBlock: Boolean = true,
    var darkMode: Boolean = false,
    var backgroundPlayback: Boolean = true,
    var autoCloseHours: Int = 24,
    var startupNewTabMinutes: Int = 15,
    var lastPausedAt: Long = 0L,
    var textZoom: Int = 100,
    val domainTextZooms: MutableMap<String, Int> = mutableMapOf(),
    val adBlockDisabledDomains: MutableSet<String> = mutableSetOf(),
    val domainDesktopModes: MutableMap<String, Boolean> = mutableMapOf(),
    val airTrafficRules: MutableList<AirTrafficRule> = mutableListOf(),
    var searchEngine: String = "google",
    var desktopMode: Boolean = false,
    val favorites: MutableList<FavoriteData> = mutableListOf(),
    val history: MutableList<HistoryEntry> = mutableListOf(),
    val archive: MutableList<ArchiveEntry> = mutableListOf(),
    var activeFavoriteTabId: Long = -1L,
    private var idSeq: Long = 1000L
) {
    init {
        ensureFavoriteTabIds()
    }

    fun newId(): Long = idSeq++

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

    /**
     * Resolves the target space ID for [url] based on [airTrafficRules].
     * Picks the longest (most specific) matching domain pattern whose space still exists.
     */
    fun resolveAirTrafficSpaceId(url: String?): Long? {
        if (url.isNullOrBlank()) return null
        val validSpaceIds = spaces.mapTo(HashSet()) { it.id }
        return airTrafficRules
            .filter { it.spaceId in validSpaceIds && airTrafficMatches(url, it.domainPattern) }
            .maxByOrNull { it.domainPattern.length }
            ?.spaceId
    }

    /** Adds or updates an Air Traffic Control routing rule after normalizing [rawPattern]. */
    fun setAirTrafficRule(rawPattern: String, spaceId: Long): Boolean {
        val pattern = normalizeAirTrafficPattern(rawPattern) ?: return false
        if (spaces.none { it.id == spaceId }) return false
        val existing = airTrafficRules.firstOrNull { it.domainPattern == pattern }
        if (existing != null) {
            existing.spaceId = spaceId
        } else {
            airTrafficRules += AirTrafficRule(pattern, spaceId)
        }
        return true
    }

    /** Removes the Air Traffic Control rule matching [domainPattern]. */
    fun removeAirTrafficRule(domainPattern: String): Boolean {
        val norm = normalizeAirTrafficPattern(domainPattern) ?: domainPattern.trim().lowercase()
        return airTrafficRules.removeAll { it.domainPattern == norm }
    }

    /** Drops any Air Traffic Control rules pointing to deleted spaces. */
    fun pruneOrphanedAirTrafficRules(): Int {
        val validSpaceIds = spaces.mapTo(HashSet()) { it.id }
        val before = airTrafficRules.size
        airTrafficRules.removeAll { it.spaceId !in validSpaceIds }
        return before - airTrafficRules.size
    }

    /** True when ad blocking should apply to [url] (global ON and domain not allowlisted). */
    fun isAdBlockEnabledForUrl(url: String?): Boolean {
        if (!adBlock) return false
        val domain = normalizeZoomDomain(url) ?: return true
        return domain !in adBlockDisabledDomains
    }

    /** Toggles ad-blocking exception for [url]'s domain. Returns new effective enabled state, or null for non-HTTP URLs. */
    fun toggleDomainAdBlock(url: String?): Boolean? {
        val domain = normalizeZoomDomain(url) ?: return null
        return if (domain in adBlockDisabledDomains) {
            adBlockDisabledDomains.remove(domain)
            true
        } else {
            adBlockDisabledDomains.add(domain)
            false
        }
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

    /** Newest first; a reload of the newest entry just refreshes it. */
    fun addHistory(title: String, url: String, time: Long) {
        val last = history.firstOrNull()
        if (last != null && last.url == url) {
            last.title = title
            last.time = time
        } else {
            history.add(0, HistoryEntry(title, url, time))
        }
        while (history.size > 200) history.removeAt(history.lastIndex)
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

    fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("currentSpaceId", currentSpaceId)
        root.put("adBlock", adBlock)
        root.put("darkMode", darkMode)
        root.put("backgroundPlayback", backgroundPlayback)
        root.put("autoCloseHours", autoCloseHours)
        root.put("startupNewTabMinutes", startupNewTabMinutes)
        root.put("lastPausedAt", lastPausedAt)
        root.put("textZoom", textZoom)
        if (domainTextZooms.isNotEmpty()) {
            val zoomsObj = JSONObject()
            for ((domain, zoom) in domainTextZooms) {
                zoomsObj.put(domain, zoom)
            }
            root.put("domainTextZooms", zoomsObj)
        }
        if (adBlockDisabledDomains.isNotEmpty()) {
            val arr = JSONArray()
            for (d in adBlockDisabledDomains.sorted()) arr.put(d)
            root.put("adBlockDisabledDomains", arr)
        }
        if (domainDesktopModes.isNotEmpty()) {
            val obj = JSONObject()
            for ((domain, enabled) in domainDesktopModes) obj.put(domain, enabled)
            root.put("domainDesktopModes", obj)
        }
        if (airTrafficRules.isNotEmpty()) {
            val arr = JSONArray()
            for (r in airTrafficRules) {
                val ro = JSONObject()
                ro.put("domainPattern", r.domainPattern)
                ro.put("spaceId", r.spaceId)
                arr.put(ro)
            }
            root.put("airTrafficRules", arr)
        }
        root.put("searchEngine", searchEngine)
        root.put("desktopMode", desktopMode)
        if (activeFavoriteTabId > 0L) root.put("activeFavoriteTabId", activeFavoriteTabId)
        root.put("idSeq", idSeq)
        val histArr = JSONArray()
        for (h in history) {
            val ho = JSONObject()
            ho.put("title", h.title)
            ho.put("url", h.url)
            ho.put("time", h.time)
            histArr.put(ho)
        }
        root.put("history", histArr)
        val archArr = JSONArray()
        for (a in archive) {
            val ao = JSONObject()
            ao.put("title", a.title)
            ao.put("url", a.url)
            ao.put("time", a.time)
            archArr.put(ao)
        }
        root.put("archive", archArr)
        val favsArr = JSONArray()
        for (f in favorites) {
            val fo = JSONObject()
            fo.put("name", f.name)
            fo.put("url", f.url)
            if (f.tabId > 0L) fo.put("tabId", f.tabId)
            if (f.currentUrl.isNotBlank() && f.currentUrl != f.url) fo.put("currentUrl", f.currentUrl)
            if (f.currentTitle.isNotBlank() && f.currentTitle != f.name) fo.put("currentTitle", f.currentTitle)
            favsArr.put(fo)
        }
        root.put("favorites", favsArr)
        val spacesArr = JSONArray()
        for (s in spaces) {
            val so = JSONObject()
            so.put("id", s.id)
            so.put("name", s.name)
            so.put("color", s.color)
            val persistedTabs = s.tabs.filter { !it.incognito }
            val persistedActiveId = if (persistedTabs.any { it.id == s.activeTabId }) {
                s.activeTabId
            } else {
                persistedTabs.firstOrNull()?.id ?: -1L
            }
            so.put("activeTabId", persistedActiveId)
            val tabsArr = JSONArray()
            for (t in persistedTabs) {
                val to = JSONObject()
                to.put("id", t.id)
                to.put("url", t.url)
                to.put("title", t.title)
                to.put("pinned", t.pinned)
                if (t.folderId != null) to.put("folderId", t.folderId!!)
                else to.put("folderId", JSONObject.NULL)
                if (t.lastActiveTime > 0L) to.put("lastActiveTime", t.lastActiveTime)
                if (!t.customTitle.isNullOrBlank()) to.put("customTitle", t.customTitle!!)
                if (!t.pinnedUrl.isNullOrBlank()) to.put("pinnedUrl", t.pinnedUrl!!)
                if (!t.pinnedTitle.isNullOrBlank()) to.put("pinnedTitle", t.pinnedTitle!!)
                tabsArr.put(to)
            }
            so.put("tabs", tabsArr)
            val foldersArr = JSONArray()
            for (f in s.folders) {
                val fo = JSONObject()
                fo.put("id", f.id)
                fo.put("name", f.name)
                fo.put("expanded", f.expanded)
                fo.put("pinned", f.pinned)
                fo.put("color", f.color)
                foldersArr.put(fo)
            }
            so.put("folders", foldersArr)
            spacesArr.put(so)
        }
        root.put("spaces", spacesArr)
        return root
    }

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

        fun fromJson(root: JSONObject): BrowserState? {
            return try {
                val spaces = mutableListOf<SpaceData>()
                val legacyFavorites = mutableListOf<FavoriteData>()
                val arr = root.getJSONArray("spaces")
                for (i in 0 until arr.length()) {
                    val so = arr.getJSONObject(i)
                    val space = SpaceData(
                        id = so.getLong("id"),
                        name = so.optString("name", "Space"),
                        color = so.optInt("color", Color.rgb(0x5B, 0x8C, 0xFF)),
                        activeTabId = so.optLong("activeTabId", -1L)
                    )
                    val tabsArr = so.optJSONArray("tabs") ?: JSONArray()
                    for (j in 0 until tabsArr.length()) {
                        val to = tabsArr.getJSONObject(j)
                        val tabUrl = to.optString("url", "about:blank")
                        val tabTitle = to.optString("title", "")
                        val isPinned = to.optBoolean("pinned", false)
                        val rawPinnedUrl = to.optString("pinnedUrl", "").takeIf { it.isNotBlank() }
                        val rawPinnedTitle = to.optString("pinnedTitle", "").takeIf { it.isNotBlank() }
                        space.tabs += TabData(
                            id = to.getLong("id"),
                            url = tabUrl,
                            title = tabTitle,
                            pinned = isPinned,
                            folderId = if (to.isNull("folderId")) null else to.optLong("folderId"),
                            lastActiveTime = to.optLong("lastActiveTime", 0L),
                            customTitle = to.optString("customTitle", "").takeIf { it.isNotBlank() },
                            pinnedUrl = rawPinnedUrl ?: if (isPinned && !isNewTabUrl(tabUrl)) tabUrl else null,
                            pinnedTitle = rawPinnedTitle ?: if (isPinned && tabTitle.isNotBlank()) tabTitle else null
                        )
                    }
                    val foldersArr = so.optJSONArray("folders") ?: JSONArray()
                    for (j in 0 until foldersArr.length()) {
                        val fo = foldersArr.getJSONObject(j)
                        space.folders += FolderData(
                            id = fo.getLong("id"),
                            name = fo.optString("name", "Folder"),
                            expanded = fo.optBoolean("expanded", true),
                            pinned = fo.optBoolean("pinned", false),
                            color = fo.optInt("color", DEFAULT_FOLDER_COLOR)
                        )
                    }
                    // Repair any orphaned or section-mismatched folderId links so tabs never vanish.
                    val folderPinnedById = space.folders.associate { it.id to it.pinned }
                    for (t in space.tabs) {
                        val fid = t.folderId ?: continue
                        val folderPinned = folderPinnedById[fid]
                        if (folderPinned == null || folderPinned != t.pinned) {
                            t.folderId = null
                        }
                    }
                    val favsArr = so.optJSONArray("favorites") ?: JSONArray()
                    for (j in 0 until favsArr.length()) {
                        val fo = favsArr.getJSONObject(j)
                        val url = fo.optString("url", "")
                        if (url.isNotEmpty() && legacyFavorites.none { it.url == url }) {
                            legacyFavorites += FavoriteData(fo.optString("name", ""), url)
                        }
                    }
                    spaces += space
                }
                if (spaces.isEmpty()) return null
                val history = mutableListOf<HistoryEntry>()
                val histArr = root.optJSONArray("history") ?: JSONArray()
                for (i in 0 until histArr.length()) {
                    val ho = histArr.getJSONObject(i)
                    history += HistoryEntry(
                        ho.optString("title", ""),
                        ho.optString("url", ""),
                        ho.optLong("time", 0L)
                    )
                }
                val archive = mutableListOf<ArchiveEntry>()
                val archArr = root.optJSONArray("archive") ?: JSONArray()
                for (i in 0 until archArr.length()) {
                    val ao = archArr.getJSONObject(i)
                    archive += ArchiveEntry(
                        ao.optString("title", ""),
                        ao.optString("url", ""),
                        ao.optLong("time", 0L)
                    )
                }
                val rootFavsArr = root.optJSONArray("favorites")
                val favorites = if (rootFavsArr != null) {
                    val list = mutableListOf<FavoriteData>()
                    for (i in 0 until rootFavsArr.length()) {
                        val fo = rootFavsArr.getJSONObject(i)
                        val favName = fo.optString("name", "")
                        val favUrl = fo.optString("url", "")
                        list += FavoriteData(
                            name = favName,
                            url = favUrl,
                            tabId = fo.optLong("tabId", -1L),
                            currentUrl = fo.optString("currentUrl", "").ifBlank { favUrl },
                            currentTitle = fo.optString("currentTitle", "").ifBlank { favName }
                        )
                    }
                    list
                } else {
                    legacyFavorites
                }
                val closeHours = when {
                    root.has("autoCloseHours") -> root.optInt("autoCloseHours", 24)
                    root.has("autoArchiveHours") -> root.optInt("autoArchiveHours", 24)
                    else -> if (root.optBoolean("autoArchive", true)) 24 else 0
                }
                val defaultZoom = root.optInt("textZoom", 100).coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
                val domainZooms = mutableMapOf<String, Int>()
                val zoomsObj = root.optJSONObject("domainTextZooms")
                if (zoomsObj != null) {
                    val keys = zoomsObj.keys()
                    while (keys.hasNext()) {
                        val rawKey = keys.next()
                        val key = rawKey.trim().lowercase().removePrefix("www.")
                        if (key.isNotEmpty()) {
                            val z = zoomsObj.optInt(rawKey, defaultZoom).coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
                            if (z != defaultZoom) domainZooms[key] = z
                        }
                    }
                }
                val adBlockDisabled = mutableSetOf<String>()
                val adArr = root.optJSONArray("adBlockDisabledDomains")
                if (adArr != null) {
                    for (i in 0 until adArr.length()) {
                        val d = adArr.optString(i, "").trim().lowercase().removePrefix("www.")
                        if (d.isNotEmpty()) adBlockDisabled += d
                    }
                }
                val defaultDesktop = root.optBoolean("desktopMode", false)
                val desktopOverrides = mutableMapOf<String, Boolean>()
                val desktopObj = root.optJSONObject("domainDesktopModes")
                if (desktopObj != null) {
                    val keys = desktopObj.keys()
                    while (keys.hasNext()) {
                        val rawKey = keys.next()
                        val key = rawKey.trim().lowercase().removePrefix("www.")
                        if (key.isNotEmpty()) {
                            val v = desktopObj.optBoolean(rawKey, defaultDesktop)
                            if (v != defaultDesktop) desktopOverrides[key] = v
                        }
                    }
                }
                val validSpaceIds = spaces.mapTo(HashSet()) { it.id }
                val atcRules = mutableListOf<AirTrafficRule>()
                val atcArr = root.optJSONArray("airTrafficRules")
                if (atcArr != null) {
                    for (i in 0 until atcArr.length()) {
                        val ro = atcArr.optJSONObject(i) ?: continue
                        val pattern = normalizeAirTrafficPattern(ro.optString("domainPattern", "")) ?: continue
                        val sid = ro.optLong("spaceId", -1L)
                        if (sid in validSpaceIds && atcRules.none { it.domainPattern == pattern }) {
                            atcRules += AirTrafficRule(pattern, sid)
                        }
                    }
                }
                BrowserState(
                    spaces = spaces,
                    currentSpaceId = root.optLong("currentSpaceId", spaces.first().id),
                    adBlock = root.optBoolean("adBlock", true),
                    darkMode = root.optBoolean("darkMode", false),
                    backgroundPlayback = root.optBoolean("backgroundPlayback", true),
                    autoCloseHours = closeHours,
                    startupNewTabMinutes = root.optInt("startupNewTabMinutes", 15),
                    lastPausedAt = root.optLong("lastPausedAt", 0L),
                    textZoom = defaultZoom,
                    domainTextZooms = domainZooms,
                    adBlockDisabledDomains = adBlockDisabled,
                    domainDesktopModes = desktopOverrides,
                    airTrafficRules = atcRules,
                    searchEngine = root.optString("searchEngine", "google"),
                    desktopMode = defaultDesktop,
                    favorites = favorites,
                    history = history,
                    archive = archive,
                    activeFavoriteTabId = root.optLong("activeFavoriteTabId", -1L),
                    idSeq = root.optLong("idSeq", 1000L)
                )
            } catch (e: Exception) {
                null
            }
        }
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
    val tabUri = try { java.net.URI(tabUrl) } catch (_: Exception) { return false }
    val favUri = try { java.net.URI(favUrl) } catch (_: Exception) { return false }
    val tabHost = tabUri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return false
    val favHost = favUri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return false
    if (tabHost.isEmpty() || favHost.isEmpty() || tabHost != favHost) return false
    val favPath = (favUri.path ?: "").trimEnd('/')
    if (favPath.isEmpty()) return true
    val tabPath = (tabUri.path ?: "").trimEnd('/')
    return tabPath == favPath || tabPath.startsWith("$favPath/")
}

/**
 * Extracts a normalized domain key for per-domain text zoom (lowercase host
 * without leading `www.`). Returns null for non-HTTP(S) / internal URLs.
 */
fun normalizeZoomDomain(url: String?): String? {
    if (url.isNullOrBlank() || isNewTabUrl(url)) return null
    val trimmed = url.trim()
    val scheme = trimmed.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return null
    val rawHost = try {
        java.net.URI(trimmed).host
    } catch (_: Exception) {
        // Fallback for URLs with unencoded characters in path/query/fragment.
        trimmed.substringAfter("://")
            .substringBefore("/")
            .substringBefore("?")
            .substringBefore("#")
            .substringAfter("@")
            .substringBefore(":")
    }
    return rawHost?.trim()?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
}

/**
 * Normalizes a user-entered Air Traffic Control domain pattern (accepts bare
 * domains like `github.com`, wildcard `*.github.com`, or full URLs).
 */
fun normalizeAirTrafficPattern(raw: String): String? {
    val trimmed = raw.trim().lowercase()
    if (trimmed.isEmpty()) return null
    val withoutWildcard = if (trimmed.contains("://")) {
        val scheme = trimmed.substringBefore("://")
        val rest = trimmed.substringAfter("://").removePrefix("*.")
        "$scheme://$rest"
    } else {
        "https://${trimmed.removePrefix("*.")}"
    }
    val host = normalizeZoomDomain(withoutWildcard) ?: return null
    val cleaned = host.removePrefix("*.").removePrefix("www.").trim('.')
    if (cleaned.isEmpty() || cleaned.contains(' ') || !cleaned.contains('.')) return null
    return cleaned
}

/** Returns true when [url]'s host equals [pattern] or is a subdomain of it. */
fun airTrafficMatches(url: String, pattern: String): Boolean {
    val host = normalizeZoomDomain(url) ?: return false
    val normPattern = normalizeAirTrafficPattern(pattern) ?: return false
    return host == normPattern || host.endsWith(".$normPattern")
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
