package ai.muse.archproto

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

private val SIDEBAR_INTERPOLATOR = DecelerateInterpolator(1.6f)

private class SidebarSectionAdapter(private val section: View) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(section) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
}

/** 項目を選んだ後にサイドバーを描き直して閉じる。[delayMs] の間は押した項目を残す。 */
internal fun MainActivity.settleSelection(delayMs: Long) {
    cancelPendingSettle()
    val settle = Runnable {
        pendingSettle = null
        refreshSidebarDynamic()
        closeSidebar()
    }
    if (delayMs <= 0L || isTwoPaneActive || !sidebarOpen || !ValueAnimator.areAnimatorsEnabled()) {
        settle.run()
    } else {
        pendingSettle = settle
        sidebar.postDelayed(settle, delayMs)
    }
}

private fun MainActivity.cancelPendingSettle() {
    pendingSettle?.let { sidebar.removeCallbacks(it) }
    pendingSettle = null
}

internal fun MainActivity.openSidebar() {
    cancelPendingSettle()
    if (isTwoPaneActive) {
        sidebarOpen = true
        scrim.visibility = View.GONE
        sidebar.translationX = 0f
        refreshSidebarDynamic()
        syncSystemBarAppearance(animate = true)
        return
    }
    sidebarOpen = true
    sidebar.animate().cancel()
    scrim.animate().cancel()
    if (scrim.visibility != View.VISIBLE) {
        scrim.alpha = 0f
        scrim.visibility = View.VISIBLE
    }
    scrim.animate().alpha(1f).setDuration(220).setInterpolator(SIDEBAR_INTERPOLATOR).start()
    sidebar.animate().translationX(0f).setDuration(240).setInterpolator(SIDEBAR_INTERPOLATOR).start()
    refreshSidebarDynamic()
    syncSystemBarAppearance(animate = true)
}

internal fun MainActivity.closeSidebar() {
    cancelPendingSettle()
    hideSettingsPage()
    hideHistoryPage()
    if (isTwoPaneActive) {
        hideKeyboard()
        return
    }
    if (!sidebarOpen && scrim.visibility != View.VISIBLE) return
    sidebarOpen = false
    sidebar.animate().cancel()
    scrim.animate().cancel()
    scrim.animate().alpha(0f).setDuration(190).setInterpolator(SIDEBAR_INTERPOLATOR)
        .withEndAction {
            if (!sidebarOpen) scrim.visibility = View.GONE
        }
        .start()
    sidebar.animate().translationX(-sidebarWidth.toFloat()).setDuration(210)
        .setInterpolator(SIDEBAR_INTERPOLATOR).start()
    hideKeyboard()
    syncSystemBarAppearance(animate = true)
}

internal fun MainActivity.beginSidebarDrag() {
    if (isTwoPaneActive || sidebarOpen) return
    sidebar.animate().cancel()
    scrim.animate().cancel()
    if (sidebarDirty) {
        sidebarOpen = true
        refreshSidebarDynamic()
        sidebarOpen = false
    }
    scrim.visibility = View.VISIBLE
    scrim.alpha = 0f
    sidebar.translationX = -sidebarWidth.toFloat()
}

internal fun MainActivity.applySidebarDrag(dx: Float) {
    if (isTwoPaneActive) return
    val w = sidebarWidth.toFloat().coerceAtLeast(dpF(260))
    val clamped = dx.coerceIn(0f, w)
    val progress = (clamped / w).coerceIn(0f, 1f)
    sidebar.translationX = -w + clamped
    scrim.alpha = progress
}

internal fun MainActivity.finishSidebarDrag(dx: Float, vx: Float = 0f) {
    if (isTwoPaneActive) return
    val w = sidebarWidth.toFloat().coerceAtLeast(dpF(260))
    val threshold = minOf(w * 0.28f, dpF(GestureThresholds.PAGE_SIDEBAR_TRIGGER_DP))
    val commit = shouldCommitSwipe(dx, vx, threshold)
    if (commit) {
        openSidebar()
    } else {
        cancelSidebarDrag()
    }
}

