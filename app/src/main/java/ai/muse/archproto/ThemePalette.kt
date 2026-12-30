package ai.muse.archproto

import kotlin.math.pow
import kotlin.math.roundToInt

internal data class ThemePalette(
    val sidebarTop: Int,
    val sidebarBottom: Int,
    val commandBarTop: Int,
    val commandBarBottom: Int,
    val commandBarCard: Int,
    val commandBarBorder: Int,
    val sheetBg: Int,
    val sheetBorder: Int,
    val tileBg: Int,
    val tileSelectedBg: Int,
    val tileBorder: Int,
    val tileSelectedBorder: Int,
    val rowSwipeSurface: Int,
    val dividerLine: Int,
    val snackbarBg: Int,
    val snackbarBorder: Int,
    val accentColor: Int,
    val progressBarColor: Int
)

/**
 * Pure-Kotlin ARGB theme derivation from a space's chosen color.
 * Uses bit arithmetic (no Android Color.* runtime calls) so contrast and
 * surface invariants are directly verifiable in JVM unit tests.
 */
internal object ThemePaletteFactory {
    private const val BASE_SIDEBAR_TOP = 0xFF22253E.toInt()
    private const val BASE_SIDEBAR_BOTTOM = 0xFF171A2E.toInt()
    private const val BASE_COMMAND_CARD = 0xFF111324.toInt()
    private const val BASE_COMMAND_BORDER = 0xFF34395E.toInt()
    private const val BASE_TILE = 0xFF363C5F.toInt()
    private const val BASE_TILE_SEL = 0xFF474E78.toInt()
    private const val BASE_ROW_FACE = 0xFF1E2243.toInt()
    private const val BASE_LINE = 0xFF454A6E.toInt()
    private const val BASE_MUTED = 0xFFA3A8C2.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    const val DEFAULT_SPACE_COLOR = 0xFF5B8CFF.toInt()

    val DEFAULT: ThemePalette = fromSpaceColor(DEFAULT_SPACE_COLOR)

    fun fromSpaceColor(spaceColor: Int): ThemePalette {
        val sidebarTop = blendArgb(BASE_SIDEBAR_TOP, spaceColor, 0.16f)
        val sidebarBottom = blendArgb(BASE_SIDEBAR_BOTTOM, spaceColor, 0.09f)
        val commandBarTop = blendArgb(BASE_SIDEBAR_TOP, spaceColor, 0.18f)
        val commandBarBottom = blendArgb(BASE_SIDEBAR_BOTTOM, spaceColor, 0.09f)
        val commandBarCard = blendArgb(BASE_COMMAND_CARD, spaceColor, 0.05f)
        val commandBarBorder = blendArgb(BASE_COMMAND_BORDER, spaceColor, 0.24f)
        val sheetBg = blendArgb(BASE_SIDEBAR_TOP, spaceColor, 0.11f)
        val sheetBorder = withAlpha(blendArgb(BASE_MUTED, spaceColor, 0.28f), 0x48)
        val tileBg = blendArgb(BASE_TILE, spaceColor, 0.10f)
        val tileSelectedBg = blendArgb(BASE_TILE_SEL, spaceColor, 0.22f)
        val tileBorder = withAlpha(blendArgb(BASE_MUTED, spaceColor, 0.22f), 0x33)
        val rowSwipeSurface = blendArgb(BASE_ROW_FACE, spaceColor, 0.11f)
        val dividerLine = withAlpha(blendArgb(BASE_LINE, spaceColor, 0.18f), 0xC8)
        val snackbarBg = blendArgb(BASE_COMMAND_CARD, spaceColor, 0.08f)
        val snackbarBorder = withAlpha(blendArgb(BASE_MUTED, spaceColor, 0.25f), 0x55)
        val accentColor = ensureMinContrast(spaceColor, commandBarCard, minRatio = 4.0)
        val tileSelectedBorder = accentColor
        val progressBarColor = accentColor

        return ThemePalette(
            sidebarTop = sidebarTop,
            sidebarBottom = sidebarBottom,
            commandBarTop = commandBarTop,
            commandBarBottom = commandBarBottom,
            commandBarCard = commandBarCard,
            commandBarBorder = commandBarBorder,
            sheetBg = sheetBg,
            sheetBorder = sheetBorder,
            tileBg = tileBg,
            tileSelectedBg = tileSelectedBg,
            tileBorder = tileBorder,
            tileSelectedBorder = tileSelectedBorder,
            rowSwipeSurface = rowSwipeSurface,
            dividerLine = dividerLine,
            snackbarBg = snackbarBg,
            snackbarBorder = snackbarBorder,
            accentColor = accentColor,
            progressBarColor = progressBarColor
        )
    }

    fun blendArgb(base: Int, tint: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        val inv = 1f - r
        val a = ((base ushr 24) and 0xFF)
        val red = (((base ushr 16) and 0xFF) * inv + ((tint ushr 16) and 0xFF) * r).roundToInt().coerceIn(0, 255)
        val green = (((base ushr 8) and 0xFF) * inv + ((tint ushr 8) and 0xFF) * r).roundToInt().coerceIn(0, 255)
        val blue = ((base and 0xFF) * inv + (tint and 0xFF) * r).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (red shl 16) or (green shl 8) or blue
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        ((alpha.coerceIn(0, 255)) shl 24) or (color and 0x00FFFFFF)

    /** WCAG 2.1 relative luminance in [0.0, 1.0]. */
    fun relativeLuminance(color: Int): Double {
        fun linear(channel: Int): Double {
            val s = channel / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val r = linear((color ushr 16) and 0xFF)
        val g = linear((color ushr 8) and 0xFF)
        val b = linear(color and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** WCAG 2.1 contrast ratio in [1.0, 21.0]. */
    fun contrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    /** Lightens [fg] toward white in small steps until contrast against [bg] meets [minRatio]. */
    fun ensureMinContrast(fg: Int, bg: Int, minRatio: Double = 4.5): Int {
        val opaqueFg = withAlpha(fg, 0xFF)
        if (contrastRatio(opaqueFg, bg) >= minRatio) return opaqueFg
        for (step in 1..20) {
            val candidate = blendArgb(opaqueFg, WHITE, step / 20f)
            if (contrastRatio(candidate, bg) >= minRatio) return candidate
        }
        return WHITE
    }

    /** Subtle brand tint for favorite tiles based on host name. */
    fun favoriteBrandTint(host: String): Int? {
        val h = host.lowercase().removePrefix("www.")
        return when {
            h.contains("youtube.") -> 0xFFFF2E2E.toInt()
            h.contains("mail.google.") -> 0xFFEA4335.toInt()
            h.contains("gemini.") -> 0xFF5B8CFF.toInt()
            h.contains("claude.") || h.contains("anthropic.") -> 0xFFD97757.toInt()
            h.contains("github.") -> 0xFF8B949E.toInt()
            h.contains("x.com") || h.contains("twitter.") -> 0xFF1DA1F2.toInt()
            else -> null
        }
    }
}
