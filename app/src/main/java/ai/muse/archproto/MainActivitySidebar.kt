package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

internal fun MainActivity.openSidebar() {
    if (isTwoPaneActive) {
        sidebarOpen = true
        scrim.visibility = View.GONE
        sidebar.translationX = 0f
        refreshSidebarDynamic()
        return
    }
    if (sidebarOpen) return
    sidebarOpen = true
    scrim.visibility = View.VISIBLE
    sidebar.animate().translationX(0f).setDuration(220).start()
    refreshSidebarDynamic()
}

internal fun MainActivity.closeSidebar() {
    hideSettingsPage()
    hideHistoryPage()
    if (isTwoPaneActive) {
        hideKeyboard()
        return
    }
    if (!sidebarOpen) return
    sidebarOpen = false
    scrim.visibility = View.GONE
    sidebar.animate().translationX(-sidebarWidth.toFloat()).setDuration(200).start()
    hideKeyboard()
}

// ---- Sidebar construction ---------------------------------------------
internal fun MainActivity.navButton(glyph: String, onClick: () -> Unit): TextView =
    TextView(this).apply {
        text = glyph
        textSize = 22f
        setTextColor(muted)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        setOnClickListener { onClick() }
    }

internal fun MainActivity.buildSidebar(): LinearLayout {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sbBg, sbBg2)
        )
        setPadding(dp(16), dp(16), dp(16), dp(12))
        elevation = dpF(10)
    }
    // Axis-A horizontal swipe on the sidebar background itself:
    // [History/Archive] <-> [Space 0] <-> [Space 1] ... <-> [Close].
    // consumeDown = true keeps taps on empty sidebar background from
    // falling through to the scrim behind it.
    installSidebarHorizontalSwipe(bar, consumeDown = true)

    // Address pill at the very top of the sidebar (no redundant nav row).
    // The Site Control Center slider icon sits inside the pill's right end.
    // On wide screens (>= 560dp), a two-pane pin button appears beside it.
    val topBarRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4)
            bottomMargin = dp(14)
        }
    }
    val addressRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(tile, 13)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    addressEdit = EditText(this).apply {
        textSize = 15f
        setTextColor(textMain)
        setHintTextColor(muted)
        hint = "Search or enter URL..."
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_GO
        background = null
        setPadding(dp(15), dp(11), dp(4), dp(11))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        setOnEditorActionListener { _, actionId, ev ->
            val enter = actionId == EditorInfo.IME_ACTION_GO ||
                (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
            if (enter) {
                navigateFromAddress()
                true
            } else false
        }
    }
    addressRow.addView(addressEdit)
    addressRow.addView(SliderIconView(this, tile).apply {
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            rightMargin = dp(8)
        }
        setOnClickListener { showSettingsPage() }
    })
    topBarRow.addView(addressRow)

    sidebarPinIcon = SidebarPinIconView(this, muted, initialPinned = sidebarPinnedTwoPane)
    sidebarPinBtn = FrameLayout(this).apply {
        contentDescription = "2ペイン表示を切り替え"
        background = rounded(tile, 10)
        visibility = if (canUseTwoPane()) View.VISIBLE else View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(42)).apply {
            leftMargin = dp(8)
        }
        addView(sidebarPinIcon, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { toggleTwoPaneSidebar() }
    }
    topBarRow.addView(sidebarPinBtn)
    bar.addView(topBarRow)
    // Swiping the pill left-to-right opens the history page (v8).
    // The detector sits on the EditText (which owns most of the
    // pill's surface) and on the row itself for its padding areas.
    installPillSwipe(addressEdit)
    installPillSwipe(addressRow)

    // Favorites grid (rebuilt from state)
    favBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }
    }
    bar.addView(favBox)

    // Space content container: header + shelf + Clear + New Tab + flow.
    // Sits below the fixed address pill and favorites grid so switching
    // spaces slides only the space content, matching desktop Arc.
    bar.clipChildren = false
    spaceContentBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
    }

    // Space header (rebuilt from state)
    spaceHeaderBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    spaceContentBox.addView(spaceHeaderBox)

    // Pinned rows (rebuilt from state)
    pinnedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    spaceContentBox.addView(pinnedBox)

    // Divider with "Clear"
    val divider = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(4))
    }
    divider.addView(View(this).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
    })
    divider.addView(TextView(this).apply {
        text = "Clear"
        textSize = 14f
        setTextColor(muted)
        setPadding(dp(10), 0, 0, 0)
        setOnClickListener { clearUnpinnedTabs() }
    })
    spaceContentBox.addView(divider)

    // Desktop Arc-style "+ New Tab" row directly under the Clear divider,
    // replacing the old floating blue button.
    val newTabRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(11), dp(10), dp(8), dp(10))
        setOnClickListener { addTab() }
        setOnLongClickListener {
            showDarkMenuDialog("新しいタブ", listOf("通常のタブを開く", "シークレットタブを開く")) { which ->
                if (which == 0) addTab() else addIncognitoTab()
            }
            true
        }
    }
    newTabRow.addView(TextView(this).apply {
        text = "+"
        textSize = 20f
        setTextColor(muted)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
    })
    newTabRow.addView(TextView(this).apply {
        text = "New Tab"
        textSize = 15f
        setTextColor(muted)
        setPadding(dp(11), 0, 0, 0)
    })
    spaceContentBox.addView(newTabRow)

    tabRecycler = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@buildSidebar)
        overScrollMode = View.OVER_SCROLL_ALWAYS
        clipChildren = false
        clipToPadding = false
        edgeEffectFactory = object : RecyclerView.EdgeEffectFactory() {
            private var activeOverscrollAnim: android.animation.ValueAnimator? = null

            override fun createEdgeEffect(view: RecyclerView, direction: Int): android.widget.EdgeEffect {
                return object : android.widget.EdgeEffect(view.context) {
                    private var rawPull = 0f
                    private val sign = if (direction == DIRECTION_TOP) 1f else -1f

                    private fun dim(): Float = view.height.toFloat().coerceAtLeast(dpF(420))

                    private fun applyPullDelta(deltaDistance: Float): Float {
                        if (dragInProgress) return 0f
                        val d = dim()
                        if (activeOverscrollAnim != null) {
                            activeOverscrollAnim?.cancel()
                            activeOverscrollAnim = null
                            val existing = view.translationY * sign
                            rawPull = if (existing > 0f) {
                                SpringMotion.inverseRubberBand(existing, d)
                            } else 0f
                        }
                        val prevRaw = rawPull
                        val nextRaw = (prevRaw + deltaDistance * d).coerceAtLeast(0f)
                        rawPull = nextRaw
                        view.translationY = SpringMotion.rubberBand(rawPull, d) * sign
                        return (nextRaw - prevRaw) / d
                    }

                    override fun onPull(deltaDistance: Float) {
                        applyPullDelta(deltaDistance)
                    }

                    override fun onPull(deltaDistance: Float, displacement: Float) {
                        applyPullDelta(deltaDistance)
                    }

                    override fun onPullDistance(deltaDistance: Float, displacement: Float): Float {
                        return applyPullDelta(deltaDistance)
                    }

                    override fun getDistance(): Float {
                        return if (rawPull > 0f) (rawPull / dim()).coerceAtLeast(0.001f) else 0f
                    }

                    override fun onRelease() {
                        rawPull = 0f
                        if (kotlin.math.abs(view.translationY) > 0.5f) {
                            activeOverscrollAnim?.cancel()
                            activeOverscrollAnim = SpringMotion.animateTranslationYTo(
                                view = view,
                                targetY = 0f,
                                onEnd = { activeOverscrollAnim = null }
                            )
                        } else {
                            view.translationY = 0f
                        }
                    }

                    override fun onAbsorb(velocity: Int) {
                        if (dragInProgress) return
                        rawPull = 0f
                        val peak = SpringMotion.momentumPeakOffset(
                            impactSpeedPxPerSec = kotlin.math.abs(velocity).toFloat(),
                            viewportDimension = dim(),
                            maxFractionOfViewport = 0.16f
                        )
                        if (peak < dpF(4)) return
                        activeOverscrollAnim?.cancel()
                        activeOverscrollAnim = SpringMotion.animateEdgeImpact(
                            view = view,
                            peakOffsetPx = peak * sign,
                            onEnd = { activeOverscrollAnim = null }
                        )
                    }

                    override fun draw(canvas: android.graphics.Canvas): Boolean = false
                    override fun isFinished(): Boolean = rawPull <= 0f
                }
            }
        }
    }
    tabAdapter = TabListAdapter(this)
    tabRecycler.adapter = tabAdapter
    tabScrollWrap = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        clipChildren = false
        addView(tabRecycler, FrameLayout.LayoutParams(-1, -1))
    }
    spaceContentBox.addView(tabScrollWrap)
    bar.addView(spaceContentBox)

    // Attach the same Axis-A horizontal swipe to empty areas inside
    // the list, divider, new-tab row, and footer so swiping any empty
    // space on the sidebar drives [History <-> Spaces <-> Close].
    installSidebarHorizontalSwipe(tabRecycler, consumeDown = false)
    installSidebarHorizontalSwipe(divider, consumeDown = false)
    installSidebarHorizontalSwipe(newTabRow, consumeDown = false)

    // Minimal desktop-Arc sidebar footer:
    // left = archive box, center = space indicators (hidden when only 1 space),
    // right = "+" to add a new space.
    val footer = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(40)).apply {
            topMargin = dp(4)
        }
    }
    installSidebarHorizontalSwipe(footer, consumeDown = false)
    footer.addView(ArchiveBoxIconView(this, muted).apply {
        contentDescription = "履歴とアーカイブ"
        setOnClickListener { openHistoryPageAnimated() }
    }, FrameLayout.LayoutParams(dp(36), dp(36)).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    })
    spaceIndicatorBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }
    footer.addView(spaceIndicatorBox, FrameLayout.LayoutParams(-2, -2).apply {
        gravity = Gravity.CENTER
    })
    footer.addView(TextView(this).apply {
        text = "+"
        textSize = 22f
        setTextColor(muted)
        gravity = Gravity.CENTER
        contentDescription = "スペースを追加"
        setOnClickListener { promptNewSpace() }
    }, FrameLayout.LayoutParams(dp(36), dp(36)).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    })
    bar.addView(footer)
    return bar
}

