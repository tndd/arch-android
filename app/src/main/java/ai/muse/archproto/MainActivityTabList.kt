package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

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
    blendColors(color, Color.WHITE, 0.35f)

internal fun MainActivity.folderPillBackground(color: Int): GradientDrawable =
    rounded(
        ThemePaletteFactory.withAlpha(color, 0x33),
        9,
        ThemePaletteFactory.withAlpha(color, 0x52),
        1
    )

internal fun MainActivity.folderBarColor(color: Int): Int =
    ThemePaletteFactory.withAlpha(color, 0xA8)

private fun MainActivity.folderAddTabButton(color: Int, onClick: () -> Unit): FrameLayout =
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
        background = if (isActive) rounded(tileSel, 10) else null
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

    val isFav = state.favorites.any { it.url == tab.url }
    val wrap = buildSwipeRowWrap(
        layoutParams = LinearLayout.LayoutParams(-1, tabRowH),
        isPinned = tab.pinned,
        isFav = isFav,
        face = row,
        onArchive = { archiveTab(tab) },
        onRename = {
            closeSwipeRow(row)
            promptRenameTab(tab)
        },
        onPin = { togglePin(tab) },
        onFav = { toggleFavorite(tab) },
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
    fun makeTabItem(tab: TabData, indent: Int, folderColor: Int? = null, isLastInFolder: Boolean = false): TabListItem.TabItem {
        val host = Uri.parse(tab.url).host ?: ""
        val hasCached = isFaviconCacheInitialized() && faviconCache.getCached(host) != null
        return TabListItem.TabItem(
            tab = tab,
            indent = indent,
            folderColor = folderColor,
            isLastInFolder = isLastInFolder,
            displayTitle = tab.displayTitle,
            url = tab.url,
            isActive = activeId == tab.id,
            isFav = !tab.incognito && state.favorites.any { it.url == tab.url },
            hasCachedFavicon = !tab.incognito && hasCached,
            incognito = tab.incognito
        )
    }
    for (folder in sp.folders.filter { !it.pinned }) {
        val children = sp.tabs.filter { !it.pinned && it.folderId == folder.id }
        items += TabListItem.FolderItem(
            folder = folder,
            name = folder.name,
            expanded = folder.expanded,
            color = folder.color,
            childCount = children.size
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

// ---- Tab list on RecyclerView (v10) --------------------------------------
// The list used to be hand-stacked Views with a fully custom touch
// and drag implementation. It now rides on RecyclerView +
// ItemTouchHelper, which is where the drag's make-room animation
// and edge auto-scroll come from — the two things the custom code
// could not do well. The division of labour:
// - ItemTouchHelper owns the drag itself, started by its own
//   standard long-press handling (v11; the row-side timer that
//   used to arm it lost its race against the list's scrolling —
//   see installTabRowTouch). Swipe directions are disabled in
//   the helper: the button-reveal swipe (right = stock / grid,
//   left = archive) does not map onto ItemTouchHelper's dismiss
//   model, so the rows keep a slim custom horizontal handler for
//   that, as before.
// - Dropping a dragged row on the grid registers a tile, and on
//   the shelf stocks the tab: the verdicts are hit-tested from
//   the finger during the helper's draw passes, latched at
//   finger-release, and carried out in clearView.
// - What the user SEES being carried is not the row but a
//   MorphGhost (v16): at selection the row goes invisible and
//   the ghost — anchored to the finger's raw coordinates, and
//   morphing toward the tile shape near the grid — travels in
//   its place. The helper's swap bookkeeping is untouched.
// The shelf rows above the list keep the previous custom
// implementation (tabRow / installRowSwipe); they are few, fixed
// in place, and were not the rough part.

internal sealed class TabListItem {
    data class FolderItem(
        val folder: FolderData,
        val name: String,
        val expanded: Boolean,
        val color: Int,
        val childCount: Int
    ) : TabListItem()

    data class TabItem(
        val tab: TabData,
        val indent: Int,
        val folderColor: Int? = null,
        val isLastInFolder: Boolean = false,
        val displayTitle: String = tab.displayTitle,
        val url: String = tab.url,
        val isActive: Boolean = false,
        val isFav: Boolean = false,
        val hasCachedFavicon: Boolean = false,
        val incognito: Boolean = false
    ) : TabListItem()
}

internal class TabListAdapter(private val activity: MainActivity) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var items: MutableList<TabListItem> = mutableListOf()

    fun submit(newItems: MutableList<TabListItem>) {
        val oldItems = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size
            override fun getNewListSize(): Int = newItems.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldItems[oldItemPosition]
                val nw = newItems[newItemPosition]
                return when {
                    old is TabListItem.FolderItem && nw is TabListItem.FolderItem -> old.folder.id == nw.folder.id
                    old is TabListItem.TabItem && nw is TabListItem.TabItem -> old.tab.id == nw.tab.id
                    else -> false
                }
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldItems[oldItemPosition]
                val nw = newItems[newItemPosition]
                return when {
                    old is TabListItem.FolderItem && nw is TabListItem.FolderItem ->
                        old.name == nw.name &&
                            old.expanded == nw.expanded &&
                            old.color == nw.color &&
                            old.childCount == nw.childCount
                    old is TabListItem.TabItem && nw is TabListItem.TabItem ->
                        old.indent == nw.indent &&
                            old.folderColor == nw.folderColor &&
                            old.isLastInFolder == nw.isLastInFolder &&
                            old.displayTitle == nw.displayTitle &&
                            old.url == nw.url &&
                            old.isActive == nw.isActive &&
                            old.isFav == nw.isFav &&
                            old.hasCachedFavicon == nw.hasCachedFavicon &&
                            old.incognito == nw.incognito
                    else -> false
                }
            }
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    fun moveItem(from: Int, to: Int) {
        val item = items.removeAt(from)
        items.add(to, item)
        notifyItemMoved(from, to)
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is TabListItem.FolderItem -> 0
        is TabListItem.TabItem -> 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        when (viewType) {
            0 -> {
                val row = activity.createFolderRowView()
                FolderRowHolder(activity, row).also { row.tag = it }
            }
            else -> {
                val wrap = activity.createTabRowView()
                TabRowHolder(activity, wrap).also { wrap.tag = it }
            }
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is TabListItem.FolderItem -> (holder as FolderRowHolder).bind(item.folder)
            is TabListItem.TabItem -> (holder as TabRowHolder).bind(item)
        }
    }
}

internal class FolderRowHolder(private val activity: MainActivity, val row: LinearLayout) :
    RecyclerView.ViewHolder(row) {
    val pillWrap: FrameLayout = row.getChildAt(0) as FrameLayout
    val pill: LinearLayout = pillWrap.getChildAt(0) as LinearLayout
    val triangle: GroupTriangleIconView = pill.getChildAt(0) as GroupTriangleIconView
    val nameText: TextView = pill.getChildAt(1) as TextView
    val addBtn: FrameLayout = row.getChildAt(1) as FrameLayout
    val addIcon: PlusIconView = addBtn.getChildAt(0) as PlusIconView
    val countText: TextView = row.getChildAt(2) as TextView
    var folder: FolderData? = null

    fun bind(f: FolderData) {
        folder = f
        val fg = activity.folderPillTextColor(f.color)
        pill.background = activity.folderPillBackground(f.color)
        triangle.expanded = f.expanded
        triangle.tintColor = fg
        nameText.text = f.name
        nameText.setTextColor(fg)
        addIcon.tintColor = fg
        countText.text =
            activity.space.tabs.count { !it.pinned && it.folderId == f.id }.toString()
        countText.setTextColor(fg)
    }
}

internal fun MainActivity.createFolderRowView(): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, dp(4), 0)
        layoutParams = RecyclerView.LayoutParams(-1, tabRowH)
    }
    val pillWrap = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
            rightMargin = dp(6)
        }
    }
    val pill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = folderPillBackground(DEFAULT_FOLDER_COLOR)
        setPadding(dp(14), 0, dp(17), 0)
        layoutParams = FrameLayout.LayoutParams(-2, dp(38), Gravity.START or Gravity.CENTER_VERTICAL)
    }
    pill.addView(GroupTriangleIconView(this, folderPillTextColor(DEFAULT_FOLDER_COLOR)).apply {
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
    })
    pill.addView(TextView(this).apply {
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(folderPillTextColor(DEFAULT_FOLDER_COLOR))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(7), 0, 0, 0)
    })
    pillWrap.addView(pill)
    row.addView(pillWrap)
    row.addView(folderAddTabButton(DEFAULT_FOLDER_COLOR) {
        val f = (row.tag as? FolderRowHolder)?.folder ?: return@folderAddTabButton
        addTab(f.id)
    })
    row.addView(TextView(this).apply {
        textSize = 14.5f
        setTextColor(folderPillTextColor(DEFAULT_FOLDER_COLOR))
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
    })
    row.setOnClickListener {
        val f = (row.tag as? FolderRowHolder)?.folder ?: return@setOnClickListener
        openSwipeView = null
        f.expanded = !f.expanded
        saveState()
        rebuildTabList()
    }
    row.setOnLongClickListener {
        val f = (row.tag as? FolderRowHolder)?.folder ?: return@setOnLongClickListener false
        showFolderMenu(f)
        true
    }
    installFolderDrag(
        row,
        resolveFolder = { (row.tag as? FolderRowHolder)?.folder },
        claimParentOnDown = true
    )
    return row
}

