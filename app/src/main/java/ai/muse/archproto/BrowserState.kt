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
    var customTitle: String? = null
) {
    val displayTitle: String
        get() = customTitle?.takeIf { it.isNotBlank() } ?: title.ifBlank { url }
}

class FolderData(
    val id: Long,
    var name: String,
    var expanded: Boolean = true
)

class FavoriteData(
    var name: String,
    var url: String
)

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
    var searchEngine: String = "google",
    var desktopMode: Boolean = false,
    val favorites: MutableList<FavoriteData> = mutableListOf(),
    val history: MutableList<HistoryEntry> = mutableListOf(),
    val archive: MutableList<ArchiveEntry> = mutableListOf(),
    private var idSeq: Long = 1000L
) {
    fun newId(): Long = idSeq++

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
        root.put("searchEngine", searchEngine)
        root.put("desktopMode", desktopMode)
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
            favsArr.put(fo)
        }
        root.put("favorites", favsArr)
        val spacesArr = JSONArray()
        for (s in spaces) {
            val so = JSONObject()
            so.put("id", s.id)
            so.put("name", s.name)
            so.put("color", s.color)
            so.put("activeTabId", s.activeTabId)
            val tabsArr = JSONArray()
            for (t in s.tabs) {
                val to = JSONObject()
                to.put("id", t.id)
                to.put("url", t.url)
                to.put("title", t.title)
                to.put("pinned", t.pinned)
                if (t.folderId != null) to.put("folderId", t.folderId!!)
                else to.put("folderId", JSONObject.NULL)
                if (t.lastActiveTime > 0L) to.put("lastActiveTime", t.lastActiveTime)
                if (!t.customTitle.isNullOrBlank()) to.put("customTitle", t.customTitle!!)
                tabsArr.put(to)
            }
            so.put("tabs", tabsArr)
            val foldersArr = JSONArray()
            for (f in s.folders) {
                val fo = JSONObject()
                fo.put("id", f.id)
                fo.put("name", f.name)
                fo.put("expanded", f.expanded)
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
                        space.tabs += TabData(
                            id = to.getLong("id"),
                            url = to.optString("url", "about:blank"),
                            title = to.optString("title", ""),
                            pinned = to.optBoolean("pinned", false),
                            folderId = if (to.isNull("folderId")) null else to.optLong("folderId"),
                            lastActiveTime = to.optLong("lastActiveTime", 0L),
                            customTitle = to.optString("customTitle", "").takeIf { it.isNotBlank() }
                        )
                    }
                    val foldersArr = so.optJSONArray("folders") ?: JSONArray()
                    for (j in 0 until foldersArr.length()) {
                        val fo = foldersArr.getJSONObject(j)
                        space.folders += FolderData(
                            id = fo.getLong("id"),
                            name = fo.optString("name", "Folder"),
                            expanded = fo.optBoolean("expanded", true)
                        )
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
                        list += FavoriteData(
                            fo.optString("name", ""),
                            fo.optString("url", "")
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
                BrowserState(
                    spaces = spaces,
                    currentSpaceId = root.optLong("currentSpaceId", spaces.first().id),
                    adBlock = root.optBoolean("adBlock", true),
                    darkMode = root.optBoolean("darkMode", false),
                    backgroundPlayback = root.optBoolean("backgroundPlayback", true),
                    autoCloseHours = closeHours,
                    startupNewTabMinutes = root.optInt("startupNewTabMinutes", 15),
                    lastPausedAt = root.optLong("lastPausedAt", 0L),
                    textZoom = root.optInt("textZoom", 100).coerceIn(80, 150),
                    searchEngine = root.optString("searchEngine", "google"),
                    desktopMode = root.optBoolean("desktopMode", false),
                    favorites = favorites,
                    history = history,
                    archive = archive,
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