// ---- Favorites ---------------------------------------------------------
internal fun MainActivity.rebuildFavorites() {
    if (!uiReady) return
    favBox.removeAllViews()
    val favs = state.favorites
    // At least the 2x2 grid of the mock; extra favorites wrap to more rows.
    val slots = if (favs.size <= 4) 4 else favs.size + (favs.size % 2)
    var i = 0
    while (i < slots) {
        val rowBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            if (i + 2 < slots || favs.size > 4) {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(11) }
            }
        }
        for (col in 0 until 2) {
            val idx = i + col
            val fav = favs.getOrNull(idx)
            val tileView = if (fav != null) favoriteTile(fav) else emptyTile()
            tileView.layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                if (col == 0) rightMargin = dp(11)
            }
            rowBox.addView(tileView)
        }
        favBox.addView(rowBox)
        i += 2
    }
}

internal val MainActivity.themePalette: ThemePalette
    get() = ThemePaletteFactory.fromSpaceColor(space.color)

private fun MainActivity.favoriteTile(fav: FavoriteData): View {
    val host = Uri.parse(fav.url).host ?: ""
    val sel = state.activeFavoriteTabId == fav.tabId
    val palette = themePalette
    val brandTint = ThemePaletteFactory.favoriteBrandTint(host)
    val baseTileColor = if (brandTint != null) {
        ThemePaletteFactory.blendArgb(palette.tileBg, brandTint, 0.14f)
    } else {
        palette.tileBg
    }
    val selTileColor = if (brandTint != null) {
        ThemePaletteFactory.blendArgb(palette.tileSelectedBg, brandTint, 0.16f)
    } else {
        palette.tileSelectedBg
    }
    val tileView = FrameLayout(this).apply {
        tag = fav
        contentDescription = fav.name
        background = if (sel) {
            rounded(selTileColor, 15, palette.tileSelectedBorder, 2)
        } else {
            rounded(baseTileColor, 15, palette.tileBorder, 1)
        }
        val inner = LinearLayout(this@favoriteTile).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        inner.addView(favoriteGlyph(fav))
        addView(inner)
        setOnClickListener { selectFavorite(fav) }
        // installFavDrag arms the drag from the framework
        // long-press listener (v11) and turns the press into a
        // drag (or the remove menu, on a stationary release).
    }
    installFavDrag(tileView, fav)
    return tileView
}

