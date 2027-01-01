package ai.muse.archproto

import org.json.JSONArray
import java.net.URLEncoder

const val NEW_TAB_URL = "arch://newtab"
const val NEW_TAB_TITLE = "新しいタブ"

fun isNewTabUrl(url: String?): Boolean = url == NEW_TAB_URL

/** 閲覧履歴やタブの現在地として残すページか。空ウィンドウや埋め込みデータは除く。 */
internal fun isHistoryRecordableUrl(url: String): Boolean =
    url.isNotBlank() && !isNewTabUrl(url) && !url.startsWith("about:") && !url.startsWith("data:")

enum class CommandSearchMode(
    val id: String,
    val label: String,
    val description: String,
    val hintText: String
) {
    NORMAL("normal", "通常", "Web検索とすべての候補", "検索または URL を入力..."),
    HISTORY("history", "履歴", "最近見たページをさかのぼって検索", "履歴を検索..."),
    PICKER("picker", "モード選択", "検索対象を選択", "モードを選ぶか名前で絞り込み..."),
    ARCHIVE("archive", "アーカイブ", "アーカイブ済みのタブ・履歴から復元", "アーカイブを検索..."),
    STOCK("stock", "ストック", "固定タブ・フォルダ内ストックを開く", "ストックを検索..."),
    TABS("tabs", "タブ", "全スペースの開いているタブへ移動", "開いているタブを検索..."),
    FAVORITES("favorites", "お気に入り", "お気に入りグリッドから即起動", "お気に入りを検索..."),
    ACTIONS("actions", "操作", "リーダー表示・PC版・設定を実行", "操作を検索...");

    companion object {
        val selectableModes: List<CommandSearchMode> = listOf(
            HISTORY, ARCHIVE, STOCK, TABS, FAVORITES, ACTIONS
        )

        fun fromId(id: String): CommandSearchMode? = values().firstOrNull { it.id == id }
    }
}

enum class CommandItemKind {
    URL,
    SEARCH,
    QUICK_SEARCH,
    SUGGESTION,
    TAB,
    PINNED,
    FAVORITE,
    HISTORY,
    ARCHIVE,
    MODE_OPTION,
    ACTION
}

data class QuickSearchEngine(
    val prefix: String,
    val label: String,
    val urlTemplate: String
)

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
    val score: Int = 0,
    val badgeLabel: String? = null
)

/**
 * Desktop Arc-style unified command bar search engine.
 * Ranks open tabs, pinned/stocked tabs, favorites, history, archive,
 * direct URL navigation, and web search with zero external dependencies.
 */
object CommandSearch {

    private val httpSchemeRegex = Regex("^https?://[^\\s]+", RegexOption.IGNORE_CASE)
    private val hostLikeRegex = Regex("^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?([/?#].*)?$")
    private val ipLikeRegex = Regex("^(\\d{1,3}\\.){3}\\d{1,3}(:\\d+)?([/?#].*)?$")
    private val localhostRegex = Regex("^localhost(:\\d+)?([/?#].*)?$", RegexOption.IGNORE_CASE)
    private val ipv6BracketRegex = Regex("^\\[[0-9a-fA-F:]+\\](:\\d+)?([/?#].*)?$")
    private val whitespaceRegex = Regex("\\s+")
    private const val MAX_OPEN_PAGES_FIRST = 3
    private val OPEN_PAGE_KINDS = setOf(CommandItemKind.TAB, CommandItemKind.PINNED, CommandItemKind.FAVORITE)
    private const val MAX_SUGGEST_BYTES = 64 * 1024

