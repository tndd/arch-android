package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageScrollProbeTest {
    @Test
    fun unknownAnswersNeverAuthorizePageMotion() {
        for (raw in listOf(null, "null", "undefined", "0", "true", "\"ROOT\"")) {
            assertEquals(null, PageScrollProbe.parse(raw))
        }
        assertEquals(PageScrollProbe.Owner.ROOT, PageScrollProbe.parse("\"root\""))
        assertEquals(PageScrollProbe.Owner.CONTAINED, PageScrollProbe.parse("\"contained\""))
        assertEquals(PageScrollProbe.Owner.WRAPPER, PageScrollProbe.parse("\"wrapper\""))
    }

    @Test
    fun buildProbeJs_clampsNormalizedCoordinates() {
        val js = PageScrollProbe.buildProbeJs(-0.5f, 1.8f)
        assertTrue(js.contains("0.0000"))
        assertTrue(js.contains("1.0000"))
    }
}