/** Real site favicon when available, falling back to a crisp brand glyph or letter disc. */
internal fun MainActivity.favoriteGlyph(fav: FavoriteData): View {
    val host = Uri.parse(fav.url).host ?: ""
    val fallback = favoriteFallbackGlyph(fav, host.removePrefix("www."))
    val box = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(28))
    }
    val img = android.widget.ImageView(this).apply {
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, dpF(6))
            }
        }
        clipToOutline = true
        visibility = View.GONE
    }
    box.addView(fallback, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
    box.addView(img, FrameLayout.LayoutParams(dp(26), dp(26)).apply { gravity = Gravity.CENTER })
    val cached = if (isFaviconCacheInitialized()) faviconCache.getCached(host) else null
    if (cached != null) {
        img.setImageBitmap(cached)
        img.visibility = View.VISIBLE
        fallback.visibility = View.GONE
    } else if (isFaviconCacheInitialized() && host.isNotBlank()) {
        faviconCache.fetch(host) { bmp ->
            img.setImageBitmap(bmp)
            img.visibility = View.VISIBLE
            fallback.visibility = View.GONE
        }
    }
    return box
}

private fun MainActivity.favoriteFallbackGlyph(fav: FavoriteData, host: String): View {
    return when {
        host.contains("youtube.") -> TextView(this).apply {
            text = "▶"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(Color.rgb(0xFF, 0x2E, 0x2E), 6)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(24))
        }
        host.contains("mail.google.") || fav.name.equals("Gmail", true) -> TextView(this).apply {
            text = "M"
            textSize = 24f
            setTextColor(Color.rgb(0xEA, 0x43, 0x35))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        host.contains("gemini.") -> TextView(this).apply {
            text = "✦"
            textSize = 22f
            setTextColor(accent)
            gravity = Gravity.CENTER
        }
        host.contains("claude.") || host.contains("anthropic.") -> TextView(this).apply {
            text = "∿∿"
            textSize = 18f
            setTextColor(Color.rgb(0x7A, 0xA2, 0xFF))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
            gravity = Gravity.CENTER
        }
        else -> letterBadge(fav.url, 24)
    }
}

