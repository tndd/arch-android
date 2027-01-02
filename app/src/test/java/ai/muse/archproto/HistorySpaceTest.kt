package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistorySpaceTest {
    private val now = 1_800_000_000_000L

    private fun record(path: String, minutesAgo: Int, space: Long) = HistoryTimelineBuilder.RawRecord(
        path, "https://example.org/$path", now - minutesAgo * 60_000L, false, spaceId = space
    )

    private fun build(vararg records: HistoryTimelineBuilder.RawRecord, expanded: Set<String> = emptySet()) =
        HistoryTimelineBuilder.build(
            records.toList(), false, "", now, showShelf = false, groupByHost = true, expandedGroups = expanded
        )

    @Test fun groupsSplitWhereSpaceChangesAndNeighborsCarryTheOtherColor() {
        val items = build(record("a", 0, 1L), record("b", 1, 1L), record("c", 2, 2L))
        val group = items[1] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        val single = items[2] as HistoryTimelineBuilder.LibraryItem.TimelineEntry
        assertEquals(1L, group.spaceId)
        assertNull(group.above)
        assertEquals(RailNode(2L, RailDot.PLAIN), group.below)
        assertEquals(RailNode(1L, RailDot.GROUP), single.above)
    }

    @Test fun expandedRowsUseTheChildDotAndBelongToTheGroup() {
        val records = arrayOf(record("a", 0, 1L), record("b", 1, 1L))
        val key = (build(*records)[1] as HistoryTimelineBuilder.LibraryItem.DomainGroup).itemKey
        val items = build(*records, expanded = setOf(key))
        val group = items[1] as HistoryTimelineBuilder.LibraryItem.DomainGroup
        val child = items[2] as HistoryTimelineBuilder.LibraryItem.TimelineEntry
        assertEquals(key, child.groupKey)
        assertEquals(RailNode(1L, RailDot.CHILD), group.below)
        assertEquals(RailNode(1L, RailDot.GROUP), child.above)
    }

    @Test fun reopeningInAnotherSpaceIsASeparateVisit() {
        val state = BrowserState(spaces = mutableListOf(SpaceData(1L, "A", 0)), currentSpaceId = 1L)
        state.addHistory("p", "https://example.org/p", 1L, 1L)
        state.addHistory("p", "https://example.org/p", 2L, 1L)
        state.addHistory("p", "https://example.org/p", 3L, 2L)
        assertEquals(listOf(2L, 1L), state.history.map { it.spaceId })
    }
}