internal class TabRowHolder(private val activity: MainActivity, val wrap: FrameLayout) :
    RecyclerView.ViewHolder(wrap) {
    val swipeArea: FrameLayout = wrap.getChildAt(0) as FrameLayout
    val face: LinearLayout = swipeArea.getChildAt(2) as LinearLayout
    val faviconWrap: FrameLayout = face.getChildAt(0) as FrameLayout
    val faviconFallback: TextView = faviconWrap.getChildAt(0) as TextView
    val faviconImg: ImageView = faviconWrap.getChildAt(1) as ImageView
    val incognitoIcon: IncognitoIconView = faviconWrap.getChildAt(2) as IncognitoIconView
    val titleText: TextView = face.getChildAt(1) as TextView
    val favIcon: Grid2x2IconView =
        ((swipeArea.getChildAt(1) as LinearLayout).getChildAt(1) as FrameLayout)
            .getChildAt(0) as Grid2x2IconView
    val folderBar: View = wrap.getChildAt(1)
    var tab: TabData? = null
    var item: TabListItem.TabItem? = null
    private var boundHost: String = ""

    private fun bindFavicon(url: String) {
        val rawHost = Uri.parse(url).host ?: ""
        val normHost = rawHost.removePrefix("www.")
        boundHost = rawHost
        val hue = ((normHost.ifEmpty { "?" }).hashCode() and 0xFFFFFF) % 360
        val bg = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f))
        faviconFallback.text = normHost.firstOrNull()?.uppercase() ?: "?"
        faviconFallback.background = activity.rounded(bg, 11)

        val cached = if (activity.isFaviconCacheInitialized()) activity.faviconCache.getCached(rawHost) else null
        if (cached != null) {
            faviconImg.setImageBitmap(cached)
            faviconImg.visibility = View.VISIBLE
            faviconFallback.visibility = View.GONE
        } else {
            faviconImg.setImageBitmap(null)
            faviconImg.visibility = View.GONE
            faviconFallback.visibility = View.VISIBLE
            if (activity.isFaviconCacheInitialized() && rawHost.isNotBlank()) {
                activity.faviconCache.fetch(rawHost) { bmp ->
                    if (boundHost == rawHost) {
                        faviconImg.setImageBitmap(bmp)
                        faviconImg.visibility = View.VISIBLE
                        faviconFallback.visibility = View.GONE
                    }
                }
            }
        }
    }

    fun bind(it: TabListItem.TabItem) {
        val t = it.tab
        val indent = it.indent
        tab = t
        item = it
        // A recycled row starts closed and unswiped, whatever the
        // previous occupant was doing.
        if (activity.openSwipeView === face) activity.openSwipeView = null
        face.translationX = 0f
        val isActive = activity.state.activeFavoriteTabId == -1L && activity.space.activeTab()?.id == t.id
        val incBg = Color.argb(if (isActive) 0x88 else 0x42, 0x6E, 0x4B, 0x9E)
        val incBorder = Color.argb(if (isActive) 0xD0 else 0x70, 0xB8, 0x94, 0xF5)
        face.background = when {
            t.incognito -> activity.rounded(incBg, 10, incBorder, 1)
            isActive -> activity.rounded(activity.tileSel, 10)
            else -> null
        }
        activity.setRowSwipeLayersVisible(face, false)
        val barColor = it.folderColor
        val swipeLp = swipeArea.layoutParams as FrameLayout.LayoutParams
        val targetLeftMargin = if (barColor != null) activity.dp(16) else 0
        if (swipeLp.leftMargin != targetLeftMargin) {
            swipeLp.leftMargin = targetLeftMargin
            swipeArea.layoutParams = swipeLp
        }
        face.setPadding(if (barColor != null) activity.dp(10) else activity.dp(12 + indent * 14), 0, activity.dp(8), 0)
        titleText.text = t.displayTitle
        titleText.setTextColor(
            when {
                t.incognito && isActive -> Color.rgb(0xF3, 0xE8, 0xFF)
                t.incognito -> Color.rgb(0xC9, 0xB6, 0xE8)
                isActive -> activity.textMain
                else -> activity.muted
            }
        )
        if (t.incognito) {
            faviconImg.setImageBitmap(null)
            faviconImg.visibility = View.GONE
            faviconFallback.visibility = View.GONE
            incognitoIcon.visibility = View.VISIBLE
        } else {
            incognitoIcon.visibility = View.GONE
            bindFavicon(t.url)
        }
        favIcon.filled = activity.state.favorites.any { it.url == t.url }
        if (barColor != null) {
            val barCol = activity.folderBarColor(barColor)
            folderBar.visibility = View.VISIBLE
            folderBar.background = if (it.isLastInFolder) {
                activity.roundedSide(barCol, 0, 0, 2, 2)
            } else {
                GradientDrawable().apply { setColor(barCol) }
            }
            val lp = folderBar.layoutParams as FrameLayout.LayoutParams
            val targetH = if (it.isLastInFolder) activity.tabRowH - activity.dp(4) else activity.tabRowH
            if (lp.height != targetH) {
                lp.height = targetH
                folderBar.layoutParams = lp
            }
        } else {
            folderBar.visibility = View.GONE
        }
    }
}

