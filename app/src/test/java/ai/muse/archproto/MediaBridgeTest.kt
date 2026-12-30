package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaBridgeTest {

    @Test
    fun pipAspectRatio_clampsWithinAndroidBoundsAndDefaultsTo16x9() {
        assertEquals(16 to 9, MediaPipAspectRatio.clampRationalPair(0, 0))
        assertEquals(16 to 9, MediaPipAspectRatio.clampRationalPair(-100, 200))

        // Standard 16:9 video -> ~178/100
        val (w16, h16) = MediaPipAspectRatio.clampRationalPair(1920, 1080)
        assertEquals(178, w16)
        assertEquals(100, h16)

        // Ultra-wide video gets clamped <= 2.35
        val (wWide, hWide) = MediaPipAspectRatio.clampRationalPair(4000, 1000)
        assertTrue(wWide.toFloat() / hWide.toFloat() <= 2.36f)

        // Ultra-tall vertical video gets clamped >= 0.45
        val (wTall, hTall) = MediaPipAspectRatio.clampRationalPair(200, 2000)
        assertTrue(wTall.toFloat() / hTall.toFloat() >= 0.44f)
    }

    @Test
    fun mediaBridgeScript_containsPrototypeShimAndPipHooks() {
        assertTrue(MediaBridge.script.contains("Document.prototype"))
        assertTrue(MediaBridge.script.contains("__archPreparePipEnter"))
        assertTrue(MediaBridge.script.contains("__archSetPipMode"))
        assertTrue(MediaBridge.script.contains("__archSetAppBackgrounded"))
        assertTrue(MediaBridge.script.contains("__archForceReportMedia"))
        assertTrue(MediaBridge.script.contains("onPipLayoutRestored"))
        assertTrue(MediaBridge.script.contains("if (resumeTarget === original) cancelResume();"))
        assertTrue(MediaBridge.script.contains("loadeddata"))
        assertTrue(MediaBridge.script.contains("canplay"))
        assertTrue(MediaBridge.script.contains("window === window.top"))
    }

    @Test
    fun mediaBridgeJsBuilders_quoteArgumentsAndRejectUnknownCommands() {
        assertEquals("window.__archPreparePipEnter?.()", MediaBridge.preparePipEnterJs())
        assertEquals(
            """window.__archSetPipMode?.(false, "top:a\"b", 7)""",
            MediaBridge.setPipModeJs(false, """top:a"b""", 7L)
        )
        assertEquals("""window.__archMediaControl?.("stop", "top:1")""", MediaBridge.mediaControlJs("stop", "top:1"))
        assertEquals("""window.__archMediaControl?.("seek:10")""", MediaBridge.mediaControlJs("seek:10"))
        assertNull(MediaBridge.mediaControlJs("alert(1)"))
        assertEquals("window.__archSetAppBackgrounded?.(true)", MediaBridge.setAppBackgroundedJs(true))
        assertEquals("window.__archForceReportMedia?.()", MediaBridge.forceReportMediaJs())
    }
}
