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
}