    fun looksLikeUrl(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() || it == '　' }) return false
        if (httpSchemeRegex.matches(s)) {
            return UrlPolicy.extractHost(s) != null
        }
        if (ipLikeRegex.matches(s)) {
            val hostPart = s.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
            return UrlPolicy.isIpv4Literal(hostPart)
        }
        return hostLikeRegex.matches(s) ||
            localhostRegex.matches(s) ||
            ipv6BracketRegex.matches(s)
    }

    fun normalizeUrl(raw: String): String {
        val s = raw.trim()
        if (s.startsWith("http://", ignoreCase = true) ||
            s.startsWith("https://", ignoreCase = true)
        ) {
            return s
        }
        val hostPart = s.substringBefore('/').substringBefore('?').substringBefore('#')
            .let { if (it.startsWith("[")) it.substringBefore(']') + "]" else it.substringBefore(':') }
        return if (UrlPolicy.isStrictlyPrivateOrLocalHost(hostPart)) {
            "http://$s"
        } else {
            "https://$s"
        }
    }

    val quickSearchEngines: List<QuickSearchEngine> = listOf(
        QuickSearchEngine("@yt", "YouTube", "https://www.youtube.com/results?search_query=%s"),
        QuickSearchEngine("@gh", "GitHub", "https://github.com/search?q=%s"),
        QuickSearchEngine("@wiki", "Wikipedia", "https://ja.wikipedia.org/w/index.php?search=%s"),
        QuickSearchEngine("@x", "X", "https://x.com/search?q=%s"),
        QuickSearchEngine("@r", "Reddit", "https://www.reddit.com/search/?q=%s"),
        QuickSearchEngine("@amz", "Amazon", "https://www.amazon.co.jp/s?k=%s"),
        QuickSearchEngine("@map", "Google Maps", "https://www.google.com/maps/search/%s"),
        QuickSearchEngine("@g", "Google", "https://www.google.com/search?q=%s"),
        QuickSearchEngine("@ddg", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        QuickSearchEngine("@kagi", "Kagi", "https://kagi.com/search?q=%s"),
        QuickSearchEngine("@pplx", "Perplexity", "https://www.perplexity.ai/search?q=%s")
    )

    /**
     * Parses a `@prefix query` quick search (e.g. `@yt lofi beats`).
     * Returns `(engine, query)` when a known prefix is followed by a non-empty query.
     */
    fun parseQuickSearch(raw: String): Pair<QuickSearchEngine, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("@")) return null
        val spaceIdx = trimmed.indexOfFirst { it == ' ' || it == '　' }
        if (spaceIdx <= 1) return null
        val prefix = trimmed.substring(0, spaceIdx).lowercase()
        val query = trimmed.substring(spaceIdx + 1).trim()
        if (query.isEmpty()) return null
        val engine = quickSearchEngines.firstOrNull { it.prefix == prefix } ?: return null
        return engine to query
    }

    /** Returns quick-search hints when the user is typing `@` or a partial prefix like `@y`. */
    fun matchingQuickSearchHints(raw: String): List<QuickSearchEngine> {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("@") || trimmed.contains(' ') || trimmed.contains('　')) {
            return emptyList()
        }
        val low = trimmed.lowercase()
        return quickSearchEngines.filter { it.prefix.startsWith(low) }
    }

    fun buildQuickSearchUrl(engine: QuickSearchEngine, query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return engine.urlTemplate.replace("%s", encoded)
    }

    fun resolveNavigationUrl(raw: String, engineId: String): String {
        val trimmed = raw.trim()
        parseQuickSearch(trimmed)?.let { (engine, q) ->
            return buildQuickSearchUrl(engine, q)
        }
        return if (looksLikeUrl(trimmed)) {
            normalizeUrl(trimmed)
        } else {
            buildSearchUrl(trimmed, engineId)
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

    /** 空欄で空白（半角/全角）を押したときのパターンA状態遷移。 */
    fun nextModeOnEmptySpace(current: CommandSearchMode): CommandSearchMode = when (current) {
        CommandSearchMode.NORMAL -> CommandSearchMode.HISTORY
        CommandSearchMode.HISTORY -> CommandSearchMode.PICKER
        CommandSearchMode.PICKER -> CommandSearchMode.NORMAL
        else -> CommandSearchMode.PICKER
    }

    fun isSingleLeadingSpace(raw: String): Boolean = raw == " " || raw == "　"

    private data class CommandActionDef(
        val id: String,
        val title: String,
        val subtitle: String,
        val keywords: String
    )

    private val builtInActions = listOf(
        CommandActionDef("arch://action/reader", "リーダー表示を切り替え", "記事本文をすっきり表示", "reader リーダー 記事"),
        CommandActionDef("arch://action/desktop", "PC版サイト表示を切り替え", "このサイトのPC版/モバイル版を切替", "desktop pc デスクトップ"),
        CommandActionDef("arch://action/find", "ページ内を検索", "開いているページ内の文字を検索", "find 検索 ページ内"),
        CommandActionDef("arch://action/history", "履歴・アーカイブを開く", "タイムライン履歴画面を表示", "history archive 履歴 アーカイブ"),
        CommandActionDef("arch://action/settings", "設定を開く", "サイト設定とすべての設定を表示", "settings 設定"),
        CommandActionDef("arch://action/new_space", "新しいスペースを作成", "スペース追加ポップアップを開く", "space スペース 追加")
    )

    private fun kindPriority(kind: CommandItemKind): Int = when (kind) {
        CommandItemKind.TAB -> 5
        CommandItemKind.PINNED -> 4
        CommandItemKind.FAVORITE -> 3
        CommandItemKind.HISTORY -> 2
        CommandItemKind.ARCHIVE -> 1
        CommandItemKind.URL -> 0
        CommandItemKind.SEARCH -> 0
        CommandItemKind.QUICK_SEARCH -> 0
        CommandItemKind.SUGGESTION -> 0
        CommandItemKind.MODE_OPTION -> 0
        CommandItemKind.ACTION -> 0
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

    /**
     * Fetch live search suggestions (OpenSearch JSON array format).
     * Returns an empty list on network/parse error. Call off the main thread.
     */
    fun fetchSuggestions(query: String, engineId: String, maxCount: Int = 5): List<String> {
        val q = query.trim()
        if (q.isEmpty() || q.startsWith("@") || looksLikeUrl(q)) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        // プライバシー保護: Kagi / Perplexity 選択時は他社 (Google) へ入力クエリを送信しない。
        val endpoint = when (engineId) {
            "duckduckgo" -> "https://duckduckgo.com/ac/?q=$encoded&type=list"
            "google" -> "https://suggestqueries.google.com/complete/search?client=firefox&hl=ja&ie=utf-8&oe=utf-8&q=$encoded"
            else -> return emptyList()
        }
        return try {
            val body = SafeHttpClient.getTextUtf8(
                urlString = endpoint,
                maxBytes = MAX_SUGGEST_BYTES,
                connectTimeoutMs = 2_500,
                readTimeoutMs = 2_500
            ) ?: return emptyList()
            val arr = JSONArray(body)
            val list = arr.optJSONArray(1) ?: return emptyList()
            val out = mutableListOf<String>()
            val qLow = q.lowercase()
            for (i in 0 until list.length()) {
                val s = list.optString(i, "").trim()
                if (s.isNotEmpty() && s.lowercase() != qLow && out.none { it.equals(s, ignoreCase = true) }) {
                    out += s
                    if (out.size >= maxCount) break
                }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun query(
        state: BrowserState,
        rawQuery: String,
        excludeTabId: Long? = null,
        suggestions: List<String> = emptyList(),
        limit: Int = 14,
        mode: CommandSearchMode = CommandSearchMode.NORMAL
    ): List<CommandResult> {
        val q = rawQuery.trim()
        val currentSpaceId = state.currentSpaceId

        if (mode != CommandSearchMode.NORMAL) {
            return queryScopedMode(state, q, mode, excludeTabId, limit)
        }

        // Quick-search prefix hints when typing `@` or `@y` without a query yet.
        val quickHints = matchingQuickSearchHints(q)
        if (quickHints.isNotEmpty()) {
            return quickHints.take(limit).map { eng ->
                CommandResult(
                    kind = CommandItemKind.QUICK_SEARCH,
                    title = "${eng.prefix}  ${eng.label}",
                    subtitle = "${eng.label} を直接検索（タップで入力）",
                    url = eng.prefix,
                    badgeLabel = eng.prefix
                )
            }
        }

        // Active `@prefix query` quick search (e.g. `@yt kotlin`).
        val quickMatch = parseQuickSearch(q)
        if (quickMatch != null) {
            val (eng, subQuery) = quickMatch
            return listOf(
                CommandResult(
                    kind = CommandItemKind.SEARCH,
                    title = subQuery,
                    subtitle = "${eng.label}で検索",
                    url = buildQuickSearchUrl(eng, subQuery),
                    score = 1000,
                    badgeLabel = eng.label
                )
            )
        }

        if (q.isEmpty()) {
            val seen = mutableSetOf<String>()
            val out = mutableListOf<CommandResult>()

            // Tabs grouped per space (current space first), up to 5 per space.
            // Favorites are intentionally omitted here because the sidebar grid
            // already gives them prominent placement.
            val orderedSpaces = state.spaces.sortedByDescending { it.id == currentSpaceId }
            for (sp in orderedSpaces) {
                val tabs = sp.tabs
                    .filter { it.id != excludeTabId && it.url.isNotBlank() && !isNewTabUrl(it.url) }
                    .sortedByDescending { it.lastActiveTime }
                    .take(5)
                for (tab in tabs) {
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
                    seen += tab.url
                }
            }

            // Recent history underneath
            var histCount = 0
            for (h in state.history) {
                if (histCount >= 10) break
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

        val tokens = q.lowercase().split(whitespaceRegex).filter { it.isNotEmpty() }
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
                val label = if (tab.pinned) tab.sidebarLabel() else tab.displayTitle
                val base = matchScore(tokens, label, tab.url, sp.name) ?: continue
                val kind = if (tab.pinned) CommandItemKind.PINNED else CommandItemKind.TAB
                val boost = (if (tab.pinned) 35 else 45) + (if (isCur) 15 else 0)
                consider(
                    CommandResult(
                        kind = kind,
                        title = label,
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

        // Favorites
        for (fav in state.favorites) {
            val url = fav.effectiveUrl
            if (fav.tabId == excludeTabId || url.isBlank() || isNewTabUrl(url)) continue
            val base = matchScore(tokens, fav.displayTitle, url, fav.name) ?: continue
            consider(
                CommandResult(
                    kind = CommandItemKind.FAVORITE,
                    title = fav.displayTitle,
                    subtitle = compactUrl(url),
                    url = url,
                    tabId = fav.tabId,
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

        val suggestionItems = if (isUrl) {
            emptyList()
        } else {
            suggestions
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(q, ignoreCase = true) }
                .distinctBy { it.lowercase() }
                .take(5)
                .map { s ->
                    CommandResult(
                        kind = CommandItemKind.SUGGESTION,
                        title = s,
                        subtitle = "${engineName}で検索",
                        url = buildSearchUrl(s, state.searchEngine),
                        score = 900
                    )
                }
        }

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
            // キーボード表示中は数件しか見えないため、開いているタブを検索候補より先に出す。
            val open = ranked.filter { it.kind in OPEN_PAGE_KINDS }.take(MAX_OPEN_PAGES_FIRST)
            result += searchAction
            result += open
            result += suggestionItems
            result += ranked - open.toSet()
        }
        return result.take(limit)
    }

    private fun queryScopedMode(
        state: BrowserState,
        q: String,
        mode: CommandSearchMode,
        excludeTabId: Long?,
        limit: Int
    ): List<CommandResult> {
        val tokens = if (q.isEmpty()) emptyList() else q.lowercase().split(whitespaceRegex).filter { it.isNotEmpty() }
        val currentSpaceId = state.currentSpaceId
        val orderedSpaces = state.spaces.sortedByDescending { it.id == currentSpaceId }

        return when (mode) {
            CommandSearchMode.PICKER -> {
                CommandSearchMode.selectableModes.mapNotNull { m ->
                    if (tokens.isNotEmpty() && matchScore(tokens, m.label, m.id, m.description) == null) {
                        return@mapNotNull null
                    }
                    CommandResult(
                        kind = CommandItemKind.MODE_OPTION,
                        title = m.label,
                        subtitle = m.description,
                        url = m.id,
                        badgeLabel = "選択"
                    )
                }.take(limit)
            }
            CommandSearchMode.HISTORY -> {
                val out = mutableListOf<CommandResult>()
                val seen = mutableSetOf<String>()
                for ((idx, h) in state.history.withIndex()) {
                    if (h.url.isBlank() || isNewTabUrl(h.url)) continue
                    if (!seen.add(h.url)) continue
                    val score = if (tokens.isEmpty()) (1000 - idx) else {
                        val base = matchScore(tokens, h.title, h.url) ?: continue
                        base + (20 - idx / 10).coerceAtLeast(0)
                    }
                    out += CommandResult(
                        kind = CommandItemKind.HISTORY,
                        title = h.title.ifBlank { compactUrl(h.url) },
                        subtitle = compactUrl(h.url),
                        url = h.url,
                        score = score
                    )
                }
                (if (tokens.isEmpty()) out else out.sortedByDescending { it.score }).take(limit)
            }
            CommandSearchMode.ARCHIVE -> {
                val out = mutableListOf<CommandResult>()
                val seen = mutableSetOf<String>()
                for ((idx, a) in state.archive.withIndex()) {
                    if (a.url.isBlank() || isNewTabUrl(a.url)) continue
                    if (!seen.add(a.url)) continue
                    val score = if (tokens.isEmpty()) (1000 - idx) else {
                        val base = matchScore(tokens, a.title, a.url) ?: continue
                        base + (20 - idx / 10).coerceAtLeast(0)
                    }
                    out += CommandResult(
                        kind = CommandItemKind.ARCHIVE,
                        title = a.title.ifBlank { compactUrl(a.url) },
                        subtitle = compactUrl(a.url),
                        url = a.url,
                        score = score
                    )
                }
                (if (tokens.isEmpty()) out else out.sortedByDescending { it.score }).take(limit)
            }
            CommandSearchMode.STOCK -> {
                val out = mutableListOf<CommandResult>()
                for (sp in orderedSpaces) {
                    val isCur = sp.id == currentSpaceId
                    for (tab in sp.tabs) {
                        if (!tab.pinned || tab.id == excludeTabId || tab.url.isBlank() || isNewTabUrl(tab.url)) continue
                        val score = if (tokens.isEmpty()) (if (isCur) 100 else 50) else {
                            val base = matchScore(tokens, tab.sidebarLabel(), tab.url, sp.name) ?: continue
                            base + if (isCur) 15 else 0
                        }
                        out += CommandResult(
                            kind = CommandItemKind.PINNED,
                            title = tab.sidebarLabel(),
                            subtitle = compactUrl(tab.url),
                            url = tab.url,
                            tabId = tab.id,
                            spaceId = sp.id,
                            spaceName = sp.name,
                            spaceColor = sp.color,
                            isCurrentSpace = isCur,
                            score = score
                        )
                    }
                }
                (if (tokens.isEmpty()) out else out.sortedByDescending { it.score }).take(limit)
            }
            CommandSearchMode.TABS -> {
                val out = mutableListOf<CommandResult>()
                for (sp in orderedSpaces) {
                    val isCur = sp.id == currentSpaceId
                    val tabs = sp.tabs
                        .filter { it.id != excludeTabId && it.url.isNotBlank() && !isNewTabUrl(it.url) }
                        .sortedByDescending { it.lastActiveTime }
                    for (tab in tabs) {
                        val score = if (tokens.isEmpty()) (if (isCur) 100 else 50) else {
                            val base = matchScore(tokens, tab.displayTitle, tab.url, sp.name) ?: continue
                            base + if (isCur) 15 else 0
                        }
                        out += CommandResult(
                            kind = if (tab.pinned) CommandItemKind.PINNED else CommandItemKind.TAB,
                            title = tab.displayTitle,
                            subtitle = compactUrl(tab.url),
                            url = tab.url,
                            tabId = tab.id,
                            spaceId = sp.id,
                            spaceName = sp.name,
                            spaceColor = sp.color,
                            isCurrentSpace = isCur,
                            score = score
                        )
                    }
                }
                (if (tokens.isEmpty()) out else out.sortedByDescending { it.score }).take(limit)
            }
            CommandSearchMode.FAVORITES -> {
                val out = mutableListOf<CommandResult>()
                for ((idx, fav) in state.favorites.withIndex()) {
                    val url = fav.effectiveUrl
                    val score = if (tokens.isEmpty()) (1000 - idx) else {
                        matchScore(tokens, fav.displayTitle, url, fav.name) ?: continue
                    }
                    out += CommandResult(
                        kind = CommandItemKind.FAVORITE,
                        title = fav.displayTitle,
                        subtitle = compactUrl(url),
                        url = url,
                        tabId = fav.tabId,
                        score = score
                    )
                }
                (if (tokens.isEmpty()) out else out.sortedByDescending { it.score }).take(limit)
            }
            CommandSearchMode.ACTIONS -> {
                builtInActions.mapNotNull { act ->
                    val score = if (tokens.isEmpty()) 100 else {
                        matchScore(tokens, act.title, act.subtitle, act.keywords) ?: return@mapNotNull null
                    }
                    CommandResult(
                        kind = CommandItemKind.ACTION,
                        title = act.title,
                        subtitle = act.subtitle,
                        url = act.id,
                        score = score,
                        badgeLabel = "操作"
                    )
                }.let { list -> if (tokens.isEmpty()) list else list.sortedByDescending { it.score } }
                    .take(limit)
            }
            CommandSearchMode.NORMAL -> emptyList()
        }
    }
}