internal fun MainActivity.cancelSidebarDrag() {
    if (isTwoPaneActive) return
    sidebarOpen = false
    sidebar.animate().cancel()
    scrim.animate().cancel()
    scrim.animate().alpha(0f).setDuration(170).setInterpolator(SIDEBAR_INTERPOLATOR)
        .withEndAction {
            if (!sidebarOpen) scrim.visibility = View.GONE
        }
        .start()
    sidebar.animate().translationX(-sidebarWidth.toFloat()).setDuration(180)
        .setInterpolator(SIDEBAR_INTERPOLATOR).start()
}

// ---- Sidebar construction ---------------------------------------------
internal fun MainActivity.buildSidebar(): LinearLayout {
    val palette = themePalette
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(palette.sidebarTop, palette.sidebarBottom)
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
            bottomMargin = dp(8)
        }
    }
    addressRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rippleRounded(palette.tileBg, 13)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    addressLockIcon = LockIconView(this, muted).apply {
        contentDescription = "HTTPS接続"
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
            leftMargin = dp(12)
        }
    }
    addressRow.addView(addressLockIcon)
    addressPillText = TextView(this).apply {
        contentDescription = MainActivity.ADDRESS_PILL_DESC
        textSize = TextSize.ITEM
        includeFontPadding = false
        setTextColor(textMain)
        setHintTextColor(muted)
        hint = "検索または URL を入力..."
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), 0, dp(4), 0)
        minHeight = dp(COMPACT_TOUCH_HEIGHT_DP)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        setOnClickListener { openCommandBarForCurrentUrl() }
    }
    addressRow.addView(addressPillText)
    addressReloadStopBtn = AddressReloadIconView(this, muted).apply {
        contentDescription = "再読み込み"
        background = rippleBorderless(10)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(COMPACT_TOUCH_HEIGHT_DP))
        setOnClickListener {
            hapticTick(this)
            if (isWebViewInitialized()) {
                if (activePageLoading) {
                    webView.stopLoading()
                    updatePageProgress(100)
                } else {
                    webView.reload()
                }
            }
            if (!isTwoPaneActive) closeSidebar()
        }
    }
    addressRow.addView(addressReloadStopBtn)
    addressSliderIcon = SliderIconView(this, palette.tileBg).apply {
        contentDescription = "サイト設定"
        background = rippleBorderless(10)
        layoutParams = LinearLayout.LayoutParams(dp(TOUCH_TARGET_DP), dp(COMPACT_TOUCH_HEIGHT_DP))
        setOnClickListener { showSettingsPage() }
    }
    addressRow.addView(addressSliderIcon)
    topBarRow.addView(addressRow)

    sidebarPinIcon = SidebarPinIconView(this, muted, initialPinned = sidebarPinnedTwoPane)
    sidebarPinBtn = FrameLayout(this).apply {
        contentDescription = "2ペイン表示を切り替え"
        background = rounded(palette.tileBg, 10)
        visibility = if (canUseTwoPane()) View.VISIBLE else View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(TOUCH_TARGET_DP), dp(COMPACT_TOUCH_HEIGHT_DP)).apply {
            leftMargin = dp(8)
        }
        addView(sidebarPinIcon, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { toggleTwoPaneSidebar() }
    }
    topBarRow.addView(sidebarPinBtn)
    bar.addView(topBarRow)
    // Swiping the pill left-to-right opens the history page (v8).
    // The detector sits on the label (which owns most of the
    // pill's surface) and on the row itself for its padding areas.
    installPillSwipe(addressPillText)
    installPillSwipe(addressRow)

    // Favorites grid (rebuilt from state)
    favBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }
    }
    // グリッドから下を同じ RecyclerView でスクロールし、タブ行の再利用を維持する。
    bar.clipChildren = false
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        layoutParams = RecyclerView.LayoutParams(-1, -2)
    }

    // Space header (rebuilt from state)
    spaceHeaderBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    // 空のストックは高さがないため、ドラッグ中だけ見出しの位置に受け皿を重ねる。
    // 行を増やさないので、下の一覧の位置はドラッグ開始の前後でずれない。
    stockDropTray = TextView(this).apply {
        text = "ここに離してストックへ"
        textSize = TextSize.LABEL
        gravity = Gravity.CENTER
        visibility = View.INVISIBLE
    }
    header.addView(FrameLayout(this).apply {
        addView(spaceHeaderBox, FrameLayout.LayoutParams(-1, -2))
        addView(stockDropTray, FrameLayout.LayoutParams(-1, -1))
    })

    // Pinned rows (rebuilt from state)
    pinnedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    header.addView(pinnedBox)

    // Divider with "Clear"
    val divider = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    sidebarDividerLine = View(this).apply {
        setBackgroundColor(palette.dividerLine)
        layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
    }
    divider.addView(sidebarDividerLine)
    sidebarClearBtn = TextView(this).apply {
        text = "すべて閉じる"
        textSize = TextSize.LABEL
        includeFontPadding = false
        setTextColor(muted)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(40)
        setPadding(dp(10), 0, 0, 0)
        compoundDrawablePadding = dp(4)
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_feather_duster, 0, 0, 0)
        compoundDrawableTintList = ColorStateList.valueOf(muted)
        setOnClickListener { clearUnpinnedTabs() }
    }
    divider.addView(sidebarClearBtn)
    header.addView(divider)

    // Desktop Arc-style "+ New Tab" row directly under the Clear divider,
    // replacing the old floating blue button.
    val newTabRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rippleBorderless(10)
        minimumHeight = dp(COMPACT_TOUCH_HEIGHT_DP)
        setPadding(dp(11), 0, dp(8), 0)
        setOnClickListener { addTab() }
    }
    sidebarNewTabPlus = TextView(this).apply {
        text = "+"
        textSize = TextSize.PAGE_TITLE
        includeFontPadding = false
        setTextColor(muted)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
    }
    newTabRow.addView(sidebarNewTabPlus)
    sidebarNewTabLabel = TextView(this).apply {
        text = "新しいタブ"
        textSize = TextSize.ITEM
        includeFontPadding = false
        setTextColor(muted)
        setPadding(dp(11), 0, 0, 0)
    }
    newTabRow.addView(sidebarNewTabLabel)
    header.addView(newTabRow)

    // Minimal desktop-Arc sidebar footer:
    // left = archive box, center = space indicators (hidden when only 1 space),
    // right = "+" to add a new space.
    val footer = FrameLayout(this).apply {
        layoutParams = RecyclerView.LayoutParams(-1, dp(COMPACT_TOUCH_HEIGHT_DP))
    }
    installSidebarHorizontalSwipe(footer, consumeDown = false)
    sidebarArchiveIcon = ArchiveBoxIconView(this, muted).apply {
        contentDescription = "履歴とアーカイブ"
        setOnClickListener { openHistoryPageAnimated() }
    }
    footer.addView(sidebarArchiveIcon, FrameLayout.LayoutParams(dp(TOUCH_TARGET_DP), -1).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    })
    spaceIndicatorBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
    }
    footer.addView(spaceIndicatorBox, FrameLayout.LayoutParams(-1, -1).apply {
        leftMargin = dp(TOUCH_TARGET_DP)
        rightMargin = dp(TOUCH_TARGET_DP)
    })
    sidebarAddSpaceBtn = TextView(this).apply {
        text = "+"
        textSize = 22f
        setTextColor(muted)
        gravity = Gravity.CENTER
        contentDescription = "スペースを追加"
        setOnClickListener { promptNewSpace() }
    }
    footer.addView(sidebarAddSpaceBtn, FrameLayout.LayoutParams(dp(TOUCH_TARGET_DP), -1).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    })
    tabRecycler = SidebarList(this, favBox, header, footer).apply {
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        layoutManager = object : LinearLayoutManager(this@buildSidebar) {
            override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
                super.onLayoutChildren(recycler, state)
                // 短い一覧では末尾の操作列を下端に寄せ、空の一覧にもドロップ先を残す。
                if (state.isPreLayout || state.itemCount == 0) return
                val last = findViewByPosition(state.itemCount - 1) ?: return
                if (last.bottom < height) last.offsetTopAndBottom(height - last.bottom)
            }
        }
        overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false
        clipToPadding = false
        // 行の横の動きは切らずに、上下の見出しや下部のアイコンへのはみ出しだけを切る。
        addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.clipBounds = Rect(-v.width, 0, v.width * 2, v.height)
        }
    }
    bar.addView(tabRecycler)
    tabAdapter = TabListAdapter(this)
    // Attach the same Axis-A horizontal swipe to empty areas inside
    // the list, divider, new-tab row, and footer so swiping any empty
    // space on the sidebar drives [History <-> Spaces <-> Close].
    installSidebarHorizontalSwipe(tabRecycler, consumeDown = false)
    installSidebarHorizontalSwipe(divider, consumeDown = false)
    installSidebarHorizontalSwipe(newTabRow, consumeDown = false)

    tabRecycler.adapter = ConcatAdapter(
        SidebarSectionAdapter(favBox),
        SidebarSectionAdapter(header),
        tabAdapter,
        SidebarSectionAdapter(footer)
    )
    return bar
}

