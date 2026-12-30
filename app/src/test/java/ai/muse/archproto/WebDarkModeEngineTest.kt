package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDarkModeEngineTest {

    @Test
    fun buildDocumentStartScript_embedsOverridesAndProtectionRules() {
        val script = WebDarkModeEngine.buildDocumentStartScript(
            defaultEnabled = true,
            domainOverrides = mapOf("example.com" to false, "news.jp" to true)
        )
        assertTrue(script.contains("example.com"))
        assertTrue(script.contains("isAlreadyDarkPage"))
        assertTrue(script.contains("data-arch-dark"))
        assertTrue(script.contains("__archDarkModeApply"))
        assertTrue(script.contains("invert(1) hue-rotate(180deg)"))
    }

    @Test
    fun buildApplyJs_invokesLiveHookOrInstallsEngine() {
        val enableJs = WebDarkModeEngine.buildApplyJs(true)
        assertTrue(enableJs.contains("__archDarkModeApply(true)"))
        val disableJs = WebDarkModeEngine.buildApplyJs(false)
        assertTrue(disableJs.contains("__archDarkModeApply(false)"))
    }

    @Test
    fun browserState_domainDarkModeOverridesAndRoundTrip() {
        val state = BrowserState.defaults()
        assertFalse(state.darkMode)
        assertFalse(state.isDarkModeForUrl("https://example.com/article"))

        // Enable only for example.com while global is OFF
        assertEquals(true, state.toggleDomainDarkMode("https://www.example.com/article"))
        assertTrue(state.isDarkModeForUrl("https://example.com/other"))
        assertEquals(true, state.domainDarkModeForUrl("https://example.com/"))
        assertFalse(state.isDarkModeForUrl("https://other.org/"))

        // Round-trip through JSON preserves domainDarkModes
        val restored = BrowserState.fromJson(state.toJson())!!
        assertTrue(restored.isDarkModeForUrl("https://example.com/"))
        assertFalse(restored.isDarkModeForUrl("https://other.org/"))

        // Turning global ON prunes redundant true overrides, allows site-level exclusion
        restored.setDefaultDarkMode(true)
        assertNull(restored.domainDarkModeForUrl("https://example.com/"))
        assertTrue(restored.isDarkModeForUrl("https://other.org/"))

        assertEquals(false, restored.toggleDomainDarkMode("https://example.com/"))
        assertFalse(restored.isDarkModeForUrl("https://example.com/"))
        assertTrue(restored.isDarkModeForUrl("https://other.org/"))
    }
}
