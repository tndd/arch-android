package ai.muse.archproto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class DarkBackgroundImageFilterTest {

    private fun solidPixels(width: Int, height: Int, argb: Int): IntArray =
        IntArray(width * height) { argb }

    @Test
    fun decide_darkensDiamondZaiStyleWhiteStripWithGrayBorders() {
        val w = 998
        val h = 9
        val white = 0xFFFFFFFF.toInt()
        val border = 0xFF918C8A.toInt()
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            if (x == 0 || x == w - 1 || x == 670) border else white
        }

        val decision = DarkBackgroundImageClassifier.decide(pixels, w, h)
        assertTrue(decision is DarkBackgroundImageClassifier.Decision.DarkenedPixels)
        val darkened = decision as DarkBackgroundImageClassifier.Decision.DarkenedPixels
        assertEquals(w, darkened.width)
        assertEquals(h, darkened.height)
        // 白い本文背景は標準暗色化と同じ #121212 になる。
        assertEquals(PageLook.DARK_PAGE_COLOR, darkened.pixels[10])
        // 灰色の枠線は #121212 より明るく残り、境界が潰れない。
        val darkBorder = darkened.pixels[0]
        val borderLum = (((darkBorder ushr 16) and 0xFF) * 299 +
            ((darkBorder ushr 8) and 0xFF) * 587 +
            (darkBorder and 0xFF) * 114) / 1000
        assertTrue("枠線の輝度が適度に残ること: $borderLum", borderLum in 60..140)
    }

    @Test
    fun decide_darkensWarmCreamAndPastelBackgrounds() {
        val cream = solidPixels(320, 120, 0xFFFAF6EC.toInt())
        assertTrue(DarkBackgroundImageClassifier.decide(cream, 320, 120) is DarkBackgroundImageClassifier.Decision.DarkenedPixels)

        val paleBlue = solidPixels(240, 120, 0xFFE8F0FE.toInt())
        assertTrue(DarkBackgroundImageClassifier.decide(paleBlue, 240, 120) is DarkBackgroundImageClassifier.Decision.DarkenedPixels)
    }

    @Test
    fun classify_keepsAlreadyDarkAndColorfulAndTransparentImages() {
        val darkBg = solidPixels(400, 120, 0xFF1E1E1E.toInt())
        assertFalse(DarkBackgroundImageClassifier.classify(darkBg, 400, 120))
        assertEquals(DarkBackgroundImageClassifier.Decision.Keep, DarkBackgroundImageClassifier.decide(darkBg, 400, 120))

        // 鮮やかなカラー写真風（赤・青・緑の多様な色相）
        val photo = IntArray(300 * 200) { idx ->
            val r = (idx * 7) and 0xFF
            val g = ((idx / 3) * 13) and 0xFF
            val b = ((idx / 5) * 29) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        assertFalse(DarkBackgroundImageClassifier.classify(photo, 300, 200))

        // 90% 透過＋10% 白の装飾枠は対象外。
        val transparent = IntArray(300 * 100) { idx ->
            if (idx % 10 == 0) 0xFFFFFFFF.toInt() else 0x00000000
        }
        assertFalse(DarkBackgroundImageClassifier.classify(transparent, 300, 100))
    }

    @Test
    fun decide_fallsBackToRemoveForTinyTilesAndOversizedOrDownsampledImages() {
        // Blink がアイコン判定で再反転し得る 100x100 以下は除去にフォールバック。
        val smallTile = solidPixels(64, 64, 0xFFFFFFFF.toInt())
        assertEquals(
            DarkBackgroundImageClassifier.Decision.Remove,
            DarkBackgroundImageClassifier.decide(smallTile, 64, 64)
        )

        // 画素数が大きすぎる画像も除去にフォールバック。
        val large = solidPixels(600, 600, 0xFFF8F8F8.toInt())
        assertEquals(
            DarkBackgroundImageClassifier.Decision.Remove,
            DarkBackgroundImageClassifier.decide(large, 600, 600)
        )

        // ダウンサンプリング済みの場合も差し替えず除去。
        val sampled = solidPixels(300, 100, 0xFFFFFFFF.toInt())
        assertEquals(
            DarkBackgroundImageClassifier.Decision.Remove,
            DarkBackgroundImageClassifier.decide(sampled, 300, 100, downsampled = true)
        )
    }

    @Test
    fun darkenPixel_preservesTransparencyAndMapsWhiteToDarkPageColor() {
        assertEquals(0, DarkBackgroundImageClassifier.darkenPixel(0x00FFFFFF))
        assertEquals(PageLook.DARK_PAGE_COLOR, DarkBackgroundImageClassifier.darkenPixel(0xFFFFFFFF.toInt()))
        val semi = DarkBackgroundImageClassifier.darkenPixel(0x80FFFFFF.toInt())
        assertEquals(0x80, (semi ushr 24) and 0xFF)
        assertEquals(0x12, (semi ushr 16) and 0xFF)
    }

    @Test
    fun decodeDataImageUri_validatesMimeBase64AndSizeLimit() {
        val raw = byteArrayOf(1, 2, 3, 4, 5)
        val b64 = Base64.getEncoder().encodeToString(raw)
        val ok = DarkBackgroundImageClassifier.decodeDataImageUri("data:image/png;base64,$b64", maxBytes = 16)
        assertNotNull(ok)
        assertArrayEquals(raw, ok)

        assertNull(DarkBackgroundImageClassifier.decodeDataImageUri("data:image/svg+xml;base64,$b64"))
        assertNull(DarkBackgroundImageClassifier.decodeDataImageUri("data:text/plain;base64,$b64"))
        assertNull(DarkBackgroundImageClassifier.decodeDataImageUri("data:image/png;base64,$b64", maxBytes = 3))
        assertNull(DarkBackgroundImageClassifier.decodeDataImageUri("https://example.com/a.png"))
    }

    @Test
    fun parseScanResult_filtersSchemesDeduplicatesAndCapsCount() {
        val raw = "\"[" +
            "\\\"https://a.example/1.gif\\\"," +
            "\\\"https://a.example/1.gif\\\"," +
            "\\\"http://insecure.example/2.gif\\\"," +
            "\\\"javascript:alert(1)\\\"," +
            "\\\"data:image/png;base64,AAAA\\\"," +
            "\\\"https://a.example/3.png\\\"," +
            "\\\"https://a.example/4.png\\\"," +
            "\\\"https://a.example/5.png\\\"," +
            "\\\"https://a.example/6.png\\\"," +
            "\\\"https://a.example/7.png\\\"," +
            "\\\"https://a.example/8.png\\\"," +
            "\\\"https://a.example/9.png\\\"," +
            "\\\"https://a.example/10.png\\\"" +
            "]\""
        val urls = DarkBackgroundImageClassifier.parseScanResult(raw)
        assertEquals(DarkBackgroundImageClassifier.MAX_URLS_PER_PAGE, urls.size)
        assertEquals("https://a.example/1.gif", urls[0])
        assertEquals("data:image/png;base64,AAAA", urls[1])
        assertFalse(urls.any { it.startsWith("http://") || it.startsWith("javascript:") })
        assertTrue(DarkBackgroundImageClassifier.parseScanResult("null").isEmpty())
    }

    @Test
    fun generatedScripts_includeGuardsAndGenerationToken() {
        val scan = DarkBackgroundImageClassifier.scanJs(42)
        assertTrue(scan.contains("color-scheme"))
        assertTrue(scan.contains("gen: 42"))

        val apply = DarkBackgroundImageClassifier.applyJs(
            42,
            mapOf("https://dfinance.ismcdn.jp/inner-bg.gif" to "data:image/png;base64,AAA=")
        )
        assertTrue(apply.contains("state.pending.gen !== 42"))
        assertTrue(apply.contains("__arch_dark_bg_fix"))
        assertTrue(apply.contains("data:image/png;base64,AAA="))

        val clear = DarkBackgroundImageClassifier.clearJs()
        assertTrue(clear.contains("__arch_dark_bg_fix"))
        assertTrue(clear.contains("data-arch-dark-bg"))
    }
}
