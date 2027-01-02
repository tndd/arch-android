package ai.muse.archproto

import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** 線の上の点の形。通常の訪問、まとまり、まとまりを開いた中の訪問。 */
internal enum class RailDot { PLAIN, GROUP, CHILD }

/** 線でつながる隣の点。色の境目と長さを決めるのに使う。 */
internal data class RailNode(val spaceId: Long, val dot: RailDot)

internal enum class TimelineLineStyle {
    NONE,
    SOLID,
    DASHED
}

/**
 * Pure-Kotlin data model and builder for the Timeline + Quick-Revisit Library (#21).
 * Kept Android-free so date bucketing, 10-minute dashed session breaks, cross-midnight
 * continuous sessions, and frequent-site aggregation are directly covered by JVM tests.
 */
internal object HistoryTimelineBuilder {

    /** Consecutive same-day entries spaced by >= 10 minutes use a dashed rail. */
    const val TIMELINE_GAP_BREAK_MS: Long = 10L * 60L * 1000L

    data class RawRecord(
        val title: String,
        val url: String,
        val time: Long,
        val isArchive: Boolean,
        val isArchived: Boolean = isArchive,
        val spaceId: Long = 0L
    )

    /** 保存されている1件の訪問を指す。 */
    data class RecordKey(val url: String, val time: Long)

    data class QuickSiteCard(
        val title: String,
        val host: String,
        val url: String,
        val visitCount: Int,
        val isArchive: Boolean,
        val archiveTime: Long = 0L,
        val faviconVersion: Int = 0
    )

    sealed class LibraryItem {
        data class QuickShelf(
            val sectionTitle: String,
            val cards: List<QuickSiteCard>
        ) : LibraryItem()

        data class DateHeader(
            val bucketKey: String,
            val label: String,
            val count: Int,
            val session: Int,
            val dayLevel: Int,
            val passThroughLine: TimelineLineStyle = TimelineLineStyle.NONE,
            /** 日付をまたいで通る線の上下の点。 */
            val above: RailNode? = null,
            val below: RailNode? = null
        ) : LibraryItem()

        data class TimelineEntry(
            val itemKey: String,
            val title: String,
            val url: String,
            val host: String,
            val time: Long,
            val timeLabel: String,
            val isArchive: Boolean,
            val isArchived: Boolean = isArchive,
            val session: Int,
            val spaceId: Long,
            val firstInDay: Boolean,
            val lastInDay: Boolean,
            val topLine: TimelineLineStyle,
            val bottomLine: TimelineLineStyle,
            val query: String,
            val faviconVersion: Int,
            /** まとまりを開いた中の行なら、そのまとまりの [DomainGroup.itemKey]。 */
            val groupKey: String? = null,
            /** この行がまとめている訪問。同じ題名が続いた分は1行になる。 */
            val records: List<RecordKey> = listOf(RecordKey(url, time)),
            val above: RailNode? = null,
            val below: RailNode? = null
        ) : LibraryItem() {
            val nested: Boolean get() = groupKey != null
        }

        /** 連続する同じホストの訪問をまとめた行。[url] と題名の並びは新しい順。 */
        data class DomainGroup(
            val itemKey: String,
            val title: String,
            val url: String,
            val host: String,
            val timeLabel: String,
            val records: List<RecordKey>,
            val expanded: Boolean,
            val spaceId: Long,
            val firstInDay: Boolean,
            val lastInDay: Boolean,
            val topLine: TimelineLineStyle,
            val bottomLine: TimelineLineStyle,
            val faviconVersion: Int,
            val above: RailNode? = null,
            val below: RailNode? = null
        ) : LibraryItem()

        data class EmptyState(
            val isArchive: Boolean,
            val hasQuery: Boolean
        ) : LibraryItem()
    }

    fun extractHost(url: String): String {
        val raw = try {
            URI(url).host
        } catch (_: Exception) {
            null
        }
        return raw?.takeIf { it.isNotBlank() }
            ?: url.removePrefix("https://").removePrefix("http://").substringBefore('/').ifBlank { url }
    }

    /**
     * まとまりの題名。題名の違うものを「、」で並べ、全部に共通する末尾（` - Google 検索` など）は省く。
     */
    fun groupTitle(titles: List<String>): String {
        val distinct = titles.distinct()
        if (distinct.size == 1) return distinct.first()
        val first = distinct.first()
        val suffix = first.lastIndexOf(" - ").takeIf { it > 0 }?.let { first.substring(it) }
        val shared = suffix?.takeIf { s -> distinct.all { it.endsWith(s) && it.length > s.length } }
        return distinct.joinToString("、") { if (shared != null) it.removeSuffix(shared) else it }
    }

