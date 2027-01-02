package ai.muse.archproto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserStateTest {

    @Test
    fun moveLastTabToFavorite_preservesSelectionAfterRestore() {
        val state = BrowserState.seedForTest()
        val tab = state.currentSpace().activeTab()!!
        state.currentSpace().tabs.retainAll(listOf(tab))
        state.moveTabToFavorite(tab, "読書")
        assertNull(state.moveTabToFavorite(tab, "二重登録"))
        val restored = BrowserState.fromJson(state.toJson())!!
        assertEquals(tab.id, restored.activeFavoriteTabId)
        assertEquals(tab.url, restored.activeDisplayUrl())
        assertEquals("読書", restored.activeDisplayTitle())
        assertEquals(NEW_TAB_URL, restored.currentSpace().tabs.single().url)
        assertTrue(restored.currentSpace().activeTabId != tab.id)
    }

    @Test
    fun moveStockTabToFavorite_keepsOtherPageSelected() {
        val state = BrowserState.seedForTest()
        val selected = state.activeDisplayTabId()
        val tab = state.currentSpace().tabs.first { it.pinned }
        val favorite = state.moveTabToFavorite(tab, tab.displayTitle)!!
        assertEquals(selected, state.activeDisplayTabId())
        assertEquals(tab.id, favorite.tabId)
        assertFalse(tab in state.currentSpace().tabs)
    }

    @Test
    fun startupNewTab_resumesPreviousPageWithinThreshold() {
        val state = BrowserState.defaults()
        val t0 = 1_700_000_000_000L
        val limit = 15 * 60 * 60_000L
        assertEquals(15 * 60, state.startupNewTabMinutes)

        // First-ever launch (lastPausedAt == 0): open seed/initial page.
        assertFalse(state.shouldOpenStartupNewTab(t0))

        // Up to and including 15 hours -> resume previous page.
        state.lastPausedAt = t0
        assertFalse(state.shouldOpenStartupNewTab(t0 + 5_000L))
        assertFalse(state.shouldOpenStartupNewTab(t0 + limit))

        // Past 15 hours -> open new tab, but never hijack an external ACTION_VIEW.
        assertTrue(state.shouldOpenStartupNewTab(t0 + limit + 1))
        assertFalse(state.shouldOpenStartupNewTab(t0 + limit + 1, isViewIntent = true))

        // Disabled (-1) / always (0).
        state.startupNewTabMinutes = -1
        assertFalse(state.shouldOpenStartupNewTab(t0 + limit + 1))
        state.startupNewTabMinutes = 0
        assertTrue(state.shouldOpenStartupNewTab(t0))
        assertFalse(state.shouldOpenStartupNewTab(t0, isViewIntent = true))
    }

    @Test
    fun startupNewTab_retiredFifteenMinutesMovesToDefault() {
        val old = BrowserState.defaults().apply { startupNewTabMinutes = 15 }
        assertEquals(15 * 60, BrowserState.fromJson(old.toJson())!!.startupNewTabMinutes)
    }

    private fun fullFixture(): BrowserState {
        // Non-default values and deliberately non-sorted IDs make lost fields,
        // sorting, and accidental URL-based deduplication observable.
        val work = SpaceData(
            id = 30L, name = "Research", color = 0xFF234567.toInt(),
            activeTabId = 205L,
            folders = mutableListOf(
                FolderData(119L, "Stock", expanded = false, pinned = true, color = 0xFF789ABC.toInt()),
                FolderData(110L, "Flow", expanded = true, pinned = false, color = 0xFFABCDEF.toInt())
            ),
            tabs = mutableListOf(
                TabData(
                    id = 201L, url = "https://research.example/articles/42?mode=full#notes",
                    title = "Article 42", pinned = true, folderId = 119L,
                    lastActiveTime = 1_700_000_100_001L, customTitle = "Reading",
                    pinnedUrl = "https://research.example/", pinnedTitle = "Research home"
                ),
                TabData(
                    id = 205L, url = "https://shared.example/same", title = "First copy",
                    folderId = 110L, lastActiveTime = 1_700_000_100_002L
                ),
                TabData(
                    id = 204L, url = "https://shared.example/same", title = "Second copy",
                    lastActiveTime = 1_700_000_100_003L, customTitle = "Keep both"
                )
            )
        )
        val personal = SpaceData(
            id = 10L, name = "Personal", color = 0xFF654321.toInt(),
            activeTabId = 302L,
            folders = mutableListOf(
                FolderData(120L, "Later", expanded = false, pinned = false, color = 0xFF567890.toInt())
            ),
            tabs = mutableListOf(
                TabData(301L, "https://personal.example/home", "Home", folderId = 120L),
                TabData(302L, NEW_TAB_URL, NEW_TAB_TITLE)
            )
        )
        return BrowserState(
            spaces = mutableListOf(work, personal),
            currentSpaceId = 10L,
            adBlock = false, pageTone = PageTone(PageToneMode.LIGHT, true), dimPercent = 35, sepiaPercent = 60,
            domainPageTones = mutableMapOf("tone.example" to PageTone(PageToneMode.DEVICE, false)), backgroundPlayback = false,
            rightEdgeForwardGesture = false, autoCloseHours = 168,
            startupNewTabMinutes = 60, lastPausedAt = 1_700_000_123_456L,
            textZoom = 120, domainTextZooms = mutableMapOf("research.example" to 140),
            domainDesktopModes = mutableMapOf("personal.example" to false),
            searchEngine = "kagi", desktopMode = true, twoPaneSidebar = true,
            favorites = mutableListOf(
                FavoriteData("Library", "https://library.example/", 902L,
                    "https://library.example/entry/7", "Entry 7"),
                FavoriteData("Mail", "https://mail.example/", 901L)
            ),
            activeFavoriteTabId = 902L,
            history = mutableListOf(
                HistoryEntry("Recent", "https://history.example/2", 1_700_000_123_000L),
                HistoryEntry("Earlier", "https://history.example/1", 1_700_000_122_000L)
            ),
            archive = mutableListOf(
                ArchiveEntry("Archived B", "https://archive.example/b", 1_700_000_120_000L),
                ArchiveEntry("Archived A", "https://archive.example/a", 1_700_000_110_000L)
            ),
            idSeq = 1000L
        )
    }

    @Test
    fun jsonRoundTrip_preservesFullBrowserStateAndOrderedIdentities() {
        // Separate object graphs, so even a destructive serializer cannot change the oracle.
        val expected = fullFixture()
        val source = fullFixture()
        val serialized = source.toJson().toString()
        assertFullState(expected, source)
        assertFullState(expected, BrowserState.fromJson(JSONObject(serialized)))
    }

    @Test
    fun missingFieldsFailTheSameRoundTripChecks() {
        val expected = fullFixture()
        fun omit(label: String, remove: (JSONObject) -> Any?) {
            val json = fullFixture().toJson()
            assertNotNull(remove(json))
            val actual = BrowserState.fromJson(json)
            assertNotNull(actual)
            val failure = org.junit.Assert.assertThrows(AssertionError::class.java) {
                assertFullState(expected, actual)
            }
            assertTrue(failure.message, failure.message.orEmpty().contains(label))
        }
        omit("tab 201 custom title") {
            it.getJSONArray("spaces").getJSONObject(0).getJSONArray("tabs").getJSONObject(0).remove("customTitle")
        }
        omit("favorite 902 current title") { it.getJSONArray("favorites").getJSONObject(0).remove("currentTitle") }
        omit("ordered archive records") { it.remove("archive") }
    }

    private fun assertFullState(original: BrowserState, restored: BrowserState?) {
        assertNotNull(restored)
        restored!!
        assertEquals(168, restored.autoCloseHours)
        assertEquals(60, restored.startupNewTabMinutes)
        assertEquals(1_700_000_123_456L, restored.lastPausedAt)
        assertFalse(restored.adBlock)
        assertEquals(PageTone(PageToneMode.LIGHT, true), restored.pageTone)
        assertEquals(35, restored.dimPercent)
        assertEquals(60, restored.sepiaPercent)
        assertEquals(mapOf("tone.example" to PageTone(PageToneMode.DEVICE, false)), restored.domainPageTones)
        assertFalse(restored.backgroundPlayback)
        assertFalse(restored.rightEdgeForwardGesture)
        assertEquals(120, restored.textZoom)
        assertEquals(mapOf("research.example" to 140), restored.domainTextZooms)
        assertEquals(mapOf("personal.example" to false), restored.domainDesktopModes)
        assertEquals("kagi", restored.searchEngine)
        assertTrue(restored.desktopMode)
        assertTrue(restored.twoPaneSidebar)
        assertEquals(10L, restored.currentSpaceId)
        assertEquals(302L, restored.currentSpace().activeTab()?.id)
        assertEquals(902L, restored.activeFavoriteTabId)
        assertEquals("https://library.example/entry/7", restored.activeDisplayUrl())
        assertEquals("favorite 902 current title", "Entry 7", restored.activeDisplayTitle())

        assertEquals("spaces and order", listOf(30L, 10L), restored.spaces.map { it.id })
        original.spaces.zip(restored.spaces).forEach { (expected, actual) ->
            val spaceLabel = "space ${expected.id}"
            assertEquals("$spaceLabel name", expected.name, actual.name)
            assertEquals("$spaceLabel color", expected.color, actual.color)
            assertEquals("$spaceLabel active tab", expected.activeTabId, actual.activeTabId)
            assertEquals("$spaceLabel ordered folders",
                expected.folders.map { it.id }, actual.folders.map { it.id })
            expected.folders.zip(actual.folders).forEach { (e, a) ->
                val label = "$spaceLabel folder ${e.id}"
                assertEquals("$label name", e.name, a.name)
                assertEquals("$label expanded", e.expanded, a.expanded)
                assertEquals("$label pinned", e.pinned, a.pinned)
                assertEquals("$label color", e.color, a.color)
            }
            assertEquals("$spaceLabel ordered tabs",
                expected.tabs.map { it.id }, actual.tabs.map { it.id })
            expected.tabs.zip(actual.tabs).forEach { (e, a) ->
                val label = "$spaceLabel tab ${e.id}"
                assertEquals("$label URL", e.url, a.url)
                assertEquals("$label title", e.title, a.title)
                assertEquals("$label pinned", e.pinned, a.pinned)
                assertEquals("$label folder ID", e.folderId, a.folderId)
                assertEquals("$label last active time", e.lastActiveTime, a.lastActiveTime)
                assertEquals("$label custom title", e.customTitle, a.customTitle)
                assertEquals("$label pinned URL", e.pinnedUrl, a.pinnedUrl)
                assertEquals("$label pinned title", e.pinnedTitle, a.pinnedTitle)
            }
        }

        assertEquals("ordered favorite IDs", listOf(902L, 901L), restored.favorites.map { it.tabId })
        original.favorites.zip(restored.favorites).forEach { (e, a) ->
            val label = "favorite ${e.tabId}"
            assertEquals("$label name", e.name, a.name)
            assertEquals("$label URL", e.url, a.url)
            assertEquals("$label current URL", e.currentUrl, a.currentUrl)
            assertEquals("$label current title", e.currentTitle, a.currentTitle)
        }
        assertEquals("ordered history records",
            original.history.map { Triple(it.title, it.url, it.time) },
            restored.history.map { Triple(it.title, it.url, it.time) })
        assertEquals("ordered archive records",
            original.archive.map { Triple(it.title, it.url, it.time) },
            restored.archive.map { Triple(it.title, it.url, it.time) })
        assertEquals("new ID sequence survives reload", 1000L, restored.newId())
        assertEquals(1001L, restored.newId())
    }

    @Test
    fun legacyPerSpaceFavoritesAndStock_migrateToGlobalUniqueIds() {
        // Hand-authored old schema: no global favorites, no favorite tabId,
        // no pinned home metadata, and an ID counter colliding with old tabs.
        // Do not manufacture the fixture with today's serializer.
        val legacy = JSONObject("""
            {
              "currentSpaceId": 7,
              "activeFavoriteTabId": 777,
              "idSeq": 100,
              "spaces": [
                {
                  "id": 3, "name": "Old stock", "activeTabId": 100,
                  "tabs": [
                    {"id": 100, "url": "https://stock.example/home", "title": "Stock home", "pinned": true},
                    {"id": 102, "url": "https://flow.example/", "title": "Flow"}
                  ],
                  "favorites": [
                    {"name": "Legacy first", "url": "https://legacy.example/first"}
                  ]
                },
                {
                  "id": 7, "name": "Old flow", "activeTabId": 101,
                  "tabs": [
                    {"id": 101, "url": "https://another.example/", "title": "Another"}
                  ],
                  "favorites": [
                    {"name": "Duplicate in another space", "url": "https://legacy.example/first"},
                    {"name": "Legacy second", "url": "https://legacy.example/second"}
                  ]
                }
              ]
            }
        """.trimIndent())

        val restored = BrowserState.fromJson(legacy)
        assertNotNull(restored)
        restored!!
        assertEquals(listOf(3L, 7L), restored.spaces.map { it.id })
        assertEquals(7L, restored.currentSpaceId)
        assertEquals(listOf(100L, 102L), restored.spaces[0].tabs.map { it.id })
        assertEquals(listOf(101L), restored.spaces[1].tabs.map { it.id })
        assertEquals(101L, restored.currentSpace().activeTab()?.id)
        val stock = restored.spaces[0].tabs.first()
        assertTrue(stock.pinned)
        assertEquals("https://stock.example/home", stock.pinnedUrl)
        assertEquals("Stock home", stock.pinnedTitle)
        val flow = restored.spaces[0].tabs[1]
        assertFalse(flow.pinned)
        assertNull(flow.pinnedUrl)
        assertNull(flow.pinnedTitle)

        val favorites = restored.favorites
        assertEquals(listOf("Legacy first", "Legacy second"), favorites.map { it.name })
        assertEquals(listOf("https://legacy.example/first", "https://legacy.example/second"),
            favorites.map { it.url })
        assertEquals(favorites.map { it.url }, favorites.map { it.currentUrl })
        assertEquals(favorites.map { it.name }, favorites.map { it.currentTitle })
        val favoriteIds = favorites.map { it.tabId }
        assertEquals(listOf(103L, 104L), favoriteIds)
        assertTrue(favoriteIds.none { it in listOf(100L, 101L, 102L) })
        assertEquals(-1L, restored.activeFavoriteTabId)
        assertNull(restored.activeFavorite())

        val reloaded = BrowserState.fromJson(JSONObject(restored.toJson().toString()))
        assertNotNull(reloaded)
        reloaded!!
        assertEquals("migration keeps the allocated IDs on the next load",
            favoriteIds, reloaded.favorites.map { it.tabId })
        assertEquals(105L, reloaded.newId())
        assertEquals("https://stock.example/home", reloaded.spaces[0].tabs.first().pinnedUrl)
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
    fun persistentFavoritesAndStockPinnedUrl_roundTrip() {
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
    fun perSiteDesktopOverrides_resolveAndRoundTrip() {
        val state = BrowserState.defaults()
        val shopUrl = "https://www.shop.example.com/checkout"
        val newsUrl = "https://news.example.org/"

        assertFalse(state.isDesktopModeForUrl(shopUrl))
        assertEquals(true, state.toggleDomainDesktopMode(shopUrl))
        assertTrue(state.isDesktopModeForUrl(shopUrl))
        assertFalse(state.isDesktopModeForUrl(newsUrl))

        val restored = BrowserState.fromJson(state.toJson())!!
        assertTrue(restored.isDesktopModeForUrl(shopUrl))
        assertFalse(restored.isDesktopModeForUrl(newsUrl))

        // Toggling back removes override cleanly
        assertEquals(false, restored.toggleDomainDesktopMode(shopUrl))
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
    fun tabDataPinToAndUnpin_maintainStockMetadata() {
        val tab = TabData(id = 20L, url = "https://example.com/start", title = "Start")
        tab.pinTo(targetFolderId = 5L)
        assertTrue(tab.pinned)
        assertEquals(5L, tab.folderId)
        assertEquals("https://example.com/start", tab.pinnedUrl)
        assertEquals("Start", tab.pinnedTitle)

        tab.url = "https://example.com/other"
        assertTrue(tab.hasDriftedFromPinnedUrl())

        tab.unpin(targetFolderId = null)
        assertFalse(tab.pinned)
        assertNull(tab.folderId)
        assertNull(tab.pinnedUrl)
        assertNull(tab.pinnedTitle)
        assertFalse(tab.hasDriftedFromPinnedUrl())
    }

    @Test
    fun rightEdgeForwardGesture_defaultsTrueAndRoundTrips() {
        val state = BrowserState.defaults()
        assertTrue(state.rightEdgeForwardGesture)

        state.rightEdgeForwardGesture = false
        val restored = BrowserState.fromJson(state.toJson())!!
        assertFalse(restored.rightEdgeForwardGesture)
    }

    @Test
    fun moveTabToFavorite_supportsInsertIndexAndPreventsDuplicates() {
        val state = BrowserState.seedForTest()
        val tab = state.currentSpace().tabs.first { it.url == "https://www.moonofalabama.org/" }
        val moved = state.moveTabToFavorite(tab, "Moon", insertIndex = 1)
        assertNotNull(moved)
        assertEquals(tab.id, moved!!.tabId)
        assertEquals("https://www.moonofalabama.org/", state.favorites[1].url)
        assertFalse(tab in state.currentSpace().tabs)

        // Subpath on a host already covered by a root favorite must not create a duplicate tile.
        val ytSubTab = TabData(state.newId(), "https://m.youtube.com/watch?v=abc", "Video")
        state.currentSpace().tabs += ytSubTab
        assertNull(state.moveTabToFavorite(ytSubTab, "Video"))
        assertTrue(ytSubTab in state.currentSpace().tabs)
    }

    @Test
    fun moveFavoriteToTab_preservesTabIdAcrossFlowShelfAndFolder() {
        val state = BrowserState.seedForTest()
        val fav = state.favorites.first { it.url == "https://claude.ai/" }
        fav.currentUrl = "https://claude.ai/chat/42"
        fav.currentTitle = "Chat 42"
        state.activeFavoriteTabId = fav.tabId

        val flowMove = state.moveFavoriteToTab(fav, pinned = false, activateInSpace = true)
        assertNotNull(flowMove)
        assertEquals(fav.tabId, flowMove!!.tab.id)
        assertEquals("https://claude.ai/chat/42", flowMove.tab.url)
        assertEquals("Chat 42", flowMove.tab.title)
        assertNull(flowMove.obsoleteWebViewTabId)
        assertTrue(flowMove.shouldDisplayTab)
        assertEquals(-1L, state.activeFavoriteTabId)
        assertEquals(fav.tabId, state.currentSpace().activeTabId)
        assertFalse(fav in state.favorites)

        val gemini = state.favorites.first { it.url == "https://gemini.google.com/" }
        val shelfMove = state.moveFavoriteToTab(gemini, pinned = true, insertIndex = 0)
        assertNotNull(shelfMove)
        assertEquals(gemini.tabId, shelfMove!!.tab.id)
        assertTrue(shelfMove.tab.pinned)
        assertEquals("https://gemini.google.com/", shelfMove.tab.pinnedUrl)
        assertFalse(shelfMove.shouldDisplayTab)
        assertEquals(gemini.tabId, state.currentSpace().tabs.first { it.pinned && it.folderId == null }.id)
    }

    @Test
    fun removeAndRestoreBackgroundSpaceTab_keepsActiveFavoriteUntouched() {
        val state = BrowserState.seedForTest()
        val fav = state.favorites.first()
        state.activeFavoriteTabId = fav.tabId
        val sp = state.currentSpace()
        val bgActiveTab = sp.activeTab()!!

        val removed = state.removeTabFromSpace(sp, bgActiveTab)
        assertNotNull(removed)
        assertTrue(removed!!.wasActiveInSpace)
        assertFalse(removed.wasDisplayed)
        assertNull(removed.nextDisplayedTab)
        assertEquals(fav.tabId, state.activeFavoriteTabId)
        assertEquals(fav.tabId, state.activeDisplayTabId())

        assertFalse(state.restoreTabToSpace(sp, bgActiveTab, removed)!!.shouldDisplay)
        assertEquals(fav.tabId, state.activeFavoriteTabId)
        assertEquals(bgActiveTab.id, sp.activeTabId)
    }

    @Test
    fun deserializeBrowserState_repairsIdSeqInvalidSpaceAndCorruptEntries() {
        val raw = org.json.JSONObject(
            """
            {
              "currentSpaceId": 9999,
              "idSeq": 5,
              "spaces": [
                {
                  "id": 10,
                  "name": "Main",
                  "tabs": [
                    {"id": 500, "url": "https://example.com", "title": "Ex"},
                    "corrupt-tab-element"
                  ],
                  "folders": []
                }
              ],
              "history": [
                {"title": "Good", "url": "https://good.example", "time": 100},
                "corrupt-history-element"
              ]
            }
            """.trimIndent()
        )
        val parsed = BrowserState.fromJson(raw)
        assertNotNull(parsed)
        assertEquals(10L, parsed!!.currentSpaceId)
        assertTrue("idSeq must advance past max loaded ID", parsed.newId() > 500L)
        assertEquals(1, parsed.history.size)
        assertEquals("https://good.example", parsed.history.first().url)
        assertTrue(500L in parsed.allValidTabIds())

        val withoutHistory = serializeBrowserState(parsed, includeHistory = false, includeArchive = false)
        assertEquals(0, withoutHistory.getJSONArray("history").length())
    }

    @Test
    fun repinMovesStockHomeToCurrentPageOnlyWhenDrifted() {
        val tab = TabData(1L, "https://example.com/a", "A", pinned = true)
        assertFalse(tab.repin())
        tab.url = "https://example.com/b"
        tab.title = "B"
        assertTrue(tab.repin())
        assertEquals("https://example.com/b", tab.pinnedUrl)
        assertEquals("B", tab.pinnedTitle)
        assertFalse(tab.hasDriftedFromPinnedUrl())
    }

    @Test
    fun repinFavoriteRefusesAnotherTilesPage() {
        val moved = FavoriteData("A", "https://example.com/a", tabId = 1L)
        val other = FavoriteData("B", "https://example.org/", tabId = 2L)
        val state = BrowserState(mutableListOf(SpaceData(10L, "S", 0)), 10L, favorites = mutableListOf(moved, other))
        assertFalse(state.repinFavorite(moved))
        moved.currentUrl = "https://example.org/"
        assertFalse(state.repinFavorite(moved))
        moved.currentUrl = "https://example.com/next"
        assertTrue(state.repinFavorite(moved))
        assertEquals("https://example.com/next", moved.url)
        assertFalse(moved.hasDrifted())
    }
}