internal val MainActivity.themePalette: ThemePalette
    get() = if (isStateInitialized()) {
        ThemePaletteFactory.fromSpaceColor(space.color, light = isLightThemeActive())
    } else {
        ThemePaletteFactory.fromSpaceColor(ThemePaletteFactory.DEFAULT_SPACE_COLOR, light = !isSystemDarkMode())
    }

internal fun MainActivity.applySpaceThemeBackground() {
    val palette = themePalette
    if (uiReady) {
        sidebar.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.sidebarTop, palette.sidebarBottom)
        )
        scrim.setBackgroundColor(palette.scrimColor)
        addressRow.background = rippleRounded(palette.tileBg, 13)
        addressLockIcon.tintColor = palette.textMuted
        addressPillText.setTextColor(palette.textMain)
        addressPillText.setHintTextColor(palette.textMuted)
        addressReloadStopBtn.tintColor = palette.textMuted
        addressSliderIcon.knobColor = palette.tileBg
        addressSliderIcon.lineColor = ThemePaletteFactory.withAlpha(palette.textMuted, 0xC8)
        sidebarDividerLine.setBackgroundColor(palette.dividerLine)
        sidebarClearBtn.setTextColor(palette.textMuted)
        sidebarClearBtn.compoundDrawableTintList = ColorStateList.valueOf(palette.textMuted)
        sidebarNewTabPlus.setTextColor(palette.textMuted)
        sidebarNewTabLabel.setTextColor(palette.textMuted)
        sidebarArchiveIcon.tintColor = palette.textMuted
        sidebarAddSpaceBtn.setTextColor(palette.textMuted)
        pageProgressBar.setBackgroundColor(palette.progressBarColor)
        pageStopPill.setTextColor(palette.textMain)
        pageStopPill.background = rippleRounded(
            ThemePaletteFactory.withAlpha(palette.sheetBg, 0xE6),
            14,
            palette.sheetBorder,
            1
        )
        root.setBackgroundColor(palette.sidebarBottom)
        webContainer.setBackgroundColor(Color.TRANSPARENT)
        (pullRefreshIcon as? IOSRefreshSpinnerView)?.updateColors(palette.textMuted, palette.accentColor)
        val active = isTwoPaneActive
        sidebarPinBtn.background = if (active) {
            rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x33), 10, palette.accentColor, 1)
        } else {
            rounded(palette.tileBg, 10)
        }
        sidebarPinIcon.pinned = active
        sidebarPinIcon.tintColor = if (active) palette.accentColor else palette.textMuted
    }
    overlayPanels.forEach { it.applyTheme(palette) }
    syncSystemBarAppearance(animate = false)
}

