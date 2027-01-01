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
    fun query_putsOpenTabsBeforeSuggestionsButAfterSearch() {
        val state = BrowserState.seedForTest()
        state.addHistory("zigzag history", "https://example.invalid/zigzag", 1L)
        val kinds = CommandSearch.query(state, "zigzag", suggestions = listOf("zigzag とは")).map { it.kind }
        assertEquals(
            listOf(CommandItemKind.SEARCH, CommandItemKind.TAB, CommandItemKind.SUGGESTION, CommandItemKind.HISTORY),
            kinds
        )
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

    @Test
    fun emptySpaceMode_transitionsFollowPatternA() {
        assertTrue(CommandSearch.isSingleLeadingSpace(" "))
        assertTrue(CommandSearch.isSingleLeadingSpace("　"))
        assertFalse(CommandSearch.isSingleLeadingSpace("  "))
        assertFalse(CommandSearch.isSingleLeadingSpace("a "))

        assertEquals(CommandSearchMode.HISTORY, CommandSearch.nextModeOnEmptySpace(CommandSearchMode.NORMAL))
        assertEquals(CommandSearchMode.PICKER, CommandSearch.nextModeOnEmptySpace(CommandSearchMode.HISTORY))
        assertEquals(CommandSearchMode.NORMAL, CommandSearch.nextModeOnEmptySpace(CommandSearchMode.PICKER))
        assertEquals(CommandSearchMode.PICKER, CommandSearch.nextModeOnEmptySpace(CommandSearchMode.ARCHIVE))
        assertEquals(CommandSearchMode.PICKER, CommandSearch.nextModeOnEmptySpace(CommandSearchMode.STOCK))
    }

    @Test
    fun scopedModes_filterOnlyTargetSourceWithoutWebSearch() {
        val state = BrowserState.seedForTest()
        state.addHistory("Kotlin Flow Guide", "https://kotlinlang.org/flow", 1_700_000_000_000L)
        state.addHistory("Design Note", "https://note.com/design", 1_700_000_001_000L)
        state.addArchive("Archived Article", "https://zenn.dev/archived", 1_700_000_002_000L)

        val historyOnly = CommandSearch.query(state, "kotlin", mode = CommandSearchMode.HISTORY)
        assertEquals(1, historyOnly.size)
        assertEquals(CommandItemKind.HISTORY, historyOnly.first().kind)
        assertTrue(historyOnly.none { it.kind == CommandItemKind.SEARCH })

        val picker = CommandSearch.query(state, "", mode = CommandSearchMode.PICKER)
        assertEquals(CommandSearchMode.selectableModes.size, picker.size)
        assertTrue(picker.all { it.kind == CommandItemKind.MODE_OPTION })

        val archiveOnly = CommandSearch.query(state, "", mode = CommandSearchMode.ARCHIVE)
        assertEquals(1, archiveOnly.size)
        assertEquals(CommandItemKind.ARCHIVE, archiveOnly.first().kind)

        val stockOnly = CommandSearch.query(state, "", mode = CommandSearchMode.STOCK)
        assertEquals(1, stockOnly.size)
        assertEquals(CommandItemKind.PINNED, stockOnly.first().kind)

        val favOnly = CommandSearch.query(state, "you", mode = CommandSearchMode.FAVORITES)
        assertEquals(1, favOnly.size)
        assertEquals(CommandItemKind.FAVORITE, favOnly.first().kind)

        val actions = CommandSearch.query(state, "リーダー", mode = CommandSearchMode.ACTIONS)
        assertEquals(1, actions.size)
        assertEquals(CommandItemKind.ACTION, actions.first().kind)
    }

    @Test
    fun normalQuery_includesFavoritesAndSafeUrlNormalization() {
        val state = BrowserState.defaults()
        val favHits = CommandSearch.query(state, "youtube")
        assertTrue(favHits.any { it.kind == CommandItemKind.FAVORITE && it.url.contains("youtube.com") })

        // Public IPv4 upgrades to https:// while private IPv4 stays http://
        assertEquals("https://93.184.216.34", CommandSearch.normalizeUrl("93.184.216.34"))
        assertEquals("http://192.168.1.10:8080", CommandSearch.normalizeUrl("192.168.1.10:8080"))
        assertFalse(CommandSearch.looksLikeUrl("file:///etc/hosts"))
        assertFalse(CommandSearch.looksLikeUrl("http://"))

        // Privacy: Kagi / Perplexity do not send queries to Google suggest
        assertEquals(emptyList<String>(), CommandSearch.fetchSuggestions("secret query", "kagi"))
        assertEquals(emptyList<String>(), CommandSearch.fetchSuggestions("secret query", "perplexity"))
    }
}
