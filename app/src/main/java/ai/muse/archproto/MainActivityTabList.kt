package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

// Flat mid-gradient tone for a swipe row's face. The sidebar behind
// is a subtle vertical gradient; an opaque flat face is what keeps
// the action buttons underneath hidden while the row is closed.
internal fun MainActivity.roundedSide(color: Int, tl: Int, tr: Int, br: Int, bl: Int): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadii = floatArrayOf(
            dpF(tl), dpF(tl),
            dpF(tr), dpF(tr),
            dpF(br), dpF(br),
            dpF(bl), dpF(bl)
        )
    }


// The one and only height of a swipe row. EVERY layer of the row —
// the wrap, the face, the action layer, each action button, the
// delete zone — takes this exact value as its LayoutParams height.
// v5 instead gave the under-layers MATCH_PARENT heights inside a
// wrap-content FrameLayout sitting under a ScrollView, and the
// action layer was stretched to the sidebar's full remaining
// height (the giant columns in the user's screenshot). With a
// single literal height everywhere there is nothing left for a
// parent's measurement pass to stretch, so the buttons' height
// equals the row's height by construction.

/**
 * A tab row with swipe actions (v5; left side changed in v8):
 * - swipe right: the row slides aside and two buttons are revealed
 *   underneath (pin toggle, favorite toggle — same actions as the
 *   long-press menu). Swipe back, tap elsewhere, or use a button
 *   to close it.
 * - swipe left: the row slides aside and two buttons are revealed
 *   underneath (archive on the left, rename on the right).
 *   Archiving closes the tab but keeps a record on the history
 *   page, from which it can be reopened as a tab. Closing for
 *   real is the ✕ button's job; the two never mix.
 * Only horizontal-dominant drags are treated as swipes, so the
 * list's vertical scrolling is untouched. Applies to the tab list,
 * folder children, and the pinned/stocked rows.
 * Every layer is exactly tabRowH tall (v6; see tabRowH) and a row
 * is always built closed, translationX = 0.
 */
internal fun MainActivity.folderPillTextColor(color: Int): Int =
    if (themePalette.isLight) blendColors(color, Color.rgb(0x16, 0x1A, 0x2E), 0.45f)
    else blendColors(color, Color.WHITE, 0.35f)

internal fun MainActivity.folderPillBackground(color: Int): GradientDrawable =
    rounded(
        ThemePaletteFactory.withAlpha(color, 0x33),
        9,
        ThemePaletteFactory.withAlpha(color, 0x52),
        1
    )

internal fun MainActivity.folderBarColor(color: Int): Int =
    ThemePaletteFactory.withAlpha(color, 0xA8)

internal fun MainActivity.folderAddTabButton(color: Int, onClick: () -> Unit): FrameLayout =
    FrameLayout(this).apply {
        contentDescription = "このフォルダに新しいタブ"
        layoutParams = LinearLayout.LayoutParams(dp(32), dp(38)).apply {
            rightMargin = dp(10)
        }
        addView(
            PlusIconView(this@folderAddTabButton, folderPillTextColor(color)),
            FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
        )
        setOnClickListener { onClick() }
    }

/** Edge-style rounded colored pill header for a folder/group. */
internal fun MainActivity.buildFolderPillFace(
    folder: FolderData,
    showCount: Boolean = true,
    onAddTab: (() -> Unit)? = null
): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, dp(4), 0)
    }
    val fg = folderPillTextColor(folder.color)
    val pillWrap = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
            rightMargin = dp(6)
        }
    }
    val pill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = folderPillBackground(folder.color)
        setPadding(dp(14), 0, dp(17), 0)
        layoutParams = FrameLayout.LayoutParams(-2, dp(38), Gravity.START or Gravity.CENTER_VERTICAL)
    }
    pill.addView(GroupTriangleIconView(this, fg).apply {
        expanded = folder.expanded
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
    })
    pill.addView(TextView(this).apply {
        text = folder.name
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(fg)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(7), 0, 0, 0)
    })
    pillWrap.addView(pill)
    row.addView(pillWrap)
    row.addView(folderAddTabButton(folder.color) { onAddTab?.invoke() })
    if (showCount) {
        row.addView(TextView(this).apply {
            text = space.tabs.count { it.folderId == folder.id && it.pinned == folder.pinned }.toString()
            textSize = 14.5f
            setTextColor(fg)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        })
    }
    return row
}

