package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class HistoryColorsTest {
    @Test fun quartilesUseOnlyRecentSamplesAndKeepTiesTogether() {
        val scale = HistoryScale((1..100).toList() + List(80) { 1 })
        assertEquals(listOf(0, 1, 2, 3), listOf(25, 50, 75, 76).map(scale::level))
        assertEquals(0, HistoryScale(List(50) { 1 }).level(1))
    }

    @Test fun smallSamplesUseTheAvailableColorsEvenAboveTheOldRedThreshold() {
        fun colors(vararg values: Int): List<Int> {
            val scale = HistoryScale(values.toList())
            return values.map(scale::level)
        }
        assertEquals(listOf(0), colors(33))
        assertEquals(listOf(0, 0), colors(9, 9))
        assertEquals(listOf(3, 0), colors(33, 8))
        assertEquals(listOf(0, 1, 1, 3), colors(8, 9, 9, 10))
        assertEquals(listOf(0, 1, 2, 3), colors(7, 8, 9, 10))
        assertEquals(listOf(0, 0, 0, 0, 1, 2, 3), colors(1, 1, 1, 1, 2, 3, 4))
    }

    @Test fun frequencyChangesCutsWithoutSplittingEqualCounts() {
        val scale = HistoryScale(listOf(1, 2, 3, 4, 5, 5, 5, 6))
        assertEquals(listOf(0, 0, 1, 1, 2, 3), (1..6).map(scale::level))
    }

    @Test fun changingTodaysCountReversesColorsWithoutChangingTheDate() {
        val now = Calendar.getInstance().apply { clear(); set(2026, 11, 29, 12, 0) }.timeInMillis
        fun levels(today: Int): List<Int> {
            fun visits(count: Int, start: Long) = List(count) {
                HistoryTimelineBuilder.RawRecord("page", "https://example.org/$it", start - it * 60_000L, false)
            }
            val records = visits(today, now) + visits(10, now - 86_400_000L)
            val items = HistoryTimelineBuilder.build(records, false, "", now, { 0 })
            val runs = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()
            val days = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.DateHeader>()
            assertEquals(days.map { it.dayLevel }, runs.filter { it.firstInDay }.map { it.level })
            return days.map { it.dayLevel }
        }
        assertEquals(listOf(0, 3), levels(8))
        assertEquals(listOf(0, 0), levels(10))
        assertEquals(listOf(3, 0), levels(12))
    }

    @Test fun midnightAndSearchPreserveFullRunAndDayColors() {
        val now = Calendar.getInstance().apply { clear(); set(2026, 11, 29, 0, 15) }.timeInMillis
        val visits = (0..7).map {
            HistoryTimelineBuilder.RawRecord(if (it == 0 || it == 7) "match" else "other",
                "https://example.org/$it", now - it * 20 * 60_000L, false)
        }
        val earlier = HistoryTimelineBuilder.RawRecord("other", "https://example.org/earlier", now - 6 * 3_600_000L, false)
        val items = HistoryTimelineBuilder.build(visits + earlier, false, "match", now, { 0 })
        val entries = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()
        val dates = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.DateHeader>()
        assertEquals(listOf(3, 3), entries.map { it.level })
        assertEquals(listOf(0, 3), dates.map { it.dayLevel })
        assertEquals("12/29  火曜日", dates.first().label)
        assertEquals(TimelineLineStyle.SOLID, dates.last().passThroughLine)
        assertTrue(entries.all { it.firstInDay && it.lastInDay })
    }
}