    /**
     * Determines the rail connection style between two adjacent records:
     * - Gap < 10m -> [TimelineLineStyle.SOLID] (even when crossing midnight across a date header)
     * - Gap >= 10m on the same day -> [TimelineLineStyle.DASHED]
     * - Gap >= 10m across different days (or invalid timestamps) -> [TimelineLineStyle.NONE]
     */
    fun computeConnectionStyle(
        t1: Long,
        bucket1: String,
        t2: Long,
        bucket2: String
    ): TimelineLineStyle {
        if (t1 <= 0L || t2 <= 0L) return TimelineLineStyle.NONE
        if (abs(t1 - t2) < TIMELINE_GAP_BREAK_MS) return TimelineLineStyle.SOLID
        return if (bucket1 == bucket2) TimelineLineStyle.DASHED else TimelineLineStyle.NONE
    }

    fun build(
        records: List<RawRecord>,
        isArchive: Boolean,
        rawQuery: String,
        nowMillis: Long,
        faviconVersionProvider: (String) -> Int = { 0 },
        showShelf: Boolean = true,
        groupByHost: Boolean = false,
        expandedGroups: Set<String> = emptySet()
    ): List<LibraryItem> {
        val q = rawQuery.trim().lowercase(Locale.ROOT)
        fun matches(rec: RawRecord): Boolean =
            if (q.isEmpty()) true
            else rec.title.lowercase(Locale.ROOT).contains(q) || rec.url.lowercase(Locale.ROOT).contains(q)

        if (records.none(::matches)) {
            return listOf(LibraryItem.EmptyState(isArchive = isArchive, hasQuery = q.isNotEmpty()))
        }

        val items = mutableListOf<LibraryItem>()

        // Quick-revisit shelf (shown when not filtering by search query)
        if (showShelf && q.isEmpty()) {
            val cards = if (isArchive) {
                buildRecentArchiveCards(records, faviconVersionProvider)
            } else {
                buildFrequentSiteCards(records, faviconVersionProvider)
            }
            if (cards.isNotEmpty()) {
                items += LibraryItem.QuickShelf(
                    sectionTitle = if (isArchive) "最近アーカイブ" else "よく見るサイト",
                    cards = cards
                )
            }
        }

        val year = Calendar.getInstance().apply { timeInMillis = nowMillis }.get(Calendar.YEAR)
        val dayFmt = SimpleDateFormat("M/d  EEEE", Locale.JAPAN)
        val otherYearFmt = SimpleDateFormat("yyyy/M/d  EEEE", Locale.JAPAN)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.JAPAN)
        val keyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.JAPAN)
        data class BucketedRecord(val record: RawRecord, val bucketKey: String, val session: Int)

        // 先に全件から連続区間と日別件数を決め、検索で中間の行が消えても線と色を保つ。
        var run = 0
        val all = records.mapIndexed { i, rec ->
            if (i > 0 && computeConnectionStyle(records[i - 1].time, "", rec.time, "") != TimelineLineStyle.SOLID) run++
            BucketedRecord(rec, if (rec.time > 0) keyFmt.format(Date(rec.time)) else "older", run)
        }
        val days = all.groupingBy { it.bucketKey }.eachCount()
        val dayScale = HistoryScale(days.values)
        val bucketed = all.filter { matches(it.record) }
        val bucketCounts = bucketed.groupingBy { it.bucketKey }.eachCount()
        fun line(a: BucketedRecord?, b: BucketedRecord?) = when {
            a == null || b == null -> TimelineLineStyle.NONE
            a.session == b.session -> TimelineLineStyle.SOLID
            a.bucketKey == b.bucketKey -> TimelineLineStyle.DASHED
            else -> TimelineLineStyle.NONE
        }

        // まとめるのは履歴の通常表示だけ。区切りはホストの変化と日付で、時間の空きでは区切らない。
        val grouping = groupByHost && !isArchive && q.isEmpty()
        fun groupHost(rec: RawRecord) = extractHost(rec.url).lowercase(Locale.ROOT).removePrefix("www.")
        fun titleOf(rec: RawRecord) = rec.title.ifBlank { extractHost(rec.url) }
        fun clock(time: Long) = if (time > 0L) timeFmt.format(Date(time)) else "--:--"
        /** [from] から、[same] が続く範囲の最後の添字。 */
        fun runEnd(from: Int, limit: Int, same: (Int) -> Boolean): Int {
            var end = from
            while (end < limit && same(end + 1)) end++
            return end
        }

        /** [from]..[to] の訪問を1行にする。通常の行は1件、まとまりの中では同じ題名の分。 */
        fun entry(from: Int, to: Int, top: TimelineLineStyle, groupKey: String?, lastInDay: Boolean) {
            val cur = bucketed[from]
            val host = extractHost(cur.record.url)
            items += LibraryItem.TimelineEntry(
                itemKey = "${if (isArchive) "a" else "h"}|${cur.record.time}|${cur.record.url}|$from",
                title = titleOf(cur.record),
                url = cur.record.url,
                host = host,
                time = cur.record.time,
                timeLabel = clock(cur.record.time),
                isArchive = isArchive,
                isArchived = cur.record.isArchived,
                session = cur.session,
                spaceId = cur.record.spaceId,
                firstInDay = groupKey == null && bucketed.getOrNull(from - 1)?.bucketKey != cur.bucketKey,
                lastInDay = lastInDay,
                topLine = top,
                bottomLine = line(bucketed[to], bucketed.getOrNull(to + 1)),
                query = rawQuery.trim(),
                faviconVersion = faviconVersionProvider(host),
                groupKey = groupKey,
                records = (from..to).map { RecordKey(bucketed[it].record.url, bucketed[it].record.time) }
            )
        }

        var lastBucketKey: String? = null
        var i = 0
        while (i < bucketed.size) {
            val cur = bucketed[i]
            val prev = bucketed.getOrNull(i - 1)
            val topLine = line(prev, cur)
            if (cur.bucketKey != lastBucketKey) {
                lastBucketKey = cur.bucketKey
                // If this date header splits a <1h cross-midnight session, run the solid line right past it.
                val headerPassThrough = if (prev != null && topLine == TimelineLineStyle.SOLID) {
                    TimelineLineStyle.SOLID
                } else {
                    TimelineLineStyle.NONE
                }
                items += LibraryItem.DateHeader(
                    bucketKey = cur.bucketKey,
                    label = when {
                        cur.record.time <= 0 -> "以前"
                        cur.bucketKey.startsWith("$year-") -> dayFmt.format(Date(cur.record.time))
                        else -> otherYearFmt.format(Date(cur.record.time))
                    },
                    dayLevel = dayScale.level(days.getValue(cur.bucketKey)),
                    count = bucketCounts[cur.bucketKey] ?: 1,
                    session = cur.session,
                    passThroughLine = headerPassThrough
                )
            }

            val end = if (!grouping) i else runEnd(i, bucketed.lastIndex) {
                bucketed[it].bucketKey == cur.bucketKey && bucketed[it].record.spaceId == cur.record.spaceId &&
                    groupHost(bucketed[it].record) == groupHost(cur.record)
            }
            val lastInDay = bucketed.getOrNull(end + 1)?.bucketKey != cur.bucketKey
            if (end == i) {
                entry(i, i, topLine, groupKey = null, lastInDay = lastInDay)
            } else {
                val run = bucketed.subList(i, end + 1)
                val oldest = run.last().record
                // 新しい訪問が上に足されても開いたままになるよう、一番古い訪問で識別する。
                val key = "g|${groupHost(cur.record)}|${oldest.time}|${oldest.url}"
                val expanded = key in expandedGroups
                val host = extractHost(cur.record.url)
                val newest = clock(cur.record.time)
                val first = clock(oldest.time)
                items += LibraryItem.DomainGroup(
                    itemKey = key,
                    title = groupTitle(run.map { titleOf(it.record) }),
                    url = cur.record.url,
                    host = host,
                    timeLabel = if (first == newest) newest else "$first–$newest",
                    records = run.map { RecordKey(it.record.url, it.record.time) },
                    expanded = expanded,
                    spaceId = cur.record.spaceId,
                    firstInDay = prev?.bucketKey != cur.bucketKey,
                    lastInDay = lastInDay && !expanded,
                    topLine = topLine,
                    // 開いている時は線を中の行へつなぐ。
                    bottomLine = if (expanded) TimelineLineStyle.SOLID
                    else line(bucketed[end], bucketed.getOrNull(end + 1)),
                    faviconVersion = faviconVersionProvider(host)
                )
                if (expanded) {
                    var from = i
                    while (from <= end) {
                        // 区間の切れ目の点線を残すため、同じ題名でも区間をまたいではまとめない。
                        val to = runEnd(from, end) {
                            bucketed[it].session == bucketed[from].session &&
                                titleOf(bucketed[it].record) == titleOf(bucketed[from].record)
                        }
                        val top = if (from == i) TimelineLineStyle.SOLID else line(bucketed[from - 1], bucketed[from])
                        entry(from, to, top, groupKey = key, lastInDay = to == end && lastInDay)
                        from = to + 1
                    }
                }
            }
            i = end + 1
        }

        return linkRailNodes(items)
    }

    /** 隣り合う行に、線でつながる相手の点を持たせる。日付の見出しを挟む時は見出しが受け持つ。 */
    private fun linkRailNodes(items: List<LibraryItem>): List<LibraryItem> {
        fun node(index: Int): RailNode? = when (val item = items.getOrNull(index)) {
            is LibraryItem.TimelineEntry ->
                RailNode(item.spaceId, if (item.nested) RailDot.CHILD else RailDot.PLAIN)
            is LibraryItem.DomainGroup -> RailNode(item.spaceId, RailDot.GROUP)
            else -> null
        }
        return items.mapIndexed { i, item ->
            when (item) {
                is LibraryItem.TimelineEntry -> item.copy(above = node(i - 1), below = node(i + 1))
                is LibraryItem.DomainGroup -> item.copy(above = node(i - 1), below = node(i + 1))
                is LibraryItem.DateHeader -> item.copy(above = node(i - 1), below = node(i + 1))
                else -> item
            }
        }
    }

    private fun buildFrequentSiteCards(
        records: List<RawRecord>,
        faviconVersionProvider: (String) -> Int
    ): List<QuickSiteCard> {
        data class Acc(var count: Int, var latest: RawRecord)
        val byHost = LinkedHashMap<String, Acc>()
        for (rec in records) {
            val host = extractHost(rec.url).lowercase(Locale.ROOT).removePrefix("www.")
            if (host.isBlank()) continue
            val existing = byHost[host]
            if (existing == null) {
                byHost[host] = Acc(1, rec)
            } else {
                existing.count++
                if (rec.time > existing.latest.time) existing.latest = rec
            }
        }
        return byHost.entries
            .sortedWith(compareByDescending<Map.Entry<String, Acc>> { it.value.count }
                .thenByDescending { it.value.latest.time })
            .take(6)
            .map { (normHost, acc) ->
                val rawHost = extractHost(acc.latest.url)
                val label = acc.latest.title.ifBlank { normHost }
                QuickSiteCard(
                    title = label,
                    host = normHost,
                    url = acc.latest.url,
                    visitCount = acc.count,
                    isArchive = false,
                    faviconVersion = faviconVersionProvider(rawHost)
                )
            }
    }

    private fun buildRecentArchiveCards(
        records: List<RawRecord>,
        faviconVersionProvider: (String) -> Int
    ): List<QuickSiteCard> {
        return records.take(5).map { rec ->
            val rawHost = extractHost(rec.url)
            QuickSiteCard(
                title = rec.title.ifBlank { rawHost },
                host = rawHost.removePrefix("www."),
                url = rec.url,
                visitCount = 1,
                isArchive = true,
                archiveTime = rec.time,
                faviconVersion = faviconVersionProvider(rawHost)
            )
        }
    }

}

// 検索と同じ小文字列を使い、展開された文字（例 İ）の位置を元の UTF-16 範囲に戻す。
internal fun historyMatchRanges(text: String, query: String): List<IntRange> {
    if (query.isEmpty()) return emptyList()
    val folded = text.lowercase(Locale.ROOT)
    val needle = query.lowercase(Locale.ROOT)
    var index = folded.indexOf(needle)
    if (index < 0) return emptyList()
    val source = if (folded.length == text.length) null else {
        val offsets = IntArray(folded.length)
        var i = 0
        var out = 0
        while (i < text.length) {
            val end = i + Character.charCount(text.codePointAt(i))
            val length = text.substring(i, end).lowercase(Locale.ROOT).length
            repeat(length) { offsets[out++] = i }
            i = end
        }
        offsets
    }
    return buildList {
        while (index >= 0) {
            val end = index + needle.length
            val startOffset = source?.get(index) ?: index
            val endOffset = if (source == null) end else text.offsetByCodePoints(source[end - 1], 1)
            add(startOffset until endOffset)
            index = folded.indexOf(needle, end)
        }
    }
}