/** Build one list row's structure (the unpinned variant of
 *  tabRow: archive layer, pin/favorite layer, face). All actions
 *  delegate to the holder currently bound to the row, reached
 *  through the wrap's tag, so recycling needs no rewiring. */
internal fun MainActivity.createTabRowView(): FrameLayout {
    lateinit var wrap: FrameLayout
    fun holder(): TabRowHolder? = wrap.tag as? TabRowHolder

    val face = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        translationX = 0f
        setOnClickListener { v ->
            if (v.translationX != 0f) closeSwipeRow(v)
            else holder()?.tab?.let { selectTab(it) }
        }
    }
    // Reusable favicon slot (letter badge + bitmap ImageView) — avoids recreating views on bind.
    val favWrap = FrameLayout(this).apply {
        background = rounded(Color.argb(0x14, 0xFF, 0xFF, 0xFF), 6)
        layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
    }
    favWrap.addView(TextView(this).apply {
        textSize = 12f
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
    }, FrameLayout.LayoutParams(-1, -1))
    val favInset = dp(1)
    favWrap.addView(ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, dpF(4))
            }
        }
        clipToOutline = true
        visibility = View.GONE
    }, FrameLayout.LayoutParams(-1, -1).apply {
        setMargins(favInset, favInset, favInset, favInset)
    })
    favWrap.addView(IncognitoIconView(this, Color.rgb(0xD8, 0xB4, 0xFE)).apply {
        visibility = View.GONE
    }, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
    face.addView(favWrap)
    face.addView(TextView(this).apply {
        textSize = 15.5f
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(12), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    face.addView(TextView(this).apply {
        text = "✕"
        textSize = 13f
        setTextColor(muted)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        setOnClickListener { holder()?.tab?.let { closeTab(it) } }
    })

    wrap = buildSwipeRowWrap(
        layoutParams = RecyclerView.LayoutParams(-1, tabRowH),
        isPinned = false,
        isFav = false,
        face = face,
        onArchive = { holder()?.tab?.let { archiveTab(it) } },
        onRename = {
            val h = holder() ?: return@buildSwipeRowWrap
            val t = h.tab ?: return@buildSwipeRowWrap
            closeSwipeRow(h.face)
            promptRenameTab(t)
        },
        onPin = { holder()?.tab?.let { togglePin(it) } },
        onFav = { holder()?.tab?.let { toggleFavorite(it) } },
        resolveTab = { holder()?.tab },
        claimParentOnDown = true
    )
    // Left-edge colored vertical bar shown when this tab is inside an expanded folder.
    wrap.addView(View(this).apply {
        tag = MainActivity.FOLDER_BAR_TAG
        visibility = View.GONE
    }, FrameLayout.LayoutParams(dp(3), tabRowH).apply {
        gravity = Gravity.START or Gravity.TOP
        leftMargin = dp(8)
    })
    return wrap
}
