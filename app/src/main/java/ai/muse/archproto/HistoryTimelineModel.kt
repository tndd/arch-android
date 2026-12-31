package ai.muse.archproto

import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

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
        val isArchived: Boolean = isArchive
    )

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
            val level: Int,
            val dayLevel: Int,
            val passThroughLine: TimelineLineStyle = TimelineLineStyle.NONE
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
            val level: Int,
            val firstInDay: Boolean,
            val lastInDay: Boolean,
            val topLine: TimelineLineStyle,
            val bottomLine: TimelineLineStyle,
            val query: String,
            val faviconVersion: Int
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
        showShelf: Boolean = true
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

        // 先に全件から連続区間と日別件数を決め、検索で中間の行が消えても色を保つ。
        var run = 0
        val all = records.mapIndexed { i, rec ->
            if (i > 0 && computeConnectionStyle(records[i - 1].time, "", rec.time, "") != TimelineLineStyle.SOLID) run++
            BucketedRecord(rec, if (rec.time > 0) keyFmt.format(Date(rec.time)) else "older", run)
        }
        val sizes = all.groupingBy { it.session }.eachCount()
        val days = all.groupingBy { it.bucketKey }.eachCount()
        val runScale = HistoryScale(sizes.values)
        val dayScale = HistoryScale(days.values)
        val bucketed = all.filter { matches(it.record) }
        val bucketCounts = bucketed.groupingBy { it.bucketKey }.eachCount()
        fun line(a: BucketedRecord?, b: BucketedRecord?) = when {
            a == null || b == null -> TimelineLineStyle.NONE
            a.session == b.session -> TimelineLineStyle.SOLID
            a.bucketKey == b.bucketKey -> TimelineLineStyle.DASHED
            else -> TimelineLineStyle.NONE
        }

        var lastBucketKey: String? = null
        for (i in bucketed.indices) {
            val cur = bucketed[i]
            val prev = bucketed.getOrNull(i - 1)
            val next = bucketed.getOrNull(i + 1)

            val topLine = line(prev, cur)
            val bottomLine = line(cur, next)
            val session = cur.session
            val level = runScale.level(sizes.getValue(session))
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
                    level = level,
                    dayLevel = dayScale.level(days.getValue(cur.bucketKey)),
                    count = bucketCounts[cur.bucketKey] ?: 1,
                    session = session,
                    passThroughLine = headerPassThrough
                )
            }

            val host = extractHost(cur.record.url)
            val timeLabel = if (cur.record.time > 0L) timeFmt.format(Date(cur.record.time)) else "--:--"
            items += LibraryItem.TimelineEntry(
                itemKey = "${if (isArchive) "a" else "h"}|${cur.record.time}|${cur.record.url}|$i",
                title = cur.record.title.ifBlank { host },
                url = cur.record.url,
                host = host,
                time = cur.record.time,
                timeLabel = timeLabel,
                isArchive = isArchive,
                isArchived = cur.record.isArchived,
                session = session,
                level = level,
                firstInDay = prev?.bucketKey != cur.bucketKey,
                lastInDay = next?.bucketKey != cur.bucketKey,
                topLine = topLine,
                bottomLine = bottomLine,
                query = rawQuery.trim(),
                faviconVersion = faviconVersionProvider(host)
            )
        }

        return items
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
