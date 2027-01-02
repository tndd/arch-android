package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// ---- Sidebar favorites grid, space header, stock toggle & favicon views ----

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

private fun MainActivity.favoriteTile(fav: FavoriteData): View {
    val host = Uri.parse(fav.url).host ?: ""
    val sel = state.activeFavoriteTabId == fav.tabId
    val palette = themePalette
    // 開いていないタイルは背景の色に合わせ、開いているタイルだけサイトの色で縁取る。
    val accent = tileAccent(host)
    val tileView = FrameLayout(this).apply {
        tag = fav
        contentDescription = fav.name
        background = if (sel) {
            rounded(
                ThemePaletteFactory.blendArgb(tileSurfaceColor(), accent, if (palette.isLight) 0.14f else 0.22f),
                15, accent, 2
            )
        } else {
            rounded(ThemePaletteFactory.withAlpha(palette.textMain, TILE_SURFACE_ALPHA), 15)
        }
        val inner = LinearLayout(this@favoriteTile).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        inner.addView(favoriteGlyph(fav))
        addView(inner)
        installPressEffect(this, PressShape.TILE, accent)
        setOnClickListener {
            pressBurst(this, PressShape.TILE)
            selectFavorite(fav, PRESS_SETTLE_DELAY_MS)
        }
    }
    installFavDrag(tileView, fav)
    return tileView
}

private const val TILE_SURFACE_ALPHA = 0x12

/** 開いていないタイルと同じ見た目の不透明な色。持ち上げた項目にも使う。 */
internal fun MainActivity.tileSurfaceColor(): Int {
    val palette = themePalette
    val background = ThemePaletteFactory.blendArgb(palette.sidebarTop, palette.sidebarBottom, 0.3f)
    return ThemePaletteFactory.blendArgb(background, palette.textMain, TILE_SURFACE_ALPHA / 255f)
}

/** サイトの色。アイコンから分からない間はスペースのテーマの色。 */
private fun MainActivity.tileAccent(host: String): Int {
    ThemePaletteFactory.favoriteBrandTint(host)?.let { return it }
    val icon = if (uiReady) faviconCache.getCached(host) else null
    val color = icon?.let {
        val small = android.graphics.Bitmap.createScaledBitmap(it, 24, 24, true)
        val pixels = IntArray(24 * 24)
        small.getPixels(pixels, 0, 24, 0, 0, 24, 24)
        ThemePaletteFactory.dominantColor(pixels)
    }
    return color ?: themePalette.accentColor
}

