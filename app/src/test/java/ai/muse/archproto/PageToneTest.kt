package ai.muse.archproto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageToneTest {
    private val site = "https://www.example.com/article"
    private val other = "https://other.org/"
    private val white = 0xFFFFFFFF.toInt()

    @Test
    fun look_followsModeAndLeavesPageAloneWhenOff() {
        assertTrue(PageTone(PageToneMode.LIGHT, true).look(deviceDark = true).dims)
        assertTrue(PageTone(PageToneMode.DARK, true).look(deviceDark = false).darkens)
        assertTrue(PageTone(PageToneMode.DEVICE, true).look(deviceDark = true).darkens)
        assertTrue(PageTone(PageToneMode.DEVICE, true).look(deviceDark = false).dims)
        val off = PageTone(PageToneMode.DARK, false).look(deviceDark = true)
        assertEquals(PageLook(dark = true, adjust = false), off)
        assertEquals(white, off.barColor(white))
    }

    @Test
    fun siteSetting_isSeparateFromGlobalAndSurvivesGlobalChanges() {
        val state = BrowserState.defaults()
        val dark = PageTone(PageToneMode.DARK, true)
        state.setSitePageToneEnabled(site, true)
        state.updatePageTone(site, dark)
        assertFalse(state.pageToneForUrl(other).enabled)

        state.updatePageTone(other, dark)
        state.updatePageTone(other, dark.copy(enabled = false))
        assertEquals("全体を ON→OFF してもサイトの設定は残る", dark, state.pageToneForUrl("https://example.com/"))

        state.setSitePageToneEnabled(site, false)
        assertNull(state.sitePageTone(site))
        assertFalse(state.pageToneForUrl(site).enabled)
    }

    @Test
    fun oldDarkModeSettings_areReadAsDarkTone() {
        val json = BrowserState.defaults().toJson()
        json.remove("pageTone")
        json.put("darkMode", true).put("domainDarkModes", JSONObject().put("example.com", false))
        val restored = BrowserState.fromJson(json)!!
        assertEquals(PageTone(PageToneMode.DARK, true), restored.pageTone)
        assertEquals(PageTone(PageToneMode.DARK, false), restored.pageToneForUrl(site))
    }

    @Test
    fun barColor_neverStaysBrightBesideDarkenedPage() {
        val dark = PageLook(dark = true, adjust = true)
        assertEquals(PageLook.DARK_PAGE_COLOR, dark.barColor(white))
        assertEquals("黒い見出しは黒のまま", 0xFF000000.toInt(), dark.barColor(0xFF000000.toInt()))
        assertEquals(0xFFD9D9D9.toInt(), PageLook(dark = false, adjust = true).barColor(white))
        assertEquals(0xFF808080.toInt(), PageLook(dark = false, adjust = true, dimPercent = 50).barColor(white))
        val sepia = PageLook(dark = false, adjust = true, dimPercent = 0, sepiaPercent = 100)
        assertEquals(0xFFFFE6BD.toInt(), sepia.barColor(white))
        assertEquals("黒い文字は黒のまま", 0xFF000000.toInt(), sepia.barColor(0xFF000000.toInt()))
    }
}