private fun MainActivity.emptyTile(): View =
    FrameLayout(this).apply {
        background = rounded(Color.argb(0x59, 0x36, 0x3C, 0x5F), 15)
        addView(TextView(this@emptyTile).apply {
            text = "＋"
            textSize = 16f
            setTextColor(Color.argb(0x66, 0xA3, 0xA8, 0xC2))
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        })
        // No tap action and no explanatory dialog (v8): an empty
        // slot is a placeholder, not a place for instructions.
    }

private fun MainActivity.toggleStockSection() {
    stockExpanded = !stockExpanded
    spaceChevronView?.animate()
        ?.rotation(if (stockExpanded) 0f else 90f)
        ?.setDuration(180)
        ?.start()
    if (!isPinnedBoxInitialized()) return
    stockToggleAnimator?.cancel()
    stockToggleAnimator = null
    pinnedBox.animate().cancel()
    if (stockExpanded) {
        pinnedBox.visibility = View.VISIBLE
        pinnedBox.alpha = 0f
        pinnedBox.measure(
            View.MeasureSpec.makeMeasureSpec(
                (pinnedBox.parent as? View)?.width ?: resources.displayMetrics.widthPixels,
                View.MeasureSpec.AT_MOST
            ),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val targetH = pinnedBox.measuredHeight
        val lp = pinnedBox.layoutParams
        lp.height = 0
        pinnedBox.layoutParams = lp
        stockToggleAnimator = android.animation.ValueAnimator.ofInt(0, targetH).apply {
            duration = 180
            addUpdateListener { anim ->
                val p = pinnedBox.layoutParams
                p.height = anim.animatedValue as Int
                pinnedBox.layoutParams = p
                pinnedBox.alpha = anim.animatedFraction
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (stockToggleAnimator !== animation) return
                    stockToggleAnimator = null
                    val p = pinnedBox.layoutParams
                    p.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    pinnedBox.layoutParams = p
                    pinnedBox.alpha = 1f
                }
            })
            start()
        }
    } else {
        val startH = pinnedBox.height
        if (startH <= 0) {
            pinnedBox.visibility = View.GONE
            val p = pinnedBox.layoutParams
            p.height = ViewGroup.LayoutParams.WRAP_CONTENT
            pinnedBox.layoutParams = p
            pinnedBox.alpha = 1f
            return
        }
        stockToggleAnimator = android.animation.ValueAnimator.ofInt(startH, 0).apply {
            duration = 180
            addUpdateListener { anim ->
                val p = pinnedBox.layoutParams
                p.height = anim.animatedValue as Int
                pinnedBox.layoutParams = p
                pinnedBox.alpha = 1f - anim.animatedFraction
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (stockToggleAnimator !== animation) return
                    stockToggleAnimator = null
                    pinnedBox.visibility = View.GONE
                    val p = pinnedBox.layoutParams
                    p.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    pinnedBox.layoutParams = p
                    pinnedBox.alpha = 1f
                }
            })
            start()
        }
    }
}