internal fun MainActivity.rebuildSpaceIndicators() {
    if (!uiReady) return
    spaceIndicatorBox.removeAllViews()
    if (state.spaces.size <= 1) {
        spaceIndicatorBox.visibility = View.GONE
        return
    }
    spaceIndicatorBox.visibility = View.VISIBLE
    val curId = state.currentSpaceId
    val curIdx = state.spaces.indexOfFirst { it.id == curId }.coerceAtLeast(0)
    val palette = themePalette
    val available = sidebarWidth - sidebar.paddingLeft - sidebar.paddingRight - dp(TOUCH_TARGET_DP) * 2
    val indicatorWidth = minOf(dp(TOUCH_TARGET_DP), available / state.spaces.size)
    state.spaces.forEachIndexed { idx, sp ->
        val active = sp.id == curId
        val pill = View(this).apply {
            background = rounded(
                if (active) ThemePaletteFactory.withAlpha(palette.textMain, 0xDC)
                else ThemePaletteFactory.withAlpha(palette.textMuted, 0x55),
                4
            )
        }
        // 見た目の点は小さいまま、周囲も押せるようにする。数が増えたら均等に縮めて収める。
        val target = FrameLayout(this).apply {
            contentDescription = sp.name
            isSelected = active
            addView(pill, FrameLayout.LayoutParams(if (active) dp(22) else dp(7), dp(7), Gravity.CENTER))
            setOnClickListener {
                if (sp.id != state.currentSpaceId) {
                    val dir = if (idx > curIdx) 1 else -1
                    switchSpaceAnimated(sp, dir)
                }
            }
        }
        spaceIndicatorBox.addView(target, LinearLayout.LayoutParams(indicatorWidth, -1))
    }
}

