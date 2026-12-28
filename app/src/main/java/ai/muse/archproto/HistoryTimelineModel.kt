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
 * Kept Android-free so date bucketing, 1-hour dashed session breaks, cross-midnight
 * continuous sessions, and frequent-site aggregation are directly covered by JVM tests.
 */
internal object HistoryTimelineBuilder {

    /** Consecutive same-day entries spaced by >= 1 hour use a dashed rail. */
    const val TIMELINE_GAP_BREAK_MS: Long = 60L * 60L * 1000L

    data class RawRecord(
        val title: String,
        val url: String,
        val time: Long,
        val isArchive: Boolean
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
            val session: Int = 0,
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
            val session: Int,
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
     * - Gap < 1h -> [TimelineLineStyle.SOLID] (even when crossing midnight across a date header)
     * - Gap >= 1h on the same day -> [TimelineLineStyle.DASHED]
     * - Gap >= 1h across different days (or invalid timestamps) -> [TimelineLineStyle.NONE]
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
        val filtered = records.filter { rec ->
            if (q.isEmpty()) true
            else rec.title.lowercase(Locale.ROOT).contains(q) || rec.url.lowercase(Locale.ROOT).contains(q)
        }

        if (filtered.isEmpty()) {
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

        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val dayFmtSameYear = SimpleDateFormat("M月d日 (E)", Locale.JAPAN)
        val dayFmtOtherYear = SimpleDateFormat("yyyy年M月d日", Locale.JAPAN)
        val shortDateFmt = SimpleDateFormat("M/d", Locale.JAPAN)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.JAPAN)

        data class BucketedRecord(
            val record: RawRecord,
            val bucketKey: String,
            val bucketLabel: String
        )

        val bucketed = filtered.map { rec ->
            val (key, label) = computeDateBucket(
                rec.time, nowCal, shortDateFmt, dayFmtSameYear, dayFmtOtherYear
            )
            BucketedRecord(rec, key, label)
        }

        // Count consecutive runs per date bucket while preserving exact chronological order.
        val bucketCounts = mutableMapOf<String, Int>()
        for (b in bucketed) {
            bucketCounts[b.bucketKey] = (bucketCounts[b.bucketKey] ?: 0) + 1
        }

        var session = 0
        var lastBucketKey: String? = null
        for (i in bucketed.indices) {
            val cur = bucketed[i]
            val prev = bucketed.getOrNull(i - 1)
            val next = bucketed.getOrNull(i + 1)

            val topLine = if (prev != null) {
                computeConnectionStyle(prev.record.time, prev.bucketKey, cur.record.time, cur.bucketKey)
            } else {
                TimelineLineStyle.NONE
            }
            val bottomLine = if (next != null) {
                computeConnectionStyle(cur.record.time, cur.bucketKey, next.record.time, next.bucketKey)
            } else {
                TimelineLineStyle.NONE
            }

            if (prev != null && topLine != TimelineLineStyle.SOLID) session++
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
                    label = cur.bucketLabel,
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
                session = session,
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

    private fun computeDateBucket(
        millis: Long,
        nowCal: Calendar,
        shortDateFmt: SimpleDateFormat,
        dayFmtSameYear: SimpleDateFormat,
        dayFmtOtherYear: SimpleDateFormat
    ): Pair<String, String> {
        if (millis <= 0L) return "older" to "以前"
        val then = Calendar.getInstance().apply { timeInMillis = millis }
        val y = then.get(Calendar.YEAR)
        val d = then.get(Calendar.DAY_OF_YEAR)
        val key = "$y-$d"
        if (nowCal.get(Calendar.YEAR) == y && nowCal.get(Calendar.DAY_OF_YEAR) == d) {
            return key to "今日 · ${shortDateFmt.format(Date(millis))}"
        }
        val yesterday = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        if (yesterday.get(Calendar.YEAR) == y && yesterday.get(Calendar.DAY_OF_YEAR) == d) {
            return key to "昨日 · ${shortDateFmt.format(Date(millis))}"
        }
        val label = if (nowCal.get(Calendar.YEAR) == y) {
            dayFmtSameYear.format(Date(millis))
        } else {
            dayFmtOtherYear.format(Date(millis))
        }
        return key to label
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
