package ai.muse.archproto

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

// ---- JSON serialization / deserialization for BrowserState -----------------

internal fun serializeBrowserState(state: BrowserState): JSONObject {
    val root = JSONObject()
    root.put("currentSpaceId", state.currentSpaceId)
    root.put("adBlock", state.adBlock)
    root.put("darkMode", state.darkMode)
    root.put("appThemeMode", state.appThemeMode)
    root.put("backgroundPlayback", state.backgroundPlayback)
    root.put("rightEdgeForwardGesture", state.rightEdgeForwardGesture)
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
    for (h in state.history) {
        val ho = JSONObject()
        ho.put("title", h.title)
        ho.put("url", h.url)
        ho.put("time", h.time)
        histArr.put(ho)
    }
    root.put("history", histArr)

    val archArr = JSONArray()
    for (a in state.archive) {
        val ao = JSONObject()
        ao.put("title", a.title)
        ao.put("url", a.url)
        ao.put("time", a.time)
        archArr.put(ao)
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

        BrowserState(
            spaces = spaces,
            currentSpaceId = root.optLong("currentSpaceId", spaces.first().id),
            adBlock = root.optBoolean("adBlock", true),
            darkMode = root.optBoolean("darkMode", false),
            appThemeMode = root.optString("appThemeMode", THEME_MODE_SYSTEM),
            backgroundPlayback = root.optBoolean("backgroundPlayback", true),
            rightEdgeForwardGesture = root.optBoolean("rightEdgeForwardGesture", true),
            autoCloseHours = closeHours,
            startupNewTabMinutes = root.optInt("startupNewTabMinutes", 15),
            lastPausedAt = root.optLong("lastPausedAt", 0L),
            textZoom = defaultZoom,
            domainTextZooms = domainZooms,
            domainDesktopModes = desktopOverrides,
            sitePermissions = sitePermissions,
            searchEngine = root.optString("searchEngine", "google"),
            desktopMode = defaultDesktop,
            favorites = favorites,
            history = history,
            archive = archive,
            activeFavoriteTabId = root.optLong("activeFavoriteTabId", -1L),
            idSeq = root.optLong("idSeq", 1000L)
        )
    } catch (_: Exception) {
        null
    }
}
