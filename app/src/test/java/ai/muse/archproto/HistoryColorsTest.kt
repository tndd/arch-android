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
        assertEquals(3, HistoryScale(listOf(1)).level(7))
    }

    @Test fun thresholdsAreStableWithinADayAndSeparateFromArchive() {
        val cache = DailyHistoryScales()
        fun level(day: String, archive: Boolean, count: Int) =
            cache.get(day, archive, List(20) { count }, List(20) { count }).runs.level(5)
        assertEquals(3, level("a", false, 1))
        assertEquals(3, level("a", false, 8))
        assertEquals(0, level("a", true, 8))
        assertEquals(0, level("b", false, 8))
    }

    @Test fun midnightAndSearchPreserveFullRunAndDayColors() {
        val now = Calendar.getInstance().apply { clear(); set(2026, 11, 29, 0, 15) }.timeInMillis
        val visits = (0..7).map {
            HistoryTimelineBuilder.RawRecord(if (it == 0 || it == 7) "match" else "other",
                "https://example.org/$it", now - it * 20 * 60_000L, false)
        }
        val items = HistoryTimelineBuilder.build(visits, false, "match", now, { 0 })
        val entries = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()
        val dates = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.DateHeader>()
        assertEquals(listOf(3, 3), entries.map { it.level })
        assertEquals(listOf(0, 3), dates.map { it.dayLevel })
        assertEquals("12/29  火曜日", dates.first().label)
        assertEquals(TimelineLineStyle.SOLID, dates.last().passThroughLine)
        assertTrue(entries.all { it.firstInDay && it.lastInDay })
    }
}
