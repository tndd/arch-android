package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePaletteTest {

    private val textMain = 0xFFECEEF6.toInt()

    private val spaceColors = listOf(
        0xFF5B8CFF.toInt(),
        0xFF7C5CFF.toInt(),
        0xFFFF7A59.toInt(),
        0xFF3ECF8E.toInt(),
        0xFFFFC24B.toInt(),
        0xFFFF5C8A.toInt(),
        0xFF000000.toInt(), // extreme dark
        0xFFFFFFFF.toInt()  // extreme bright
    )

    @Test
    fun relativeLuminance_andContrastRatio_extremes() {
        assertEquals(0.0, ThemePaletteFactory.relativeLuminance(0xFF000000.toInt()), 1e-6)
        assertEquals(1.0, ThemePaletteFactory.relativeLuminance(0xFFFFFFFF.toInt()), 1e-6)
        assertEquals(21.0, ThemePaletteFactory.contrastRatio(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 1e-3)
    }

    @Test
    fun fromSpaceColor_preservesReadableContrast_acrossAllChoices() {
        for (c in spaceColors) {
            val p = ThemePaletteFactory.fromSpaceColor(c)
            assertTrue(
                "textMain on sidebarTop contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.sidebarTop) >= 4.5
            )
            assertTrue(
                "textMain on sidebarBottom contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.sidebarBottom) >= 4.5
            )
            assertTrue(
                "textMain on commandBarCard contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.commandBarCard) >= 4.5
            )
            assertTrue(
                "textMain on sheetBg contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.sheetBg) >= 4.5
            )
            assertTrue(
                "textMain on tileBg contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.tileBg) >= 4.5
            )
            assertTrue(
                "textMain on rowSwipeSurface contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.rowSwipeSurface) >= 4.5
            )
            assertTrue(
                "textMain on snackbarBg contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(textMain, p.snackbarBg) >= 4.5
            )
            assertTrue(
                "accentColor on commandBarCard contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(p.accentColor, p.commandBarCard) >= 4.0
            )
        }
    }

    @Test
    fun fromSpaceColor_producesDistinctPalettesForDistinctSpaces() {
        val blue = ThemePaletteFactory.fromSpaceColor(0xFF5B8CFF.toInt())
        val green = ThemePaletteFactory.fromSpaceColor(0xFF3ECF8E.toInt())
        assertNotEquals(blue.sidebarTop, green.sidebarTop)
        assertNotEquals(blue.accentColor, green.accentColor)
    }

    @Test
    fun favoriteBrandTint_recognizesCommonHosts() {
        assertNotNull(ThemePaletteFactory.favoriteBrandTint("m.youtube.com"))
        assertNotNull(ThemePaletteFactory.favoriteBrandTint("mail.google.com"))
        assertNotNull(ThemePaletteFactory.favoriteBrandTint("gemini.google.com"))
        assertNotNull(ThemePaletteFactory.favoriteBrandTint("claude.ai"))
        assertNotNull(ThemePaletteFactory.favoriteBrandTint("x.com"))
        assertNotNull(ThemePaletteFactory.favoriteBrandTint("mobile.x.com"))
        // Domain-boundary safety: hosts ending in "x.com" must not match X (Twitter)
        assertEquals(null, ThemePaletteFactory.favoriteBrandTint("netflix.com"))
        assertEquals(null, ThemePaletteFactory.favoriteBrandTint("dropbox.com"))
        assertEquals(null, ThemePaletteFactory.favoriteBrandTint("firefox.com"))
        assertEquals(null, ThemePaletteFactory.favoriteBrandTint("fedex.com"))
    }

    @Test
    fun fromSpaceColor_lightThemePreservesReadableContrast_acrossAllChoices() {
        for (c in spaceColors) {
            val p = ThemePaletteFactory.fromSpaceColor(c, light = true)
            assertTrue(p.isLight)
            assertTrue(
                "light textMain on sidebarTop contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(p.textMain, p.sidebarTop) >= 4.5
            )
            assertTrue(
                "light textMain on commandBarCard contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(p.textMain, p.commandBarCard) >= 4.5
            )
            assertTrue(
                "light textMain on tileBg contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(p.textMain, p.tileBg) >= 4.5
            )
            assertTrue(
                "light accentColor on commandBarCard contrast too low for color=${Integer.toHexString(c)}",
                ThemePaletteFactory.contrastRatio(p.accentColor, p.commandBarCard) >= 4.0
            )
        }
    }
}
