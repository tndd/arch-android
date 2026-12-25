package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSearchTest {

    @Test
    fun looksLikeUrl_detectsUrlsAndRejectsSearchQueries() {
        assertTrue(CommandSearch.looksLikeUrl("https://example.com"))
        assertTrue(CommandSearch.looksLikeUrl("example.com/path?q=1"))
        assertTrue(CommandSearch.looksLikeUrl("localhost:8080"))
        assertTrue(CommandSearch.looksLikeUrl("192.168.1.1/admin"))
        assertFalse(CommandSearch.looksLikeUrl("kotlin tutorial"))
        assertFalse(CommandSearch.looksLikeUrl("日本語 検索"))
        assertFalse(CommandSearch.looksLikeUrl(""))
    }

    @Test
    fun normalizeUrl_addsAppropriateScheme() {
        assertEquals("https://example.com", CommandSearch.normalizeUrl("example.com"))
        assertEquals("http://localhost:3000", CommandSearch.normalizeUrl("localhost:3000"))
        assertEquals("http://127.0.0.1:8000", CommandSearch.normalizeUrl("127.0.0.1:8000"))
        assertEquals("https://github.com/tndd/arch", CommandSearch.normalizeUrl("https://github.com/tndd/arch"))
    }

    @Test
    fun buildSearchUrl_supportsAllConfiguredEngines() {
        assertTrue(CommandSearch.buildSearchUrl("hello world", "google").startsWith("https://www.google.com/search?q="))
        assertTrue(CommandSearch.buildSearchUrl("hello", "duckduckgo").startsWith("https://duckduckgo.com/?q="))
        assertTrue(CommandSearch.buildSearchUrl("hello", "kagi").startsWith("https://kagi.com/search?q="))
        assertTrue(CommandSearch.buildSearchUrl("hello", "perplexity").startsWith("https://www.perplexity.ai/search?q="))
    }

    @Test
    fun query_includesSearchAndMatchingOpenTab() {
        val state = BrowserState.seedForTest()
        val results = CommandSearch.query(state, "zigzag")
        assertTrue(results.size >= 2)
        assertEquals(CommandItemKind.SEARCH, results.first().kind)
        assertTrue(results.any { it.kind == CommandItemKind.TAB && it.url.contains("zigzag") })
    }

    @Test
    fun quickSearchPrefixes_resolveHintsAndTargetUrls() {
        val state = BrowserState.seedForTest()

        // Typing `@` or `@y` surfaces quick-search prefix hints
        val allHints = CommandSearch.query(state, "@")
        assertTrue(allHints.isNotEmpty())
        assertTrue(allHints.all { it.kind == CommandItemKind.QUICK_SEARCH })
        val ytHints = CommandSearch.query(state, "@y")
        assertEquals(1, ytHints.size)
        assertEquals("@yt", ytHints.first().url)

        // Typing `@yt lofi beats` produces a direct YouTube search result
        val ytResults = CommandSearch.query(state, "@yt lofi beats")
        assertEquals(1, ytResults.size)
        assertEquals(CommandItemKind.SEARCH, ytResults.first().kind)
        assertEquals("lofi beats", ytResults.first().title)
        assertEquals("YouTube", ytResults.first().badgeLabel)
        assertEquals("https://www.youtube.com/results?search_query=lofi+beats", ytResults.first().url)

        // Direct navigation helper handles @gh, URLs, and fallback search
        assertEquals(
            "https://github.com/search?q=arch-android",
            CommandSearch.resolveNavigationUrl("@GH arch-android", "google")
        )
        assertEquals(
            "https://ja.wikipedia.org/w/index.php?search=Kotlin",
            CommandSearch.resolveNavigationUrl("@wiki Kotlin", "google")
        )
        assertEquals("https://example.com", CommandSearch.resolveNavigationUrl("example.com", "google"))
    }
}