internal fun MainActivity.applySpaceThemeBackground() {
    val palette = themePalette
    if (isSidebarInitialized()) {
        sidebar.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.sidebarTop, palette.sidebarBottom)
        )
    }
    if (isPageProgressBarInitialized()) {
        pageProgressBar.setBackgroundColor(palette.progressBarColor)
    }
    if (isWebContainerInitialized()) {
        webContainer.setBackgroundColor(palette.sidebarBottom)
    }
    if (isSidebarPinInitialized()) {
        val active = isTwoPaneActive
        sidebarPinBtn.background = if (active) {
            rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x33), 10, palette.accentColor, 1)
        } else {
            rounded(palette.tileBg, 10)
        }
        sidebarPinIcon.pinned = active
        sidebarPinIcon.tintColor = if (active) palette.accentColor else muted
    }
    overlayPanels.forEach { it.applyTheme(palette) }
}

internal fun MainActivity.rebuildSpaceIndicators() {
    if (!isSpaceIndicatorBoxInitialized()) return
    spaceIndicatorBox.removeAllViews()
    if (state.spaces.size <= 1) {
        spaceIndicatorBox.visibility = View.GONE
        return
    }
    spaceIndicatorBox.visibility = View.VISIBLE
    val curId = state.currentSpaceId
    val curIdx = state.spaces.indexOfFirst { it.id == curId }.coerceAtLeast(0)
    state.spaces.forEachIndexed { idx, sp ->
        val active = sp.id == curId
        val pill = View(this).apply {
            background = rounded(
                if (active) Color.argb(0xDC, 0xEC, 0xEE, 0xF6)
                else Color.argb(0x55, 0xA3, 0xA8, 0xC2),
                4
            )
            layoutParams = LinearLayout.LayoutParams(
                if (active) dp(22) else dp(7),
                dp(7)
            ).apply {
                leftMargin = dp(4)
                rightMargin = dp(4)
            }
            contentDescription = sp.name
            setOnClickListener {
                if (sp.id != state.currentSpaceId) {
                    val dir = if (idx > curIdx) 1 else -1
                    switchSpaceAnimated(sp, dir)
                }
            }
        }
        spaceIndicatorBox.addView(pill)
    }
}

internal fun MainActivity.switchSpaceAnimated(target: SpaceData, direction: Int) {
    if (target.id == state.currentSpaceId) return
    hapticTick(sidebar)
    val w = (if (isSpaceContentBoxInitialized() && spaceContentBox.width > 0) {
        spaceContentBox.width
    } else sidebarWidth).toFloat().coerceAtLeast(dpF(240))
    val outX = if (direction >= 0) -w * 0.35f else w * 0.35f
    val inX = if (direction >= 0) w * 0.35f else -w * 0.35f
    spaceContentBox.animate().cancel()
    spaceContentBox.animate().translationX(outX).alpha(0f).setDuration(120)
        .withEndAction {
            state.activeFavoriteTabId = -1L
            state.currentSpaceId = target.id
            target.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
            saveState()
            refreshSidebarDynamic()
            spaceContentBox.translationX = inX
            spaceContentBox.alpha = 0f
            spaceContentBox.animate().translationX(0f).alpha(1f).setDuration(170).start()
        }
        .start()
}

private fun MainActivity.openHistoryPageAnimated() {
    if (isHistoryControllerInitialized()) historyController.openAnimated()
}