/** Creates an interactive folder header row usable inside Stock (pinnedBox). */
private fun MainActivity.createPinnedFolderRowView(folder: FolderData): LinearLayout {
    val row = buildFolderPillFace(
        folder,
        showCount = true,
        onAddTab = { addTab(folder.id) }
    ).apply {
        layoutParams = LinearLayout.LayoutParams(-1, tabRowH)
        tag = folder
    }
    row.setOnClickListener {
        folder.expanded = !folder.expanded
        saveState()
        refreshSidebarDynamic()
    }
    row.setOnLongClickListener {
        showFolderMenu(folder)
        true
    }
    installFolderDrag(row, resolveFolder = { folder }, claimParentOnDown = false)
    return row
}

private fun MainActivity.tabRow(
    tab: TabData,
    indent: Int = 0,
    folderColor: Int? = null,
    isLastInFolder: Boolean = false
): View {
    val isActive = state.activeFavoriteTabId == -1L && space.activeTab()?.id == tab.id
    val inFolder = folderColor != null
    val drifted = tab.hasDriftedFromPinnedUrl()
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(if (inFolder) dp(10) else dp(12 + indent * 14), 0, dp(8), 0)
        background = if (isActive) rippleRounded(themePalette.tileSelectedBg, 10) else null
        tag = tab
        translationX = 0f
        setOnClickListener { v ->
            if (v.translationX != 0f) closeSwipeRow(v) else selectTab(tab)
        }
    }
    row.addView(faviconDot(tab.url))
    if (drifted) {
        val labelBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        labelBox.addView(TextView(this).apply {
            text = tab.originTitle
            textSize = 15.5f
            setTextColor(if (isActive) textMain else muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(100)
        })
        labelBox.addView(TextView(this).apply {
            text = " / "
            textSize = 14.5f
            setTextColor(ThemePaletteFactory.withAlpha(muted, 0xCC))
            maxLines = 1
        })
        labelBox.addView(TextView(this).apply {
            text = tab.title.ifBlank { tab.url }
            textSize = 15.5f
            setTextColor(if (isActive) textMain else muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(labelBox)
    } else {
        row.addView(TextView(this).apply {
            text = tab.displayTitle
            textSize = 15.5f
            setTextColor(if (isActive) textMain else muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
    }
    if (uiReady && webViewManager.isTabLoading(tab.id)) {
        row.addView(View(this).apply {
            contentDescription = "読み込み中"
            background = rounded(themePalette.accentColor, 4)
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                rightMargin = dp(6)
            }
        })
    }
    if (uiReady && webViewManager.pipMedia.isTabPlayingMedia(tab.id)) {
        row.addView(FrameLayout(this).apply {
            contentDescription = "再生を一時停止"
            background = rippleBorderless(14)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                rightMargin = dp(2)
            }
            addView(
                SpeakerIconView(this@tabRow, themePalette.accentColor),
                FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER)
            )
            setOnClickListener {
                hapticTick(this)
                webViewManager.pipMedia.toggleMediaForTab(tab.id)
            }
        })
    }
    if (drifted) {
        row.addView(TextView(this).apply {
            text = "−"
            contentDescription = "登録ページに戻す"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isActive) textMain else muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { resetStockTabToHome(tab) }
        })
    } else {
        row.addView(TextView(this).apply {
            text = "✕"
            contentDescription = "タブを閉じる"
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { closeTab(tab) }
        })
    }

    val isFav = state.isFavoriteUrl(tab.url)
    lateinit var wrap: FrameLayout
    wrap = buildSwipeRowWrap(
        layoutParams = LinearLayout.LayoutParams(-1, tabRowH),
        isPinned = tab.pinned,
        isFav = isFav,
        face = row,
        onArchive = { archiveTab(tab) },
        onRename = {
            closeSwipeRow(row)
            promptRenameTab(tab)
        },
        onPin = { togglePin(tab, wrap) },
        onFav = { toggleFavorite(tab, wrap) },
        resolveTab = { tab },
        claimParentOnDown = false
    )
    wrap.tag = tab
    if (folderColor != null) {
        // Shift the entire swipe container right so the active highlight,
        // swipe buttons, and sliding face never collide with the folder bar.
        val swipeArea = wrap.getChildAt(0)
        (swipeArea.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.leftMargin = dp(16)
            swipeArea.layoutParams = lp
        }
        val barCol = folderBarColor(folderColor)
        val bar = View(this).apply {
            tag = MainActivity.FOLDER_BAR_TAG
            background = if (isLastInFolder) roundedSide(barCol, 0, 0, 2, 2) else GradientDrawable().apply { setColor(barCol) }
        }
        val barLp = FrameLayout.LayoutParams(dp(3), if (isLastInFolder) tabRowH - dp(4) else tabRowH).apply {
            gravity = Gravity.START or Gravity.TOP
            leftMargin = dp(8)
        }
        wrap.addView(bar, barLp)
    }
    return wrap
}

internal fun MainActivity.rebuildPinned() {
    if (!uiReady) return
    stockToggleAnimator?.cancel()
    stockToggleAnimator = null
    pinnedBox.layoutParams?.let { lp ->
        if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            pinnedBox.layoutParams = lp
        }
    }
    pinnedBox.alpha = 1f
    pinnedBox.removeAllViews()
    val sp = space
    sp.folders.filter { it.pinned }.forEach { folder ->
        pinnedBox.addView(createPinnedFolderRowView(folder))
        if (folder.expanded) {
            val children = sp.tabs.filter { it.pinned && it.folderId == folder.id }
            children.forEachIndexed { idx, tab ->
                pinnedBox.addView(
                    tabRow(
                        tab,
                        indent = 1,
                        folderColor = folder.color,
                        isLastInFolder = idx == children.lastIndex
                    )
                )
            }
        }
    }
    sp.tabs.filter { it.pinned && it.folderId == null }
        .forEach { pinnedBox.addView(tabRow(it)) }
    pinnedBox.visibility = if (stockExpanded) View.VISIBLE else View.GONE
}

/** [tabId] の行だけが変わったときの更新。操作中の行を作り直さないよう、必要なら後回しにする。 */
internal fun MainActivity.refreshTabRow(tabId: Long) {
    when {
        !uiReady -> Unit
        !sidebarOpen -> sidebarDirty = true
        sidebarInteractionBusy -> sidebarRefreshDeferred = true
        openSwipeView != null -> sidebarDirty = true
        else -> space.tabs.firstOrNull { it.id == tabId }?.let { if (it.pinned) rebuildPinned() else rebuildTabList() }
    }
}

/** The tab list's data is the adapter's flattened item list
 *  (v10): folder headers with their visible children, then the
 *  unfiled tabs, then the create-folder footer. Rebuilding means
 *  re-deriving that list from state and handing it over. */
internal fun MainActivity.rebuildTabList() {
    if (!uiReady) return
    tabAdapter.submit(buildTabListItems())
}

private fun MainActivity.buildTabListItems(): MutableList<TabListItem> {
    val items = mutableListOf<TabListItem>()
    val sp = space
    val activeId = if (state.activeFavoriteTabId == -1L) sp.activeTab()?.id else null
    val lightTheme = isLightThemeActive()
    fun makeTabItem(tab: TabData, indent: Int, folderColor: Int? = null, isLastInFolder: Boolean = false): TabListItem.TabItem {
        val host = Uri.parse(tab.url).host ?: ""
        val favVer = if (uiReady) faviconCache.getVersion(host) else 0
        return TabListItem.TabItem(
            tab = tab,
            indent = indent,
            folderColor = folderColor,
            isLastInFolder = isLastInFolder,
            displayTitle = tab.displayTitle,
            url = tab.url,
            isActive = activeId == tab.id,
            isFav = state.isFavoriteUrl(tab.url),
            isLoading = uiReady && webViewManager.isTabLoading(tab.id),
            isPlayingMedia = uiReady && webViewManager.pipMedia.isTabPlayingMedia(tab.id),
            faviconVersion = favVer,
            themeSpaceColor = sp.color,
            isLightTheme = lightTheme
        )
    }
    for (folder in sp.folders.filter { !it.pinned }) {
        val children = sp.tabs.filter { !it.pinned && it.folderId == folder.id }
        items += TabListItem.FolderItem(
            folder = folder,
            name = folder.name,
            expanded = folder.expanded,
            color = folder.color,
            childCount = children.size,
            isLightTheme = lightTheme
        )
        if (folder.expanded) {
            children.forEachIndexed { idx, tab ->
                items += makeTabItem(
                    tab,
                    indent = 1,
                    folderColor = folder.color,
                    isLastInFolder = idx == children.lastIndex
                )
            }
        }
    }
    sp.tabs.filter { !it.pinned && it.folderId == null }
        .forEach { items += makeTabItem(it, indent = 0) }
    return items
}
