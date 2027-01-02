package ai.muse.archproto

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

// ---- JSON serialization / deserialization for BrowserState -----------------

internal const val BROWSER_STATE_SCHEMA_VERSION = 2
private const val MAX_ARCHIVE_ENTRIES = 100

internal fun serializeBrowserState(
    state: BrowserState,
    maxHistory: Int = Int.MAX_VALUE,
    includeHistory: Boolean = true,
    includeArchive: Boolean = true
): JSONObject {
    val root = JSONObject()
    root.put("schemaVersion", BROWSER_STATE_SCHEMA_VERSION)
    root.put("currentSpaceId", state.currentSpaceId)
    root.put("adBlock", state.adBlock)
    root.put("pageTone", state.pageTone.toJson())
    root.put("dimPercent", state.dimPercent)
    root.put("sepiaPercent", state.sepiaPercent)
    root.put("appThemeMode", state.appThemeMode)
    root.put("backgroundPlayback", state.backgroundPlayback)
    root.put("rightEdgeForwardGesture", state.rightEdgeForwardGesture)
    root.put("twoPaneSidebar", state.twoPaneSidebar)
    root.put("autoCloseHours", state.autoCloseHours)
    root.put("startupNewTabMinutes", state.startupNewTabMinutes)
    root.put("lastPausedAt", state.lastPausedAt)
    root.put("textZoom", state.textZoom)
    if (state.domainTextZooms.isNotEmpty()) {
        val zoomsObj = JSONObject()
        for ((domain, zoom) in state.domainTextZooms) {
            zoomsObj.put(domain, zoom)
        }
        root.put("domainTextZooms", zoomsObj)
    }
    if (state.domainDesktopModes.isNotEmpty()) {
        val obj = JSONObject()
        for ((domain, enabled) in state.domainDesktopModes) obj.put(domain, enabled)
        root.put("domainDesktopModes", obj)
    }
    if (state.domainPageTones.isNotEmpty()) {
        val obj = JSONObject()
        for ((domain, tone) in state.domainPageTones) obj.put(domain, tone.toJson())
        root.put("domainPageTones", obj)
    }
    if (state.sitePermissions.isNotEmpty()) {
        val permsObj = JSONObject()
        for ((domain, perms) in state.sitePermissions) {
            if (perms.isEmpty()) continue
            val inner = JSONObject()
            for ((k, v) in perms) inner.put(k, v)
            permsObj.put(domain, inner)
        }
        if (permsObj.length() > 0) root.put("sitePermissions", permsObj)
    }
    root.put("searchEngine", state.searchEngine)
    root.put("desktopMode", state.desktopMode)
    if (state.activeFavoriteTabId > 0L) root.put("activeFavoriteTabId", state.activeFavoriteTabId)
    root.put("idSeq", state.idSeq)

    val histArr = JSONArray()
    if (includeHistory) {
        val histLimit = minOf(state.history.size, maxHistory.coerceAtLeast(0))
        for (i in 0 until histLimit) {
            val h = state.history[i]
            val ho = JSONObject()
            ho.put("title", h.title)
            ho.put("url", h.url)
            ho.put("time", h.time)
            if (h.spaceId > 0L) ho.put("spaceId", h.spaceId)
            histArr.put(ho)
        }
    }
    root.put("history", histArr)

    val archArr = JSONArray()
    if (includeArchive) {
        for (a in state.archive) {
            val ao = JSONObject()
            ao.put("title", a.title)
            ao.put("url", a.url)
            ao.put("time", a.time)
            if (a.spaceId > 0L) ao.put("spaceId", a.spaceId)
            archArr.put(ao)
        }
    }
    root.put("archive", archArr)

    val favsArr = JSONArray()
    for (f in state.favorites) {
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
    for (s in state.spaces) {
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

internal fun deserializeBrowserState(root: JSONObject): BrowserState? {
    return try {
        val spaces = mutableListOf<SpaceData>()
        val legacyFavorites = mutableListOf<FavoriteData>()
        val arr = root.optJSONArray("spaces") ?: return null
        for (i in 0 until arr.length()) {
            val so = arr.optJSONObject(i) ?: continue
            val spaceId = so.optLong("id", -1L)
            if (spaceId <= 0L) continue
            val space = SpaceData(
                id = spaceId,
                name = so.optString("name", "Space").ifBlank { "Space" },
                color = so.optInt("color", Color.rgb(0x5B, 0x8C, 0xFF)),
                activeTabId = so.optLong("activeTabId", -1L)
            )
            val tabsArr = so.optJSONArray("tabs") ?: JSONArray()
            for (j in 0 until tabsArr.length()) {
                val to = tabsArr.optJSONObject(j) ?: continue
                val tabId = to.optLong("id", -1L)
                if (tabId <= 0L) continue
                val tabUrl = to.optString("url", "about:blank")
                val tabTitle = to.optString("title", "")
                val isPinned = to.optBoolean("pinned", false)
                val rawPinnedUrl = to.optString("pinnedUrl", "").takeIf { it.isNotBlank() }
                val rawPinnedTitle = to.optString("pinnedTitle", "").takeIf { it.isNotBlank() }
                val folderId = if (to.isNull("folderId")) {
                    null
                } else {
                    to.optLong("folderId", -1L).takeIf { it > 0L }
                }
                space.tabs += TabData(
                    id = tabId,
                    url = tabUrl,
                    title = tabTitle,
                    pinned = isPinned,
                    folderId = folderId,
                    lastActiveTime = to.optLong("lastActiveTime", 0L).coerceAtLeast(0L),
                    customTitle = to.optString("customTitle", "").takeIf { it.isNotBlank() },
                    pinnedUrl = rawPinnedUrl ?: if (isPinned && !isNewTabUrl(tabUrl)) tabUrl else null,
                    pinnedTitle = rawPinnedTitle ?: if (isPinned && !isNewTabUrl(tabUrl) && tabTitle.isNotBlank()) tabTitle else null
                )
            }
            val foldersArr = so.optJSONArray("folders") ?: JSONArray()
            for (j in 0 until foldersArr.length()) {
                val fo = foldersArr.optJSONObject(j) ?: continue
                val folderId = fo.optLong("id", -1L)
                if (folderId <= 0L) continue
                space.folders += FolderData(
                    id = folderId,
                    name = fo.optString("name", "Folder").ifBlank { "Folder" },
                    expanded = fo.optBoolean("expanded", true),
                    // 旧バージョン互換: pinned キーがない時代のフォルダは Flow(false) 扱い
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
                val fo = favsArr.optJSONObject(j) ?: continue
                val url = fo.optString("url", "").trim()
                if (url.isNotEmpty() && legacyFavorites.none { it.url == url }) {
                    legacyFavorites += FavoriteData(fo.optString("name", ""), url)
                }
            }
            spaces += space
        }
        if (spaces.isEmpty()) return null

        val history = mutableListOf<HistoryEntry>()
        val histArr = root.optJSONArray("history") ?: JSONArray()
        val histCap = minOf(histArr.length(), MAX_HISTORY_ENTRIES)
        for (i in 0 until histCap) {
            val ho = histArr.optJSONObject(i) ?: continue
            val url = ho.optString("url", "")
            if (url.isBlank()) continue
            history += HistoryEntry(
                ho.optString("title", ""),
                url,
                ho.optLong("time", 0L),
                ho.optLong("spaceId", 0L)
            )
        }

        val archive = mutableListOf<ArchiveEntry>()
        val archArr = root.optJSONArray("archive") ?: JSONArray()
        val archCap = minOf(archArr.length(), MAX_ARCHIVE_ENTRIES)
        for (i in 0 until archCap) {
            val ao = archArr.optJSONObject(i) ?: continue
            val url = ao.optString("url", "")
            if (url.isBlank()) continue
            archive += ArchiveEntry(
                ao.optString("title", ""),
                url,
                ao.optLong("time", 0L),
                ao.optLong("spaceId", 0L)
            )
        }

        val rootFavsArr = root.optJSONArray("favorites")
        val favorites = if (rootFavsArr != null) {
            val list = mutableListOf<FavoriteData>()
            for (i in 0 until rootFavsArr.length()) {
                val fo = rootFavsArr.optJSONObject(i) ?: continue
                val favName = fo.optString("name", "")
                val favUrl = fo.optString("url", "").trim()
                if (favUrl.isEmpty()) continue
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
        }.coerceAtLeast(0)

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

        // 旧版の darkMode / domainDarkModes（ON/OFF だけ）は、ダークの ON/OFF として読む。
        val pageTone = root.optJSONObject("pageTone")?.let(PageTone::fromJson)
            ?: PageTone(enabled = root.optBoolean("darkMode", false))
        val domainPageTones = mutableMapOf<String, PageTone>()
        val tonesObj = root.optJSONObject("domainPageTones") ?: root.optJSONObject("domainDarkModes")
        for (rawKey in tonesObj?.keys() ?: emptyList<String>().iterator()) {
            val key = rawKey.trim().lowercase().removePrefix("www.")
            if (key.isEmpty()) continue
            val tone = tonesObj!!.optJSONObject(rawKey)
            domainPageTones[key] = if (tone != null) PageTone.fromJson(tone)
            else PageTone(enabled = tonesObj.optBoolean(rawKey, pageTone.enabled))
        }

        val sitePermissions = mutableMapOf<String, MutableMap<String, Boolean>>()
        val permsObj = root.optJSONObject("sitePermissions")
        if (permsObj != null) {
            val keys = permsObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val key = rawKey.trim().lowercase().removePrefix("www.")
                val inner = permsObj.optJSONObject(rawKey) ?: continue
                if (key.isEmpty()) continue
                val map = mutableMapOf<String, Boolean>()
                val pKeys = inner.keys()
                while (pKeys.hasNext()) {
                    val pk = pKeys.next()
                    map[pk] = inner.optBoolean(pk, false)
                }
                if (map.isNotEmpty()) sitePermissions[key] = map
            }
        }

        val rawThemeMode = root.optString("appThemeMode", THEME_MODE_SYSTEM)
        val appThemeMode = when (rawThemeMode) {
            THEME_MODE_LIGHT, THEME_MODE_DARK, THEME_MODE_SYSTEM -> rawThemeMode
            else -> THEME_MODE_SYSTEM
        }

        val state = BrowserState(
            spaces = spaces,
            currentSpaceId = root.optLong("currentSpaceId", spaces.first().id),
            adBlock = root.optBoolean("adBlock", true),
            pageTone = pageTone,
            dimPercent = root.optInt("dimPercent", PageLook.DEFAULT_DIM_PERCENT)
                .coerceIn(PageLook.MIN_DIM_PERCENT, PageLook.MAX_DIM_PERCENT),
            sepiaPercent = root.optInt("sepiaPercent", 0).coerceIn(0, PageLook.MAX_SEPIA_PERCENT),
            appThemeMode = appThemeMode,
            backgroundPlayback = root.optBoolean("backgroundPlayback", true),
            rightEdgeForwardGesture = root.optBoolean("rightEdgeForwardGesture", true),
            autoCloseHours = closeHours,
            startupNewTabMinutes = root.optInt("startupNewTabMinutes", BrowserState.DEFAULT_STARTUP_NEW_TAB_MINUTES)
                // 廃止した「15分」(旧既定値)は現在の既定値へ移す。
                .let { if (it == 15) BrowserState.DEFAULT_STARTUP_NEW_TAB_MINUTES else it.coerceAtLeast(-1) },
            lastPausedAt = root.optLong("lastPausedAt", 0L).coerceAtLeast(0L),
            textZoom = defaultZoom,
            domainTextZooms = domainZooms,
            domainDesktopModes = desktopOverrides,
            domainPageTones = domainPageTones,
            sitePermissions = sitePermissions,
            searchEngine = root.optString("searchEngine", "google"),
            desktopMode = defaultDesktop,
            twoPaneSidebar = root.optBoolean("twoPaneSidebar", false),
            favorites = favorites,
            history = history,
            archive = archive,
            activeFavoriteTabId = root.optLong("activeFavoriteTabId", -1L),
            idSeq = root.optLong("idSeq", 1000L)
        )
        // 空スペースと、削除済みのタブを指す選択 ID を修復する。
        for (sp in state.spaces) {
            if (sp.tabs.isEmpty()) {
                val fresh = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
                sp.tabs += fresh
                sp.activeTabId = fresh.id
            } else if (sp.tabs.none { it.id == sp.activeTabId }) {
                sp.activeTabId = sp.tabs.first().id
            }
        }
        state
    } catch (_: Exception) {
        null
    }
}
