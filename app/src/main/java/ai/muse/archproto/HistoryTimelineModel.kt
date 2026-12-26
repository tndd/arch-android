package ai.muse.archproto

import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin data model and builder for the Timeline + Quick-Revisit Library (#21).
 * Kept Android-free so date bucketing, 1-hour timeline session break detection,
 * and frequent-site aggregation are directly covered by JVM unit tests.
 */
internal object HistoryTimelineBuilder {

    /** Consecutive entries spaced by >= 1 hour disconnect the timeline rail. */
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
            val count: Int
        ) : LibraryItem()

        data class TimelineEntry(
            val itemKey: String,
            val title: String,
            val url: String,
            val host: String,
            val time: Long,
            val timeLabel: String,
            val isArchive: Boolean,
            val connectTop: Boolean,
            val connectBottom: Boolean,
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

    fun build(
        records: List<RawRecord>,
        isArchive: Boolean,
        rawQuery: String,
        nowMillis: Long,
        faviconVersionProvider: (String) -> Int = { 0 }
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
        if (q.isEmpty()) {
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

        // Group filtered records into ordered date buckets preserving newest-first order
        val buckets = LinkedHashMap<String, Pair<String, MutableList<RawRecord>>>()
        for (rec in filtered) {
            val (bucketKey, label) = computeDateBucket(
                rec.time, nowCal, shortDateFmt, dayFmtSameYear, dayFmtOtherYear
            )
            val group = buckets.getOrPut(bucketKey) { label to mutableListOf() }
            group.second += rec
        }

        for ((bucketKey, pair) in buckets) {
            val (label, group) = pair
            items += LibraryItem.DateHeader(bucketKey = bucketKey, label = label, count = group.size)
            for (i in group.indices) {
                val cur = group[i]
                val prev = group.getOrNull(i - 1)
                val next = group.getOrNull(i + 1)
                val connectTop = prev != null && shouldConnect(prev.time, cur.time)
                val connectBottom = next != null && shouldConnect(cur.time, next.time)
                val host = extractHost(cur.url)
                val timeLabel = if (cur.time > 0L) timeFmt.format(Date(cur.time)) else "--:--"
                items += LibraryItem.TimelineEntry(
                    itemKey = "${if (isArchive) "a" else "h"}|${cur.time}|${cur.url}|$i",
                    title = cur.title.ifBlank { host },
                    url = cur.url,
                    host = host,
                    time = cur.time,
                    timeLabel = timeLabel,
                    isArchive = isArchive,
                    connectTop = connectTop,
                    connectBottom = connectBottom,
                    query = rawQuery.trim(),
                    faviconVersion = faviconVersionProvider(host)
                )
            }
        }

        return items
    }

    /**
     * Two adjacent timeline nodes within the same day connect if and only if
     * both have valid timestamps and are strictly less than 1 hour apart.
     */
    fun shouldConnect(t1: Long, t2: Long): Boolean {
        if (t1 <= 0L || t2 <= 0L) return false
        return abs(t1 - t2) < TIMELINE_GAP_BREAK_MS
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