internal fun MainActivity.switchSpaceAnimated(target: SpaceData, direction: Int) {
    if (target.id == state.currentSpaceId) return
    hapticTick(sidebar)
    val w = (if (uiReady && tabRecycler.width > 0) {
        tabRecycler.width
    } else sidebarWidth).toFloat().coerceAtLeast(dpF(240))
    val outX = if (direction >= 0) -w * 0.35f else w * 0.35f
    val inX = if (direction >= 0) w * 0.35f else -w * 0.35f
    tabRecycler.animateSpace(outX, 0f, 120) {
        state.selectSpace(target)?.let { nextTab ->
            showTabWebView(nextTab, quietInitialLoad = true)
            saveState()
            refreshSidebarDynamic()
        }
        tabRecycler.slideTo(inX, 0f)
        tabRecycler.animateSpace(0f, 1f, 170)
    }
}

private fun MainActivity.openHistoryPageAnimated() {
    if (uiReady) historyController.openAnimated()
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
    if (displayUrl != null) {
        val display = if (isNewTabUrl(displayUrl)) "" else (Uri.parse(displayUrl).host ?: displayUrl)
        addressPillText.text = display
        addressLockIcon.visibility = if (displayUrl.startsWith("https://")) View.VISIBLE else View.GONE
    } else {
        addressPillText.text = ""
        addressLockIcon.visibility = View.GONE
    }
    rebuildFavorites()
    rebuildSpaceHeader()
    rebuildPinned()
    rebuildTabList()
    rebuildSpaceIndicators()
}

internal fun MainActivity.openCommandBarForCurrentUrl() {
    val curUrl = state.activeDisplayUrl()?.takeIf { !isNewTabUrl(it) && it.isNotBlank() } ?: ""
    if (!isTwoPaneActive && sidebarOpen) closeSidebar()
    showCommandBar(autoFocus = true, initialText = curUrl, selectAll = true)
}
