package ai.muse.archproto

import java.net.URLEncoder

const val NEW_TAB_URL = "arch://newtab"
const val NEW_TAB_TITLE = "新しいタブ"

fun isNewTabUrl(url: String?): Boolean = url == NEW_TAB_URL

enum class CommandItemKind {
    URL,
    SEARCH,
    TAB,
    PINNED,
    FAVORITE,
    HISTORY,
    ARCHIVE
}

data class CommandResult(
    val kind: CommandItemKind,
    val title: String,
    val subtitle: String,
    val url: String,
    val tabId: Long? = null,
    val spaceId: Long? = null,
    val spaceName: String? = null,
    val spaceColor: Int? = null,
    val isCurrentSpace: Boolean = true,
    val score: Int = 0
)

/**
 * Desktop Arc-style unified command bar search engine.
 * Ranks open tabs, pinned/stocked tabs, favorites, history, archive,
 * direct URL navigation, and web search with zero external dependencies.
 */
object CommandSearch {

    private val schemeRegex = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val hostLikeRegex = Regex("^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?(/.*)?$")
    private val ipLikeRegex = Regex("^(\\d{1,3}\\.){3}\\d{1,3}(:\\d+)?(/.*)?$")
    private val localhostRegex = Regex("^localhost(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE)

    fun looksLikeUrl(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.contains(" ") || s.contains("　")) return false
        return schemeRegex.containsMatchIn(s) ||
            hostLikeRegex.matches(s) ||
            ipLikeRegex.matches(s) ||
            localhostRegex.matches(s)
    }

    fun normalizeUrl(raw: String): String {
        val s = raw.trim()
        return when {
            s.startsWith("http://", ignoreCase = true) ||
                s.startsWith("https://", ignoreCase = true) -> s
            localhostRegex.matches(s) || ipLikeRegex.matches(s) -> "http://$s"
            else -> "https://$s"
        }
    }

    fun searchEngineLabel(engineId: String): String = when (engineId) {
        "duckduckgo" -> "DuckDuckGo"
        "kagi" -> "Kagi"
        "perplexity" -> "Perplexity"
        else -> "Google"
    }

    fun buildSearchUrl(query: String, engineId: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return when (engineId) {
            "duckduckgo" -> "https://duckduckgo.com/?q=$encoded"
            "kagi" -> "https://kagi.com/search?q=$encoded"
            "perplexity" -> "https://www.perplexity.ai/search?q=$encoded"
            else -> "https://www.google.com/search?q=$encoded"
        }
    }

    fun compactUrl(url: String): String {
        return url
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removeSuffix("/")
    }

    private fun kindPriority(kind: CommandItemKind): Int = when (kind) {
        CommandItemKind.TAB -> 5
        CommandItemKind.PINNED -> 4
        CommandItemKind.FAVORITE -> 3
        CommandItemKind.HISTORY -> 2
        CommandItemKind.ARCHIVE -> 1
        CommandItemKind.URL -> 0
        CommandItemKind.SEARCH -> 0
    }

    private fun matchScore(
        tokens: List<String>,
        title: String,
        url: String,
        extra: String = ""
    ): Int? {
        val tLow = title.lowercase()
        val uLow = compactUrl(url).lowercase()
        val eLow = extra.lowercase()
        var score = 0
        for (tok in tokens) {
            val inTitle = tLow.contains(tok)
            val inUrl = uLow.contains(tok)
            val inExtra = eLow.isNotEmpty() && eLow.contains(tok)
            if (!inTitle && !inUrl && !inExtra) return null

            if (inTitle) {
                score += 40
                if (tLow.startsWith(tok)) score += 35
                else if (tLow.contains(" $tok") || tLow.contains("/$tok") || tLow.contains("-$tok")) score += 20
            }
            if (inUrl) {
                score += 25
                if (uLow.startsWith(tok)) score += 30
                else if (uLow.contains(".$tok") || uLow.contains("/$tok")) score += 15
            }
            if (inExtra) {
                score += 10
            }
        }
        return score
    }

