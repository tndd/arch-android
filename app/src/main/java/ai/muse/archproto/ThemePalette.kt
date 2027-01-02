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
    val progressBarColor: Int,
    val isLight: Boolean = false,
    val textMain: Int = 0xFFECEEF6.toInt(),
    val textMuted: Int = 0xFFA3A8C2.toInt(),
    val scrimColor: Int = 0x8C0A0B1A.toInt(),
    val rippleColor: Int = 0x36FFFFFF.toInt(),
    val dangerText: Int = 0xFFFF6B73.toInt(),
    val switchOffTrack: Int = 0xFF686E93.toInt()
)

/**
 * Pure-Kotlin ARGB theme derivation from a space's chosen color (dark and light).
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
    private const val DARK_TEXT_MAIN = 0xFFECEEF6.toInt()
    private const val DARK_SCRIM = 0x8C0A0B1A.toInt()
    private const val DARK_RIPPLE = 0x36FFFFFF.toInt()

    private const val LIGHT_SIDEBAR_TOP = 0xFFF5F7FC.toInt()
    private const val LIGHT_SIDEBAR_BOTTOM = 0xFFEAEFF8.toInt()
    private const val LIGHT_COMMAND_CARD = 0xFFFFFFFF.toInt()
    private const val LIGHT_COMMAND_BORDER = 0xFFC8D1E6.toInt()
    private const val LIGHT_TILE = 0xFFE2E7F4.toInt()
    private const val LIGHT_TILE_SEL = 0xFFD2DBF2.toInt()
    private const val LIGHT_ROW_FACE = 0xFFEEF2FA.toInt()
    private const val LIGHT_LINE = 0xFFC5CEE2.toInt()
    private const val LIGHT_TEXT_MAIN = 0xFF161A2E.toInt()
    private const val LIGHT_TEXT_MUTED = 0xFF565E78.toInt()
    private const val LIGHT_SCRIM = 0x5812182B.toInt()
    private const val LIGHT_RIPPLE = 0x22161A2E.toInt()

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val NEAR_BLACK = 0xFF111424.toInt()
    const val DANGER_FILL = 0xFFD9434E.toInt()
    const val DEFAULT_SPACE_COLOR = 0xFF5B8CFF.toInt()

    val DEFAULT: ThemePalette = fromSpaceColor(DEFAULT_SPACE_COLOR, light = false)

    fun fromSpaceColor(spaceColor: Int, light: Boolean = false): ThemePalette {
        if (light) {
            val sidebarTop = blendArgb(LIGHT_SIDEBAR_TOP, spaceColor, 0.06f)
            val sidebarBottom = blendArgb(LIGHT_SIDEBAR_BOTTOM, spaceColor, 0.08f)
            val commandBarTop = blendArgb(LIGHT_SIDEBAR_TOP, spaceColor, 0.08f)
            val commandBarBottom = blendArgb(LIGHT_SIDEBAR_BOTTOM, spaceColor, 0.10f)
            val commandBarCard = LIGHT_COMMAND_CARD
            val commandBarBorder = blendArgb(LIGHT_COMMAND_BORDER, spaceColor, 0.22f)
            val sheetBg = blendArgb(LIGHT_COMMAND_CARD, spaceColor, 0.04f)
            val sheetBorder = withAlpha(blendArgb(LIGHT_COMMAND_BORDER, spaceColor, 0.24f), 0xB8)
            val tileBg = blendArgb(LIGHT_TILE, spaceColor, 0.08f)
            val tileSelectedBg = blendArgb(LIGHT_TILE_SEL, spaceColor, 0.14f)
            val tileBorder = withAlpha(blendArgb(LIGHT_LINE, spaceColor, 0.22f), 0x88)
            val rowSwipeSurface = blendArgb(LIGHT_ROW_FACE, spaceColor, 0.06f)
            val dividerLine = withAlpha(blendArgb(LIGHT_LINE, spaceColor, 0.18f), 0xC8)
            val snackbarBg = blendArgb(LIGHT_COMMAND_CARD, spaceColor, 0.05f)
            val snackbarBorder = withAlpha(blendArgb(LIGHT_COMMAND_BORDER, spaceColor, 0.25f), 0xC8)
            val accentColor = ensureMinContrastOnLight(spaceColor, commandBarCard)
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
                tileSelectedBorder = accentColor,
                rowSwipeSurface = rowSwipeSurface,
                dividerLine = dividerLine,
                snackbarBg = snackbarBg,
                snackbarBorder = snackbarBorder,
                accentColor = accentColor,
                progressBarColor = accentColor,
                isLight = true,
                textMain = LIGHT_TEXT_MAIN,
                textMuted = LIGHT_TEXT_MUTED,
                scrimColor = LIGHT_SCRIM,
                rippleColor = LIGHT_RIPPLE,
                dangerText = ensureMinContrastOnLight(DANGER_FILL, sheetBg),
                switchOffTrack = 0xFF8890A8.toInt()
            )
        }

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
            progressBarColor = progressBarColor,
            isLight = false,
            textMain = DARK_TEXT_MAIN,
            textMuted = BASE_MUTED,
            scrimColor = DARK_SCRIM,
            rippleColor = DARK_RIPPLE,
            dangerText = ensureMinContrast(0xFFFF6B73.toInt(), sheetBg)
        )
    }

    internal data class BadgeColors(val background: Int, val text: Int)

    /** [card] の上に置く小さなラベルの配色。明るい配色では淡い地に濃い文字、暗い配色では濃い地に白文字。 */
    fun badgeColors(card: Int, tint: Int, light: Boolean): BadgeColors {
        if (light) {
            val background = blendArgb(card, tint, 0.16f)
            return BadgeColors(background, ensureMinContrastOnLight(tint, background))
        }
        val fill = blendArgb(card, tint, 0.55f)
        return BadgeColors(darkenForWhiteText(fill), WHITE)
    }

    private fun darkenForWhiteText(fill: Int): Int {
        for (step in 0..20) {
            val candidate = blendArgb(fill, NEAR_BLACK, step / 20f)
            if (contrastRatio(WHITE, candidate) >= 4.5) return candidate
        }
        return NEAR_BLACK
    }

    /** Darkens [fg] toward near-black in small steps until contrast against light [bg] meets [minRatio]. */
    fun ensureMinContrastOnLight(fg: Int, bg: Int, minRatio: Double = 4.5): Int {
        val opaqueFg = withAlpha(fg, 0xFF)
        if (contrastRatio(opaqueFg, bg) >= minRatio) return opaqueFg
        for (step in 1..20) {
            val candidate = blendArgb(opaqueFg, NEAR_BLACK, step / 20f)
            if (contrastRatio(candidate, bg) >= minRatio) return candidate
        }
        return NEAR_BLACK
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

    /** サイトのアイコンで最も目立つ色。白・黒・灰色だけのアイコンは null。 */
    fun dominantColor(pixels: IntArray): Int? {
        val weight = FloatArray(12)
        val sums = Array(12) { FloatArray(3) }
        var opaque = 0
        val counts = IntArray(12)
        for (color in pixels) {
            if ((color ushr 24) < 128) continue
            opaque++
            val r = (color ushr 16) and 0xFF
            val g = (color ushr 8) and 0xFF
            val b = color and 0xFF
            val max = maxOf(r, g, b)
            val delta = max - minOf(r, g, b)
            if (max < 60 || delta < max * 0.35f) continue
            val hue = when (max) {
                r -> ((g - b).toFloat() / delta + 6f) % 6f
                g -> (b - r).toFloat() / delta + 2f
                else -> (r - g).toFloat() / delta + 4f
            }
            val bucket = (hue * 2f).toInt().coerceIn(0, 11)
            val w = delta / 255f
            weight[bucket] += w
            counts[bucket]++
            sums[bucket][0] += r * w
            sums[bucket][1] += g * w
            sums[bucket][2] += b * w
        }
        val best = weight.indices.maxByOrNull { weight[it] } ?: return null
        if (weight[best] <= 0f || counts[best] < opaque * 0.05f) return null
        val (r, g, b) = sums[best].map { (it / weight[best]).roundToInt().coerceIn(0, 255) }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Subtle brand tint for favorite tiles based on host name (domain-boundary safe). */
    fun favoriteBrandTint(host: String): Int? {
        val h = host.trim().lowercase().removePrefix("www.").trimEnd('.')
        fun matchesDomain(domain: String): Boolean = h == domain || h.endsWith(".$domain")
        return when {
            matchesDomain("youtube.com") || matchesDomain("youtu.be") -> 0xFFFF2E2E.toInt()
            matchesDomain("mail.google.com") -> 0xFFEA4335.toInt()
            matchesDomain("gemini.google.com") -> 0xFF5B8CFF.toInt()
            matchesDomain("claude.ai") || matchesDomain("anthropic.com") -> 0xFFD97757.toInt()
            matchesDomain("github.com") -> 0xFF8B949E.toInt()
            matchesDomain("x.com") || matchesDomain("twitter.com") -> 0xFF1DA1F2.toInt()
            else -> null
        }
    }
}