// ---- Space header -------------------------------------------------------
internal fun MainActivity.rebuildSpaceHeader() {
    if (!uiReady) return
    spaceHeaderBox.removeAllViews()
    spaceHeaderBox.setPadding(0, dp(2), 0, dp(10))
    spaceHeaderBox.setOnClickListener { toggleStockSection() }
    spaceHeaderBox.setOnLongClickListener {
        showSpaceManageMenu()
        true
    }
    spaceHeaderBox.addView(View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(space.color)
        }
        layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
    })
    spaceHeaderBox.addView(TextView(this).apply {
        text = space.name
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        setPadding(dp(9), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    // Three-dot overflow menu button immediately to the left of the chevron.
    spaceHeaderBox.addView(MoreDotsIconView(this, muted).apply {
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(30)).apply {
            rightMargin = dp(2)
        }
        contentDescription = "スペースメニュー"
        setOnClickListener { showSpaceActionsMenu() }
    })
    val chevron = ChevronIconView(this, muted).apply {
        rotation = if (stockExpanded) 0f else 90f
        layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        contentDescription = if (stockExpanded) "ストックを閉じる" else "ストックを開く"
    }
    spaceChevronView = chevron
    spaceHeaderBox.addView(chevron)
}

// ---- Tab rows -------------------------------------------------------------

private fun MainActivity.letterBadge(url: String, sizeDp: Int = 22): TextView {
    val host = (Uri.parse(url).host ?: "?").removePrefix("www.")
    val hue = (host.hashCode() and 0xFFFFFF) % 360
    val bg = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f))
    return TextView(this).apply {
        text = host.firstOrNull()?.uppercase() ?: "?"
        textSize = 12f
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = rounded(bg, sizeDp / 2)
        layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
}

internal fun MainActivity.faviconDot(url: String, sizeDp: Int = 22): View {
    val host = Uri.parse(url).host ?: ""
    val wrap = FrameLayout(this).apply {
        background = rounded(Color.argb(0x14, 0xFF, 0xFF, 0xFF), 6)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
    val fallback = letterBadge(url, sizeDp)
    val img = android.widget.ImageView(this).apply {
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, dpF(4))
            }
        }
        clipToOutline = true
        visibility = View.GONE
    }
    wrap.addView(fallback, FrameLayout.LayoutParams(-1, -1))
    val inset = dp(1)
    wrap.addView(img, FrameLayout.LayoutParams(-1, -1).apply {
        setMargins(inset, inset, inset, inset)
    })
    val cached = if (isFaviconCacheInitialized()) faviconCache.getCached(host) else null
    if (cached != null) {
        img.setImageBitmap(cached)
        img.visibility = View.VISIBLE
        fallback.visibility = View.GONE
    } else if (isFaviconCacheInitialized() && host.isNotBlank()) {
        faviconCache.fetch(host) { bmp ->
            img.setImageBitmap(bmp)
            img.visibility = View.VISIBLE
            fallback.visibility = View.GONE
        }
    }
    return wrap
}

internal fun MainActivity.refreshSidebarDynamic() {
    if (!uiReady) return
    // During a drag the sidebar is the drag's stage: rebuilding
    // it would detach the dragged row / tile and recycle the list
    // under the finger, killing the gesture (v11). Every drop
    // path clears its drag flag before calling this, so the
    // settled state is still rendered in full.
    if (sidebarInteractionBusy) {
        sidebarRefreshDeferred = true
        return
    }
    sidebarRefreshDeferred = false
    applySpaceThemeBackground()
    if (commandBarVisible) {
        applyCommandBarTheme()
        refreshCommandBarResults()
    }
    syncSettingsSwitches()
    // Defer heavy sidebar view rebuilds while the sidebar is hidden;
    // openSidebar() will rebuild once when the user opens it.
    if (!sidebarOpen) {
        sidebarDirty = true
        return
    }
    sidebarDirty = false
    openSwipeView = null // rows are rebuilt below; any open swipe row is gone
    // A space with zero tabs must still rebuild the sidebar (empty
    // lists, current space header); returning early here left the
    // previous space's rows on screen. Only the address text needs
    // an active tab.
    val displayUrl = state.activeDisplayUrl()
    val activeIncognito = state.activeFavoriteTabId == -1L && space.activeTab()?.incognito == true
    (addressEdit.parent as? View)?.background = if (activeIncognito) {
        rounded(Color.rgb(0x31, 0x24, 0x4A), 13, Color.argb(0xCC, 0xB8, 0x94, 0xF5), 1)
    } else {
        rounded(tile, 13)
    }
    if (displayUrl != null && !addressEdit.hasFocus()) {
        val display = if (isNewTabUrl(displayUrl)) "" else (Uri.parse(displayUrl).host ?: displayUrl)
        addressEdit.setText(display)
    }
    rebuildFavorites()
    rebuildSpaceHeader()
    rebuildPinned()
    rebuildTabList()
    rebuildSpaceIndicators()
}
