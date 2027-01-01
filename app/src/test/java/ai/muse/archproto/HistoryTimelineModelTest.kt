package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class HistoryTimelineModelTest {
    @Test
    fun matchesUseOriginalOffsetsAndAdvanceInFoldedText() {
        assertEquals(listOf(1..1), historyMatchRanges("İx", "x"))
        assertEquals(listOf(2..2), historyMatchRanges("İİx", "X"))
        assertEquals(listOf(0..0, 2..2), historyMatchRanges("İxİ", "İ"))
        assertEquals(listOf(0..1, 3..4), historyMatchRanges("東京と東京", "東京"))
        assertEquals(listOf(1..2), historyMatchRanges("İ🌏", "🌏"))
        assertEquals(listOf(0..1, 2..3), historyMatchRanges("AaAA", "aa"))
        assertTrue(historyMatchRanges("abc", "").isEmpty())
    }

    @Test
    fun timelineEntries_useDashedLineWhenSameDayGapIsTenMinutesOrMore() {
        val baseCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 26, 17, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t1700 = baseCal.timeInMillis
        val t1655 = t1700 - 5L * 60_000L   // 5m gap same day -> SOLID
        val t1640 = t1655 - 15L * 60_000L  // 15m gap same day -> DASHED
        val t1635 = t1640 - 5L * 60_000L   // 5m gap same day -> SOLID

        val records = listOf(
            HistoryTimelineBuilder.RawRecord("Page 1", "https://github.com/a", t1700, false),
            HistoryTimelineBuilder.RawRecord("Page 2", "https://github.com/b", t1655, false),
            HistoryTimelineBuilder.RawRecord("Page 3", "https://example.com/c", t1640, false),
            HistoryTimelineBuilder.RawRecord("Page 4", "https://example.com/d", t1635, false)
        )

        val items = HistoryTimelineBuilder.build(
            records = records,
            isArchive = false,
            rawQuery = "",
            nowMillis = t1700 + 5 * 60_000L
        )
        val entries = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()
        assertEquals(4, entries.size)
        assertEquals(listOf(0, 0, 1, 1), entries.map { it.session })

        // 17:00 <-> 16:55 (5m, same day): SOLID
        assertEquals(TimelineLineStyle.NONE, entries[0].topLine)
        assertEquals(TimelineLineStyle.SOLID, entries[0].bottomLine)
        assertEquals(TimelineLineStyle.SOLID, entries[1].topLine)
        // 16:55 <-> 16:40 (15m, same day): DASHED (not disconnected!)
        assertEquals(TimelineLineStyle.DASHED, entries[1].bottomLine)
        assertEquals(TimelineLineStyle.DASHED, entries[2].topLine)
        // 16:40 <-> 16:35 (5m, same day): SOLID
        assertEquals(TimelineLineStyle.SOLID, entries[2].bottomLine)
        assertEquals(TimelineLineStyle.SOLID, entries[3].topLine)
        assertEquals(TimelineLineStyle.NONE, entries[3].bottomLine)
    }

    @Test
    fun timelineEntries_disconnectAcrossDaysWhenGapIsLong_butConnectSolidlyAcrossMidnightWithinTenMinutes() {
        val midnightToday = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 26, 0, 4, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val lateYesterday = midnightToday - 8L * 60_000L         // Dec 25 23:56 -> 8m across midnight -> SOLID!
        val eveningTwoDaysAgo = lateYesterday - 28L * 3_600_000L // Dec 24 19:56 -> >10m across day -> NONE!

        val records = listOf(
            HistoryTimelineBuilder.RawRecord("After Midnight", "https://github.com/late", midnightToday, false),
            HistoryTimelineBuilder.RawRecord("Before Midnight", "https://github.com/prev", lateYesterday, false),
            HistoryTimelineBuilder.RawRecord("Older Day", "https://example.com/old", eveningTwoDaysAgo, false)
        )

        val items = HistoryTimelineBuilder.build(
            records = records,
            isArchive = false,
            rawQuery = "",
            nowMillis = midnightToday + 10L * 60_000L
        )
        val headers = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.DateHeader>()
        val entries = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()

        assertEquals(3, headers.size)
        assertEquals(entries[0].session, headers[1].session)
        assertEquals(entries[0].session, entries[1].session)
        assertTrue(entries[1].session != entries[2].session)
        // First header (Today): nothing above it -> NONE
        assertEquals(TimelineLineStyle.NONE, headers[0].passThroughLine)
        // Second header (Yesterday): 8m cross-midnight session -> SOLID pass-through!
        assertEquals(TimelineLineStyle.SOLID, headers[1].passThroughLine)
        // Third header (Dec 24): >10m day boundary -> NONE (disconnected!)
        assertEquals(TimelineLineStyle.NONE, headers[2].passThroughLine)

        assertEquals(TimelineLineStyle.SOLID, entries[0].bottomLine)
        assertEquals(TimelineLineStyle.SOLID, entries[1].topLine)
        assertEquals(TimelineLineStyle.NONE, entries[1].bottomLine)
        assertEquals(TimelineLineStyle.NONE, entries[2].topLine)
    }

    @Test
    fun computeConnectionStyle_respectsExactTenMinuteBoundary() {
        val t0 = 1_700_000_000_000L
        assertEquals(
            TimelineLineStyle.SOLID,
            HistoryTimelineBuilder.computeConnectionStyle(t0, "d1", t0 - (10L * 60_000L - 1L), "d1")
        )
        assertEquals(
            TimelineLineStyle.DASHED,
            HistoryTimelineBuilder.computeConnectionStyle(t0, "d1", t0 - 10L * 60_000L, "d1")
        )
        assertEquals(
            TimelineLineStyle.SOLID,
            HistoryTimelineBuilder.computeConnectionStyle(t0, "d1", t0 - 9L * 60_000L, "d2")
        )
        assertEquals(
            TimelineLineStyle.NONE,
            HistoryTimelineBuilder.computeConnectionStyle(t0, "d1", t0 - 10L * 60_000L, "d2")
        )
        assertEquals(
            TimelineLineStyle.NONE,
            HistoryTimelineBuilder.computeConnectionStyle(0L, "d1", t0, "d1")
        )
    }

    @Test
    fun build_preservesArchivedFlagOnHistoryEntries() {
        val now = 1_700_000_000_000L
        val records = listOf(
            HistoryTimelineBuilder.RawRecord("Archived", "https://example.com/a", now, isArchive = false, isArchived = true),
            HistoryTimelineBuilder.RawRecord("Plain", "https://example.com/b", now - 60_000L, isArchive = false, isArchived = false)
        )
        val entries = HistoryTimelineBuilder.build(records, isArchive = false, rawQuery = "", nowMillis = now)
            .filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()
        assertEquals(listOf(true, false), entries.map { it.isArchived })
    }

    @Test
    fun build_hidesQuickShelfWhenQueryActiveAndBuildsFrequentSitesWhenEmpty() {
        val now = 1_700_000_000_000L
        val records = listOf(
            HistoryTimelineBuilder.RawRecord("GH 1", "https://github.com/1", now, false),
            HistoryTimelineBuilder.RawRecord("GH 2", "https://github.com/2", now - 60_000L, false),
            HistoryTimelineBuilder.RawRecord("YT", "https://www.youtube.com/watch?v=1", now - 120_000L, false)
        )

        val full = HistoryTimelineBuilder.build(records, isArchive = false, rawQuery = "", nowMillis = now)
        val shelf = full.filterIsInstance<HistoryTimelineBuilder.LibraryItem.QuickShelf>().single()
        assertEquals("github.com", shelf.cards.first().host)
        assertEquals(2, shelf.cards.first().visitCount)

        val filtered = HistoryTimelineBuilder.build(records, isArchive = false, rawQuery = "youtube", nowMillis = now)
        assertTrue(filtered.filterIsInstance<HistoryTimelineBuilder.LibraryItem.QuickShelf>().isEmpty())
        assertEquals(1, filtered.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>().size)
    }

    private fun at(hour: Int, minute: Int, day: Int = 26): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, day, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun visit(title: String, url: String, time: Long) =
        HistoryTimelineBuilder.RawRecord(title, url, time, false)

    private fun grouped(
        records: List<HistoryTimelineBuilder.RawRecord>,
        expanded: Set<String> = emptySet(),
        query: String = "",
        isArchive: Boolean = false
    ) = HistoryTimelineBuilder.build(
        records = records,
        isArchive = isArchive,
        rawQuery = query,
        nowMillis = at(23, 0),
        showShelf = false,
        groupByHost = true,
        expandedGroups = expanded
    ).filterNot { it is HistoryTimelineBuilder.LibraryItem.DateHeader }

    private val roaming = listOf(
        visit("マグロ - Google 検索", "https://www.google.com/search?q=a", at(21, 52)),
        visit("マグロ - Google 検索", "https://www.google.com/search?q=a&s=1", at(21, 51)),
        visit("刺身 - Google 検索", "https://google.com/search?q=b", at(21, 50)),
        visit("ビンナガ", "https://ja.wikipedia.org/wiki/x", at(21, 47)),
        visit("旬 - Google 検索", "https://www.google.com/search?q=c", at(21, 40)),
        visit("天気 - Google 検索", "https://www.google.com/search?q=d", at(21, 10))
    )

    @Test
    fun domainGroups_breakOnlyWhereHostChanges() {
        val items = grouped(roaming)
        assertEquals(3, items.size)
        val first = items[0] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        assertEquals("マグロ、刺身", first.title)
        assertEquals("www.google.com", first.host)
        assertEquals("21:50–21:52", first.timeLabel)
        assertEquals(3, first.records.size)
        assertTrue(items[1] is HistoryTimelineBuilder.LibraryItem.TimelineEntry)
        // 30分の空きがあっても、間に別のサイトがなければ1つ。
        val last = items[2] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        assertEquals("21:10–21:40", last.timeLabel)
        assertEquals(TimelineLineStyle.SOLID, first.bottomLine)
    }

    @Test
    fun expandedGroup_keepsRailConnectedAndMergesRepeatedTitles() {
        val keys = grouped(roaming).filterIsInstance<HistoryTimelineBuilder.LibraryItem.DomainGroup>()
            .map { it.itemKey }.toSet()
        val items = grouped(roaming, expanded = keys)
        val header = items[0] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        assertTrue(header.expanded)
        assertEquals(TimelineLineStyle.SOLID, header.bottomLine)

        val children = items.subList(1, 3).map { it as HistoryTimelineBuilder.LibraryItem.TimelineEntry }
        assertTrue(children.all { it.nested })
        assertEquals(listOf(2, 1), children.map { it.records.size })
        assertEquals(TimelineLineStyle.SOLID, children[0].topLine)
        assertEquals(TimelineLineStyle.SOLID, children[1].bottomLine)

        // 中の行の間が空いた所は点線のまま、途切れない。
        val tail = items.takeLast(2).map { it as HistoryTimelineBuilder.LibraryItem.TimelineEntry }
        assertEquals(TimelineLineStyle.DASHED, tail[0].bottomLine)
        assertEquals(TimelineLineStyle.DASHED, tail[1].topLine)
    }

    @Test
    fun domainGroups_splitByDayAndAreOffForSearchAndArchive() {
        val acrossDays = listOf(
            visit("a", "https://example.com/a", at(0, 1, day = 26)),
            visit("b", "https://example.com/b", at(23, 59, day = 25))
        )
        assertTrue(grouped(acrossDays).all { it is HistoryTimelineBuilder.LibraryItem.TimelineEntry })
        assertTrue(grouped(roaming, query = "google").all { it is HistoryTimelineBuilder.LibraryItem.TimelineEntry })
        assertEquals(roaming.size, grouped(roaming, isArchive = true).size)
    }

    @Test
    fun groupKey_staysWhenNewerVisitJoins() {
        val before = grouped(roaming)[0] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        val newer = visit("新着 - Google 検索", "https://www.google.com/search?q=e", at(21, 55))
        val after = grouped(listOf(newer) + roaming)[0] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        assertEquals(before.itemKey, after.itemKey)
        assertEquals(4, after.records.size)
    }

    @Test
    fun groupTitle_dropsOnlySharedSuffix() {
        assertEquals("同じ - X", HistoryTimelineBuilder.groupTitle(listOf("同じ - X", "同じ - X")))
        assertEquals("a、b", HistoryTimelineBuilder.groupTitle(listOf("a - X", "b - X")))
        assertEquals("a - X、b - Y", HistoryTimelineBuilder.groupTitle(listOf("a - X", "b - Y")))
    }
}
