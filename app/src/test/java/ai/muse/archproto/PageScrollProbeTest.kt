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
        assertEquals(null, PageScrollProbe.parseMask("32"))
        assertEquals(14, PageScrollProbe.parseMask("14"))
        assertEquals(PageScrollProbe.Snapshot(14, 250.5, 250.5, 100.0), PageScrollProbe.parseSnapshot("[14,250.5,250.5,100]"))
        assertEquals(null, PageScrollProbe.parseSnapshot("[16,1]"))
        assertEquals(null, PageScrollProbe.parseSnapshot("[14,NaN,1,2]"))
        assertEquals(null, PageScrollProbe.parseSnapshot("[14,1,-1,2]"))
        assertEquals(null, PageScrollProbe.parseSnapshot("[32,1,0,2]"))
        assertEquals(30, PageScrollProbe.parseMask("30"))
        assertEquals(0, PageScrollProbe.parseMask("0"))
        assertEquals(7, PageScrollProbe.parseMask("\"7\""))
    }

    @Test
    fun onlyConfirmedEdgesCanTakeOver() {
        with(PageScrollProbe) {
            for (direction in listOf(FLAG_CAN_SCROLL_UP, FLAG_CAN_SCROLL_DOWN)) {
                assertEquals(false, allowsOverscroll(null, direction))
                assertEquals(true, allowsOverscroll(FLAG_HAS_INNER_SCROLLER, direction))
                assertEquals(true, allowsOverscroll(FLAG_HAS_INNER_SCROLLER or FLAG_HAS_INNER_RANGE, direction))
                assertEquals(false, allowsOverscroll(FLAG_HAS_INNER_SCROLLER or FLAG_HAS_INNER_RANGE or direction, direction))
                assertEquals(true, allowsOverscroll(0, direction))
                assertEquals(false, allowsOverscroll(direction, direction))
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
