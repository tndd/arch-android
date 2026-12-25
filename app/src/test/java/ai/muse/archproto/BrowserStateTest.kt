package ai.muse.archproto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserStateTest {

    @Test
    fun startupNewTab_warmAndColdStartRules() {
        val state = BrowserState.defaults()
        val t0 = 1_700_000_000_000L
        state.startupNewTabMinutes = 15

        // First-ever launch (no prior session, lastPausedAt == 0): open seed/initial page.
        assertFalse(state.shouldOpenStartupNewTab(t0, isColdStart = true, hasPriorSession = false))

        // App killed and relaunched after prior session -> always open new tab.
        state.lastPausedAt = t0 - 5_000L
        assertTrue(state.shouldOpenStartupNewTab(t0, isColdStart = true, hasPriorSession = true))

        // Warm resume within 15 minutes -> resume previous page.
        assertFalse(state.shouldOpenStartupNewTab(t0, isColdStart = false))

        // Warm resume at/past 15 minutes -> open new tab.
        assertTrue(state.shouldOpenStartupNewTab(t0 + 15 * 60_000L, isColdStart = false))

        // External ACTION_VIEW intent never hijacked by startup new tab.
        assertFalse(state.shouldOpenStartupNewTab(t0 + 30 * 60_000L, isViewIntent = true, isColdStart = true, hasPriorSession = true))

        // Disabled (-1): never open new tab even on cold start.
        state.startupNewTabMinutes = -1
        assertFalse(state.shouldOpenStartupNewTab(t0 + 60 * 60_000L, isColdStart = true, hasPriorSession = true))

        // Always (0): always open new tab (except ACTION_VIEW).
        state.startupNewTabMinutes = 0
        assertTrue(state.shouldOpenStartupNewTab(t0, isColdStart = false))
        assertFalse(state.shouldOpenStartupNewTab(t0, isViewIntent = true, isColdStart = true, hasPriorSession = true))
    }

    @Test
    fun jsonRoundTrip_preservesAutoCloseAndTabs() {
        val original = BrowserState.defaults().apply {
            autoCloseHours = 168
            startupNewTabMinutes = 60
            lastPausedAt = 1_700_000_123_456L
            adBlock = false
            darkMode = true
            textZoom = 120
            searchEngine = "kagi"
            desktopMode = true
        }
        val restored = BrowserState.fromJson(original.toJson())
        assertNotNull(restored)
        restored!!
        assertEquals(168, restored.autoCloseHours)
        assertEquals(60, restored.startupNewTabMinutes)
        assertEquals(1_700_000_123_456L, restored.lastPausedAt)
        assertEquals(false, restored.adBlock)
        assertEquals(true, restored.darkMode)
        assertEquals(120, restored.textZoom)
        assertEquals("kagi", restored.searchEngine)
        assertEquals(true, restored.desktopMode)
        assertEquals(original.spaces.size, restored.spaces.size)
        assertEquals(original.favorites.size, restored.favorites.size)
    }

    @Test
    fun legacyAutoArchiveHours_migratesToAutoCloseHours() {
        val json = BrowserState.defaults().toJson()
        json.remove("autoCloseHours")
        json.put("autoArchiveHours", 12)
        val restored = BrowserState.fromJson(json)
        assertNotNull(restored)
        assertEquals(12, restored!!.autoCloseHours)

        val legacyBoolJson = JSONObject(json.toString()).apply {
            remove("autoArchiveHours")
            put("autoArchive", false)
        }
        val restoredBool = BrowserState.fromJson(legacyBoolJson)
        assertNotNull(restoredBool)
        assertEquals(0, restoredBool!!.autoCloseHours)
    }

    @Test
    fun defaults_isCleanNewTab_andSeedForTest_hasTestTabs() {
        val clean = BrowserState.defaults()
        val cleanTabs = clean.currentSpace().tabs
        assertEquals(1, cleanTabs.size)
        assertEquals(NEW_TAB_URL, cleanTabs.first().url)
        assertEquals(cleanTabs.first().id, clean.currentSpace().activeTabId)
        assertEquals(4, clean.favorites.size)

        val seed = BrowserState.seedForTest()
        val seedTabs = seed.currentSpace().tabs
        assertEquals(5, seedTabs.size)
        assertTrue(seedTabs.any { it.url.contains("moonofalabama.org") })
        assertTrue(seedTabs.any { it.pinned })
    }

    @Test
    fun urlMatchesFavorite_rootAndSpecificPaths() {
        // Root-path favorites match same host (ignoring www. / m. and subpaths).
        assertTrue(urlMatchesFavorite("https://www.youtube.com/", "https://www.youtube.com/"))
        assertTrue(urlMatchesFavorite("https://m.youtube.com/watch?v=abc", "https://www.youtube.com/"))
        assertTrue(urlMatchesFavorite("https://mail.google.com/mail/u/0/#inbox", "https://mail.google.com/"))
        assertFalse(urlMatchesFavorite("https://www.google.com/search?q=github", "https://mail.google.com/"))
        assertFalse(urlMatchesFavorite("https://www.google.com/", "https://gemini.google.com/"))

        // Path-specific favorites match exact path or subpaths, not sibling repos.
        assertTrue(urlMatchesFavorite("https://github.com/tndd/arch", "https://github.com/tndd/arch"))
        assertTrue(urlMatchesFavorite("https://github.com/tndd/arch/issues", "https://github.com/tndd/arch"))
        assertFalse(urlMatchesFavorite("https://github.com/ZigaoWang/zigzag", "https://github.com/tndd/arch"))
        assertFalse(urlMatchesFavorite(NEW_TAB_URL, "https://www.youtube.com/"))

        val state = BrowserState.seedForTest()
        assertTrue(state.isFavoriteUrl("https://www.youtube.com/watch?v=123"))
        assertFalse(state.isFavoriteUrl("https://www.moonofalabama.org/"))
    }

    @Test
    fun normalizeZoomDomain_extractsHttpHostAndIgnoresInternalUrls() {
        assertEquals("example.com", normalizeZoomDomain("https://www.Example.COM/article?id=1"))
        assertEquals("example.com", normalizeZoomDomain("http://example.com:8080/path"))
        assertEquals("docs.github.com", normalizeZoomDomain("https://docs.github.com/en/get-started"))
        assertEquals("example.com", normalizeZoomDomain("https://www.example.com/search?q=hello world"))
        assertEquals(null, normalizeZoomDomain(NEW_TAB_URL))
        assertEquals(null, normalizeZoomDomain("about:blank"))
        assertEquals(null, normalizeZoomDomain("data:text/html,<h1>Hi</h1>"))
        assertEquals(null, normalizeZoomDomain(""))
        assertEquals(null, normalizeZoomDomain(null))
    }

    @Test
    fun domainTextZoom_resolvesPersistsAndResetsCleanly() {
        val state = BrowserState.defaults()
        state.setDefaultTextZoom(100)

        val ghUrl = "https://github.com/tndd/arch-android/issues/14"
        val ghWwwUrl = "https://www.github.com/tndd/arch-android"
        val otherUrl = "https://news.ycombinator.com/news"

        // Defaults to global textZoom when no domain override exists.
        assertEquals(100, state.effectiveTextZoomForUrl(ghUrl))
        assertFalse(state.hasCustomDomainZoom(ghUrl))

        // Setting per-domain zoom affects www/non-www on same host, not other hosts.
        assertTrue(state.setDomainTextZoom(ghUrl, 120))
        assertEquals(120, state.effectiveTextZoomForUrl(ghUrl))
        assertEquals(120, state.effectiveTextZoomForUrl(ghWwwUrl))
        assertEquals(100, state.effectiveTextZoomForUrl(otherUrl))
        assertTrue(state.hasCustomDomainZoom(ghWwwUrl))
        assertFalse(state.hasCustomDomainZoom(otherUrl))

        // Non-HTTP URLs cannot store a domain override and fall back to default.
        assertFalse(state.setDomainTextZoom(NEW_TAB_URL, 130))
        assertEquals(100, state.effectiveTextZoomForUrl(NEW_TAB_URL))

        // Setting domain zoom back to default prunes the map entry.
        assertTrue(state.setDomainTextZoom(ghWwwUrl, 100))
        assertFalse(state.hasCustomDomainZoom(ghUrl))
        assertEquals(0, state.domainTextZooms.size)

        // JSON round-trip preserves both default and per-domain zoom overrides.
        state.setDefaultTextZoom(110)
        state.setDomainTextZoom(ghUrl, 90)
        state.setDomainTextZoom(otherUrl, 130)
        val restored = BrowserState.fromJson(state.toJson())
        assertNotNull(restored)
        restored!!
        assertEquals(110, restored.textZoom)
        assertEquals(90, restored.effectiveTextZoomForUrl(ghUrl))
        assertEquals(130, restored.effectiveTextZoomForUrl(otherUrl))
        assertEquals(110, restored.effectiveTextZoomForUrl("https://example.org/"))
        assertEquals(2, restored.domainTextZooms.size)

        // Updating default zoom to match an override prunes that redundant override.
        restored.setDefaultTextZoom(90)
        assertFalse(restored.hasCustomDomainZoom(ghUrl))
        assertTrue(restored.hasCustomDomainZoom(otherUrl))
        assertEquals(1, restored.domainTextZooms.size)

        // Clear all domain overrides.
        assertEquals(1, restored.clearAllDomainTextZooms())
        assertEquals(0, restored.domainTextZooms.size)
        assertEquals(90, restored.effectiveTextZoomForUrl(otherUrl))
    }

    @Test
    fun fromJson_repairsOrphanedAndMismatchedFolderLinks() {
        val state = BrowserState.defaults()
        val sp = state.currentSpace()
        val pinnedFolder = FolderData(id = 10L, name = "StockFolder", expanded = true, pinned = true)
        val flowFolder = FolderData(id = 11L, name = "FlowFolder", expanded = true, pinned = false)
        sp.folders += pinnedFolder
        sp.folders += flowFolder
        sp.tabs.clear()
        // Valid pinned-folder tab
        sp.tabs += TabData(20L, "https://a.example/", "A", pinned = true, folderId = 10L)
        // Valid flow-folder tab
        sp.tabs += TabData(21L, "https://b.example/", "B", pinned = false, folderId = 11L)
        // Mismatched: unpinned tab pointing at pinned folder (zombie tab bug)
        sp.tabs += TabData(22L, "https://c.example/", "C", pinned = false, folderId = 10L)
        // Mismatched: pinned tab pointing at flow folder
        sp.tabs += TabData(23L, "https://d.example/", "D", pinned = true, folderId = 11L)
        // Orphaned: pointing at deleted folder
        sp.tabs += TabData(24L, "https://e.example/", "E", pinned = false, folderId = 999L)

        val restored = BrowserState.fromJson(state.toJson())
        assertNotNull(restored)
        val tabs = restored!!.currentSpace().tabs.associateBy { it.id }
        assertEquals(10L, tabs[20L]?.folderId)
        assertEquals(11L, tabs[21L]?.folderId)
        assertEquals(null, tabs[22L]?.folderId)
        assertEquals(null, tabs[23L]?.folderId)
        assertEquals(null, tabs[24L]?.folderId)
    }

    @Test
    fun persistentFavoritesAndStockPinnedUrl_roundTripAndMigrate() {
        val state = BrowserState.seedForTest()
        // Every default favorite gets a unique persistent tabId distinct from space tabs
        val spaceTabIds = state.spaces.flatMap { it.tabs }.map { it.id }.toSet()
        val favTabIds = state.favorites.map { it.tabId }
        assertEquals(favTabIds.size, favTabIds.toSet().size)
        assertTrue(favTabIds.all { it > 0L && it !in spaceTabIds })

        // Favorite preserves home url while navigating currentUrl/currentTitle
        val yt = state.favorites.first()
        yt.currentUrl = "https://m.youtube.com/watch?v=abc123"
        yt.currentTitle = "Cool Video"
        state.activeFavoriteTabId = yt.tabId
        assertEquals(yt, state.activeFavorite())
        assertEquals("https://m.youtube.com/watch?v=abc123", state.activeDisplayUrl())
        assertEquals("Cool Video", state.activeDisplayTitle())

        // Stock tab preserves pinnedUrl while navigating url
        val stockTab = state.currentSpace().tabs.first { it.pinned }
        assertEquals("https://github.com/tndd/arch", stockTab.pinnedUrl)
        stockTab.url = "https://github.com/tndd/arch/issues/22"

        val restored = BrowserState.fromJson(state.toJson())!!
        assertEquals(yt.tabId, restored.activeFavoriteTabId)
        val restoredYt = restored.activeFavorite()!!
        assertEquals("https://www.youtube.com/", restoredYt.url)
        assertEquals("https://m.youtube.com/watch?v=abc123", restoredYt.currentUrl)
        assertEquals("Cool Video", restoredYt.currentTitle)

        val restoredStock = restored.currentSpace().tabs.first { it.id == stockTab.id }
        assertEquals("https://github.com/tndd/arch", restoredStock.pinnedUrl)
        assertEquals("https://github.com/tndd/arch/issues/22", restoredStock.url)
    }

    @Test
    fun perSiteAdBlockAndDesktopOverrides_resolveAndRoundTrip() {
        val state = BrowserState.defaults()
        val shopUrl = "https://www.shop.example.com/checkout"
        val newsUrl = "https://news.example.org/"

        assertTrue(state.isAdBlockEnabledForUrl(shopUrl))
        assertEquals(false, state.toggleDomainAdBlock(shopUrl))
        assertFalse(state.isAdBlockEnabledForUrl(shopUrl))
        assertTrue(state.isAdBlockEnabledForUrl(newsUrl))

        assertFalse(state.isDesktopModeForUrl(shopUrl))
        assertEquals(true, state.toggleDomainDesktopMode(shopUrl))
        assertTrue(state.isDesktopModeForUrl(shopUrl))
        assertFalse(state.isDesktopModeForUrl(newsUrl))

        val restored = BrowserState.fromJson(state.toJson())!!
        assertFalse(restored.isAdBlockEnabledForUrl(shopUrl))
        assertTrue(restored.isAdBlockEnabledForUrl(newsUrl))
        assertTrue(restored.isDesktopModeForUrl(shopUrl))
        assertFalse(restored.isDesktopModeForUrl(newsUrl))

        // Toggling back removes override cleanly
        assertEquals(true, restored.toggleDomainAdBlock(shopUrl))
        assertEquals(false, restored.toggleDomainDesktopMode(shopUrl))
        assertTrue(restored.adBlockDisabledDomains.isEmpty())
        assertTrue(restored.domainDesktopModes.isEmpty())
    }

    @Test
    fun stockTab_hasDriftedFromPinnedUrl_detectsNavigationAndIgnoresTrailingSlash() {
        val stock = TabData(
            id = 10L,
            url = "https://github.com/tndd/arch",
            title = "tndd/arch",
            pinned = true
        )
        assertFalse(stock.hasDriftedFromPinnedUrl())

        // Trailing slash or host case difference is NOT drift
        stock.url = "https://GitHub.com/tndd/arch/"
        assertFalse(stock.hasDriftedFromPinnedUrl())

        // Subpath, query, or different host IS drift
        stock.url = "https://github.com/tndd/arch/issues/22"
        stock.title = "Issue #22"
        assertTrue(stock.hasDriftedFromPinnedUrl())
        assertEquals("tndd/arch", stock.pinnedTitle)
        assertEquals("tndd/arch / Issue #22", stock.sidebarLabel())

        // User rename becomes the origin side when drifted, and standalone when at home
        stock.customTitle = "Arch"
        assertEquals("Arch / Issue #22", stock.sidebarLabel())
        stock.url = "https://github.com/tndd/arch"
        assertFalse(stock.hasDriftedFromPinnedUrl())
        assertEquals("Arch", stock.sidebarLabel())

        stock.url = "https://example.com/"
        assertTrue(stock.hasDriftedFromPinnedUrl())

        // Non-pinned tabs never report stock drift
        val flow = TabData(id = 11L, url = "https://example.com/", title = "Ex", pinned = false)
        assertFalse(flow.hasDriftedFromPinnedUrl())
        assertEquals("Ex", flow.sidebarLabel())
    }

    @Test
    fun airTrafficRules_matchNormalizePruneAndRoundTrip() {
        val state = BrowserState.defaults()
        val mainSpace = state.spaces.first()
        val workSpace = SpaceData(200L, "Work", 0xFF3ECF8E.toInt())
        val docsSpace = SpaceData(201L, "Docs", 0xFFFFC24B.toInt())
        state.spaces += workSpace
        state.spaces += docsSpace

        assertEquals("github.com", normalizeAirTrafficPattern("https://www.GitHub.com/tndd/arch"))
        assertEquals("github.com", normalizeAirTrafficPattern("*.github.com"))
        assertEquals(null, normalizeAirTrafficPattern("notadomain"))

        assertTrue(state.setAirTrafficRule("github.com", workSpace.id))
        assertTrue(state.setAirTrafficRule("docs.github.com", docsSpace.id))
        assertTrue(state.setAirTrafficRule("youtube.com", mainSpace.id))

        assertEquals(workSpace.id, state.resolveAirTrafficSpaceId("https://github.com/tndd/arch"))
        assertEquals(workSpace.id, state.resolveAirTrafficSpaceId("https://gist.github.com/abc"))
        // Most specific subdomain rule wins
        assertEquals(docsSpace.id, state.resolveAirTrafficSpaceId("https://docs.github.com/en"))
        // Non-matching similar domain must NOT match
        assertEquals(null, state.resolveAirTrafficSpaceId("https://mygithub.com/"))
        assertEquals(mainSpace.id, state.resolveAirTrafficSpaceId("https://m.youtube.com/watch?v=1"))

        // JSON round-trip preserves rules
        val restored = BrowserState.fromJson(state.toJson())!!
        assertEquals(3, restored.airTrafficRules.size)
        assertEquals(docsSpace.id, restored.resolveAirTrafficSpaceId("https://docs.github.com/"))

        // Deleting a space prunes orphaned rules targeting it
        restored.spaces.removeAll { it.id == docsSpace.id }
        assertEquals(1, restored.pruneOrphanedAirTrafficRules())
        assertEquals(workSpace.id, restored.resolveAirTrafficSpaceId("https://docs.github.com/"))
        assertTrue(restored.removeAirTrafficRule("github.com"))
        assertEquals(null, restored.resolveAirTrafficSpaceId("https://github.com/"))
    }

    @Test
    fun incognitoTabs_excludedFromJsonAndFallbackActiveTabId() {
        val state = BrowserState.defaults()
        val sp = state.currentSpace()
        val normal = sp.tabs.first()
        val secret = TabData(
            id = state.newId(),
            url = "https://private.example.com/",
            title = "Secret Page",
            incognito = true
        )
        sp.tabs += secret
        sp.activeTabId = secret.id

        val restored = BrowserState.fromJson(state.toJson())!!
        val rSp = restored.currentSpace()
        assertEquals(1, rSp.tabs.size)
        assertEquals(normal.id, rSp.tabs.first().id)
        assertEquals(normal.id, rSp.activeTabId)
        assertFalse(rSp.tabs.any { it.url.contains("private.example.com") })
        assertFalse(secret.hasDriftedFromPinnedUrl())
    }
}
