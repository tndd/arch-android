package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class HistoryTimelineModelTest {

    @Test
    fun timelineEntries_disconnectWhenGapIsOneHourOrMore() {
        val baseCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 26, 17, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t1700 = baseCal.timeInMillis
        val t1640 = t1700 - 20L * 60_000L  // 20m gap -> connected
        val t1530 = t1640 - 70L * 60_000L  // 70m gap -> disconnected!
        val t1500 = t1530 - 30L * 60_000L  // 30m gap -> connected

        val records = listOf(
            HistoryTimelineBuilder.RawRecord("Page 1", "https://github.com/a", t1700, false),
            HistoryTimelineBuilder.RawRecord("Page 2", "https://github.com/b", t1640, false),
            HistoryTimelineBuilder.RawRecord("Page 3", "https://example.com/c", t1530, false),
            HistoryTimelineBuilder.RawRecord("Page 4", "https://example.com/d", t1500, false)
        )

        val items = HistoryTimelineBuilder.build(
            records = records,
            isArchive = false,
            rawQuery = "",
            nowMillis = t1700 + 5 * 60_000L
        )
        val entries = items.filterIsInstance<HistoryTimelineBuilder.LibraryItem.TimelineEntry>()
        assertEquals(4, entries.size)

        // Entry 0 (17:00) <-> Entry 1 (16:40): 20m apart -> connected
        assertFalse(entries[0].connectTop)
        assertTrue(entries[0].connectBottom)
        assertTrue(entries[1].connectTop)
        // Entry 1 (16:40) <-> Entry 2 (15:30): 70m apart -> DISCONNECTED
        assertFalse(entries[1].connectBottom)
        assertFalse(entries[2].connectTop)
        // Entry 2 (15:30) <-> Entry 3 (15:00): 30m apart -> connected
        assertTrue(entries[2].connectBottom)
        assertTrue(entries[3].connectTop)
        assertFalse(entries[3].connectBottom)
    }

    @Test
    fun shouldConnect_exactOneHourBoundaryBreaksConnection() {
        val t0 = 1_700_000_000_000L
        assertTrue(HistoryTimelineBuilder.shouldConnect(t0, t0 - (60L * 60_000L - 1L)))
        assertFalse(HistoryTimelineBuilder.shouldConnect(t0, t0 - 60L * 60_000L))
        assertFalse(HistoryTimelineBuilder.shouldConnect(0L, t0))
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
}
