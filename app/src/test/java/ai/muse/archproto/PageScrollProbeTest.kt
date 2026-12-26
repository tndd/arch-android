package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageScrollProbeTest {

    @Test
    fun parseMask_handlesValidAndInvalidResults() {
        assertEquals(0, PageScrollProbe.parseMask(null))
        assertEquals(0, PageScrollProbe.parseMask("null"))
        assertEquals(0, PageScrollProbe.parseMask(""))
        assertEquals(0, PageScrollProbe.parseMask("undefined"))
        assertEquals(
            PageScrollProbe.FLAG_CAN_SCROLL_DOWN or PageScrollProbe.FLAG_HAS_INNER_SCROLLER,
            PageScrollProbe.parseMask("6")
        )
        assertEquals(7, PageScrollProbe.parseMask("\"7\""))
    }

    @Test
    fun buildProbeJs_clampsNormalizedCoordinates() {
        val js = PageScrollProbe.buildProbeJs(-0.5f, 1.8f)
        assertTrue(js.contains("0.0000"))
        assertTrue(js.contains("1.0000"))
    }
}
