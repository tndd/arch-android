package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageScrollProbeTest {

    @Test
    fun parseMask_handlesValidAndInvalidResults() {
        assertEquals(null, PageScrollProbe.parseMask(null))
        assertEquals(null, PageScrollProbe.parseMask("null"))
        assertEquals(null, PageScrollProbe.parseMask(""))
        assertEquals(null, PageScrollProbe.parseMask("undefined"))
        assertEquals(
            PageScrollProbe.FLAG_CAN_SCROLL_DOWN or PageScrollProbe.FLAG_HAS_INNER_SCROLLER,
            PageScrollProbe.parseMask("6")
        )
        assertEquals(null, PageScrollProbe.parseMask("8"))
        assertEquals(0, PageScrollProbe.parseMask("0"))
        assertEquals(7, PageScrollProbe.parseMask("\"7\""))
    }

    @Test
    fun onlyConfirmedEdgesCanTakeOver() {
        with(PageScrollProbe) {
            for (direction in listOf(FLAG_CAN_SCROLL_UP, FLAG_CAN_SCROLL_DOWN)) {
                for (moved in listOf(false, true)) {
                    assertEquals(false, allowsOverscroll(null, direction, moved))
                    assertEquals(false, allowsOverscroll(FLAG_HAS_INNER_SCROLLER, direction, moved))
                    assertEquals(true, allowsOverscroll(0, direction, moved))
                    assertEquals(moved, allowsOverscroll(direction, direction, moved))
                }
            }
        }
    }

    @Test
    fun buildProbeJs_clampsNormalizedCoordinates() {
        val js = PageScrollProbe.buildProbeJs(-0.5f, 1.8f)
        assertTrue(js.contains("0.0000"))
        assertTrue(js.contains("1.0000"))
    }
}
