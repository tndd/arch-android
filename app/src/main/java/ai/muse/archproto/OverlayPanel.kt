package ai.muse.archproto

/**
 * Common lifecycle hooks for top-level overlays and floating panels attached
 * to [MainActivity]'s root container. Registering panels in one list avoids
 * scattered `::xxx.isInitialized` checks whenever system insets or the active
 * space's [ThemePalette] change.
 */
internal interface OverlayPanel {
    fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {}
    fun applyTheme(palette: ThemePalette) {}
}
