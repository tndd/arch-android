package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemBarTintTest {

    @Test
    fun parseCssColor_handlesHexRgbRgbaAndKeywords() {
        assertEquals(0xFFFFFFFF.toInt(), SystemBarTintParser.parseCssColor("#fff"))
        assertEquals(0xFF0F766E.toInt(), SystemBarTintParser.parseCssColor("#0f766e"))
        assertEquals(0xFF112233.toInt(), SystemBarTintParser.parseCssColor("rgb(17, 34, 51)"))
        assertEquals(0xFF112233.toInt(), SystemBarTintParser.parseCssColor("rgba(17, 34, 51, 0.85)"))
        assertNull(SystemBarTintParser.parseCssColor("rgba(17, 34, 51, 0.1)"))
        assertNull(SystemBarTintParser.parseCssColor("transparent"))
        assertEquals(0xFFFFFFFF.toInt(), SystemBarTintParser.parseCssColor("white"))
        assertEquals(0xFF000000.toInt(), SystemBarTintParser.parseCssColor("black"))
    }

    @Test
    fun parseProbeJson_extractsTopAndBottomColors() {
        val raw = "\"{\\\"top\\\":\\\"#0F766E\\\",\\\"bottom\\\":\\\"rgb(255, 255, 255)\\\"}\""
        val parsed = SystemBarTintParser.parseProbeJson(raw)
        assertNotNull(parsed)
        assertEquals(0xFF0F766E.toInt(), parsed!!.topColor)
        assertEquals(0xFFFFFFFF.toInt(), parsed.bottomColor)

        val bottomOnly = SystemBarTintParser.parseProbeJson("\"{\\\"top\\\":\\\"\\\",\\\"bottom\\\":\\\"#112233\\\"}\"")
        assertNotNull(bottomOnly)
        assertEquals(0xFF112233.toInt(), bottomOnly!!.topColor)
        assertEquals(0xFF112233.toInt(), bottomOnly.bottomColor)
    }

    @Test
    fun parseProbeJson_followsDarkModeFilterWhenPageIsDarkened() {
        val raw = "{\"top\":\"#eaecf0\",\"bottom\":\"#ffffff\",\"darkened\":true}"
        val parsed = SystemBarTintParser.parseProbeJson(raw)!!

        assertEquals(0xFF26282B.toInt(), parsed.topColor)
        assertEquals(0xFF181818.toInt(), parsed.bottomColor)
        assertFalse(SystemBarTintParser.shouldUseLightBarIcons(parsed.topColor!!))
    }

    @Test
    fun shouldUseLightBarIcons_switchesOnLuminanceThreshold() {
        assertTrue(SystemBarTintParser.shouldUseLightBarIcons(0xFFFFFFFF.toInt()))
        assertTrue(SystemBarTintParser.shouldUseLightBarIcons(0xFFF3F4F6.toInt()))
        assertFalse(SystemBarTintParser.shouldUseLightBarIcons(0xFF171A2E.toInt()))
        assertFalse(SystemBarTintParser.shouldUseLightBarIcons(0xFF0F766E.toInt()))
    }
}