/** Real site favicon when available, falling back to a crisp brand glyph or letter disc. */
internal fun MainActivity.favoriteGlyph(fav: FavoriteData): View {
    val host = Uri.parse(fav.url).host ?: ""
    val fallback = favoriteFallbackGlyph(fav, host.removePrefix("www."))
    val box = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(28))
    }
    val img = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, dpF(6))
            }
        }
        clipToOutline = true
        visibility = View.GONE
    }
    box.addView(fallback, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
    box.addView(img, FrameLayout.LayoutParams(dp(26), dp(26)).apply { gravity = Gravity.CENTER })
    val cached = if (uiReady) faviconCache.getCached(host) else null
    fun setCrispBitmap(bmp: android.graphics.Bitmap) {
        img.setImageDrawable(BitmapDrawable(resources, bmp).apply {
            isFilterBitmap = true
            setAntiAlias(true)
        })
        img.visibility = View.VISIBLE
        fallback.visibility = View.GONE
    }
    if (cached != null) {
        setCrispBitmap(cached)
    } else if (uiReady && host.isNotBlank()) {
        faviconCache.fetch(host) { bmp ->
            setCrispBitmap(bmp)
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
            setTextColor(themePalette.accentColor)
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

private fun MainActivity.emptyTile(): View {
    val palette = themePalette
    return FrameLayout(this).apply {
        contentDescription = "お気に入りを追加"
        background = rounded(ThemePaletteFactory.withAlpha(palette.textMain, TILE_SURFACE_ALPHA / 2), 15)
        addView(TextView(this@emptyTile).apply {
            text = "＋"
            textSize = 16f
            setTextColor(ThemePaletteFactory.withAlpha(palette.textMuted, 0x88))
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        })
        installPressEffect(this, PressShape.TILE)
        setOnClickListener {
            pressBurst(this, PressShape.TILE)
            promptAddFavoriteFromEmptyTile()
        }
    }
}

internal fun MainActivity.promptAddFavoriteFromEmptyTile() {
    val curUrl = state.activeDisplayUrl()?.takeIf { !isNewTabUrl(it) && it.startsWith("http") }
    val curTitle = state.activeDisplayTitle()?.takeIf { it.isNotBlank() }
    val canAddCurrent = curUrl != null && !state.isFavoriteUrl(curUrl)
    if (canAddCurrent) {
        showDarkMenuDialog(
            "お気に入りに追加",
            listOf("現在のページを追加", "URL を入力して追加")
        ) { which ->
            if (which == 0 && curUrl != null) {
                val host = Uri.parse(curUrl).host?.removePrefix("www.") ?: curUrl
                if (!state.addFavorite(curTitle ?: host, curUrl)) return@showDarkMenuDialog
                saveState()
                refreshSidebarDynamic()
                showInfoSnackbar("お気に入りに追加しました")
            } else {
                promptAddFavoriteByUrl()
            }
        }
    } else {
        promptAddFavoriteByUrl()
    }
}

private fun MainActivity.promptAddFavoriteByUrl() {
    showDarkCenterInputDialog(
        title = "お気に入りを追加",
        hintText = "https://example.com",
        positiveLabel = "追加"
    ) { raw ->
        if (raw.isEmpty()) return@showDarkCenterInputDialog
        val normalized = CommandSearch.normalizeUrl(raw)
        if (state.isFavoriteUrl(normalized)) {
            showInfoSnackbar("すでにお気に入りに登録されています")
            return@showDarkCenterInputDialog
        }
        val host = Uri.parse(normalized).host?.removePrefix("www.") ?: normalized
        state.addFavorite(host, normalized)
        saveState()
        refreshSidebarDynamic()
        showInfoSnackbar("お気に入りに追加しました")
    }
}

private fun MainActivity.stockToggleDescription(): String =
    if (stockExpanded) "ストックを閉じる" else "ストックを開く"

private fun MainActivity.toggleStockSection() {
    stockExpanded = !stockExpanded
    spaceChevronView?.animate()
        ?.rotation(if (stockExpanded) 0f else 90f)
        ?.setDuration(180)
        ?.start()
    spaceChevronView?.contentDescription = stockToggleDescription()
    if (!uiReady) return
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
        stockToggleAnimator = ValueAnimator.ofInt(0, targetH).apply {
            duration = 180
            addUpdateListener { anim ->
                val p = pinnedBox.layoutParams
                p.height = anim.animatedValue as Int
                pinnedBox.layoutParams = p
                pinnedBox.alpha = anim.animatedFraction
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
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
        stockToggleAnimator = ValueAnimator.ofInt(startH, 0).apply {
            duration = 180
            addUpdateListener { anim ->
                val p = pinnedBox.layoutParams
                p.height = anim.animatedValue as Int
                pinnedBox.layoutParams = p
                pinnedBox.alpha = 1f - anim.animatedFraction
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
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

// ---- Space header ---------------------------------------------------------

internal fun MainActivity.rebuildSpaceHeader() {
    if (!uiReady) return
    spaceHeaderBox.removeAllViews()
    spaceHeaderBox.setPadding(0, 0, 0, 0)
    spaceHeaderBox.setOnClickListener { toggleStockSection() }
    spaceHeaderBox.setOnLongClickListener {
        hapticTick(spaceHeaderBox)
        showSpacePointMenu(spaceHeaderBox)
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
        textSize = TextSize.TITLE
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        setPadding(dp(9), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    spaceHeaderBox.addView(MoreDotsIconView(this, muted).apply {
        layoutParams = LinearLayout.LayoutParams(dp(TOUCH_TARGET_DP), dp(COMPACT_TOUCH_HEIGHT_DP))
        contentDescription = "スペースメニュー"
        setOnClickListener { showSpaceActionsMenu() }
    })
    val chevron = ChevronIconView(this, muted).apply {
        rotation = if (stockExpanded) 0f else 90f
        layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        contentDescription = stockToggleDescription()
    }
    spaceChevronView = chevron
    spaceHeaderBox.addView(chevron)
}

// ---- Favicon & letter badges ----------------------------------------------

private fun MainActivity.letterBadge(url: String, sizeDp: Int = 22): TextView {
    val host = (Uri.parse(url).host ?: "?").removePrefix("www.")
    val hue = (host.hashCode() and 0xFFFFFF) % 360
    val bg = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f))
    return TextView(this).apply {
        text = host.firstOrNull()?.uppercase() ?: "?"
        textSize = TextSize.SMALL
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = rounded(bg, sizeDp / 2)
        layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
}

internal fun MainActivity.faviconDot(url: String, sizeDp: Int = 22): View {
    val badge = FaviconBadgeView(this, sizeDp = sizeDp).apply {
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
    badge.bind(url, if (uiReady) faviconCache else null)
    return badge
}