    fun query(
        state: BrowserState,
        rawQuery: String,
        excludeTabId: Long? = null,
        limit: Int = 12
    ): List<CommandResult> {
        val q = rawQuery.trim()
        val currentSpaceId = state.currentSpaceId

        if (q.isEmpty()) {
            val seen = mutableSetOf<String>()
            val out = mutableListOf<CommandResult>()

            // Favorites first (like Arc's top pinned icons)
            for (fav in state.favorites.take(4)) {
                if (fav.url.isBlank() || isNewTabUrl(fav.url)) continue
                if (!seen.add(fav.url)) continue
                out += CommandResult(
                    kind = CommandItemKind.FAVORITE,
                    title = fav.name.ifBlank { compactUrl(fav.url) },
                    subtitle = compactUrl(fav.url),
                    url = fav.url
                )
            }

            // Open tabs (current space first, then other spaces)
            val tabCandidates = state.spaces.flatMap { sp ->
                sp.tabs.map { sp to it }
            }.filter { (_, tab) ->
                tab.id != excludeTabId && tab.url.isNotBlank() && !isNewTabUrl(tab.url)
            }.sortedWith(
                compareByDescending<Pair<SpaceData, TabData>> { it.first.id == currentSpaceId }
                    .thenByDescending { it.second.lastActiveTime }
            )
            var tabCount = 0
            for ((sp, tab) in tabCandidates) {
                if (tabCount >= 4) break
                if (!seen.add(tab.url)) continue
                out += CommandResult(
                    kind = if (tab.pinned) CommandItemKind.PINNED else CommandItemKind.TAB,
                    title = tab.displayTitle,
                    subtitle = compactUrl(tab.url),
                    url = tab.url,
                    tabId = tab.id,
                    spaceId = sp.id,
                    spaceName = sp.name,
                    spaceColor = sp.color,
                    isCurrentSpace = sp.id == currentSpaceId
                )
                tabCount++
            }

            // Recent history
            var histCount = 0
            for (h in state.history) {
                if (histCount >= 6) break
                if (h.url.isBlank() || isNewTabUrl(h.url)) continue
                if (!seen.add(h.url)) continue
                out += CommandResult(
                    kind = CommandItemKind.HISTORY,
                    title = h.title.ifBlank { compactUrl(h.url) },
                    subtitle = compactUrl(h.url),
                    url = h.url
                )
                histCount++
            }

            return out.take(limit)
        }

        val tokens = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val byUrl = mutableMapOf<String, CommandResult>()

        fun consider(item: CommandResult) {
            val prev = byUrl[item.url]
            if (prev == null ||
                kindPriority(item.kind) > kindPriority(prev.kind) ||
                (kindPriority(item.kind) == kindPriority(prev.kind) && item.score > prev.score)
            ) {
                byUrl[item.url] = item
            }
        }

        // Open & pinned tabs across all spaces
        for (sp in state.spaces) {
            val isCur = sp.id == currentSpaceId
            for (tab in sp.tabs) {
                if (tab.id == excludeTabId || tab.url.isBlank() || isNewTabUrl(tab.url)) continue
                val base = matchScore(tokens, tab.displayTitle, tab.url, sp.name) ?: continue
                val kind = if (tab.pinned) CommandItemKind.PINNED else CommandItemKind.TAB
                val boost = (if (tab.pinned) 35 else 45) + (if (isCur) 15 else 0)
                consider(
                    CommandResult(
                        kind = kind,
                        title = tab.displayTitle,
                        subtitle = compactUrl(tab.url),
                        url = tab.url,
                        tabId = tab.id,
                        spaceId = sp.id,
                        spaceName = sp.name,
                        spaceColor = sp.color,
                        isCurrentSpace = isCur,
                        score = base + boost
                    )
                )
            }
        }

        // Favorites (bookmarks grid)
        for (fav in state.favorites) {
            if (fav.url.isBlank() || isNewTabUrl(fav.url)) continue
            val base = matchScore(tokens, fav.name, fav.url) ?: continue
            consider(
                CommandResult(
                    kind = CommandItemKind.FAVORITE,
                    title = fav.name.ifBlank { compactUrl(fav.url) },
                    subtitle = compactUrl(fav.url),
                    url = fav.url,
                    score = base + 30
                )
            )
        }

        // History
        for ((idx, h) in state.history.withIndex()) {
            if (h.url.isBlank() || isNewTabUrl(h.url)) continue
            val base = matchScore(tokens, h.title, h.url) ?: continue
            val recencyBonus = (20 - idx / 10).coerceAtLeast(0)
            consider(
                CommandResult(
                    kind = CommandItemKind.HISTORY,
                    title = h.title.ifBlank { compactUrl(h.url) },
                    subtitle = compactUrl(h.url),
                    url = h.url,
                    score = base + recencyBonus
                )
            )
        }

        // Archive
        for ((idx, a) in state.archive.withIndex()) {
            if (a.url.isBlank() || isNewTabUrl(a.url)) continue
            val base = matchScore(tokens, a.title, a.url) ?: continue
            val recencyBonus = (10 - idx / 10).coerceAtLeast(0)
            consider(
                CommandResult(
                    kind = CommandItemKind.ARCHIVE,
                    title = a.title.ifBlank { compactUrl(a.url) },
                    subtitle = compactUrl(a.url),
                    url = a.url,
                    score = base + recencyBonus
                )
            )
        }

        val ranked = byUrl.values.sortedByDescending { it.score }
        val isUrl = looksLikeUrl(q)
        val engineName = searchEngineLabel(state.searchEngine)
        val searchAction = CommandResult(
            kind = CommandItemKind.SEARCH,
            title = q,
            subtitle = "${engineName}で検索",
            url = buildSearchUrl(q, state.searchEngine),
            score = if (isUrl) -10 else 1000
        )

        val result = mutableListOf<CommandResult>()
        if (isUrl) {
            val normalized = normalizeUrl(q)
            val urlAction = CommandResult(
                kind = CommandItemKind.URL,
                title = compactUrl(normalized),
                subtitle = "URLを開く",
                url = normalized,
                score = 1000
            )
            result += urlAction
            result += ranked.filter { it.url != normalized }.take((limit - 2).coerceAtLeast(0))
            result += searchAction
        } else {
            result += searchAction
            result += ranked.take((limit - 1).coerceAtLeast(0))
        }
        return result.take(limit)
    }
}
