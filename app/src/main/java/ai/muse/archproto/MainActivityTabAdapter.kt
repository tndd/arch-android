package ai.muse.archproto

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

// ---- RecyclerView adapter & holders for flow/folder tab list ---------------

internal sealed class TabListItem {
    data class FolderItem(
        val folder: FolderData,
        val name: String,
        val expanded: Boolean,
        val color: Int,
        val childCount: Int,
        val isLightTheme: Boolean = false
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
        val isLoading: Boolean = false,
        val isPlayingMedia: Boolean = false,
        val faviconVersion: Int = 0,
        val themeSpaceColor: Int = ThemePaletteFactory.DEFAULT_SPACE_COLOR,
        val isLightTheme: Boolean = false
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
                            old.childCount == nw.childCount &&
                            old.isLightTheme == nw.isLightTheme
                    old is TabListItem.TabItem && nw is TabListItem.TabItem ->
                        old.indent == nw.indent &&
                            old.folderColor == nw.folderColor &&
                            old.isLastInFolder == nw.isLastInFolder &&
                            old.displayTitle == nw.displayTitle &&
                            old.url == nw.url &&
                            old.isActive == nw.isActive &&
                            old.isFav == nw.isFav &&
                            old.isLoading == nw.isLoading &&
                            old.isPlayingMedia == nw.isPlayingMedia &&
                            old.faviconVersion == nw.faviconVersion &&
                            old.themeSpaceColor == nw.themeSpaceColor &&
                            old.isLightTheme == nw.isLightTheme
                    else -> false
                }
            }
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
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
        ellipsize = TextUtils.TruncateAt.END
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
    val faviconBadge: FaviconBadgeView = face.getChildAt(0) as FaviconBadgeView
    val titleText: TextView = face.getChildAt(1) as TextView
    val loadingDot: View = face.getChildAt(2)
    val mediaBtn: FrameLayout = face.getChildAt(3) as FrameLayout
    val mediaIcon: SpeakerIconView = mediaBtn.getChildAt(0) as SpeakerIconView
    val closeBtn: TextView = face.getChildAt(4) as TextView
    val favBtn: FrameLayout = (swipeArea.getChildAt(1) as LinearLayout).getChildAt(1) as FrameLayout
    val favIcon: Grid2x2IconView = favBtn.getChildAt(0) as Grid2x2IconView
    val folderBar: View = wrap.getChildAt(1)
    var tab: TabData? = null
    var item: TabListItem.TabItem? = null

    private fun bindFavicon(url: String) {
        faviconBadge.bind(url, if (activity.uiReady) activity.faviconCache else null)
    }

    fun bind(it: TabListItem.TabItem) {
        val t = it.tab
        val indent = it.indent
        tab = t
        item = it
        // A recycled row starts closed and unswiped, whatever the previous occupant was doing.
        if (activity.openSwipeView === face) activity.openSwipeView = null
        face.translationX = 0f
        val isActive = activity.state.activeFavoriteTabId == -1L && activity.space.activeTab()?.id == t.id
        face.background = if (isActive) activity.rippleRounded(activity.themePalette.tileSelectedBg, 10) else null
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
        titleText.setTextColor(if (isActive) activity.textMain else activity.muted)
        bindFavicon(t.url)
        loadingDot.visibility = if (it.isLoading) View.VISIBLE else View.GONE
        loadingDot.background = activity.rounded(activity.themePalette.accentColor, 4)
        mediaBtn.visibility = if (it.isPlayingMedia) View.VISIBLE else View.GONE
        mediaIcon.tintColor = activity.themePalette.accentColor
        closeBtn.setTextColor(activity.muted)
        closeBtn.contentDescription = "タブを閉じる"
        val isFav = activity.state.isFavoriteUrl(t.url)
        favIcon.filled = isFav
        favBtn.contentDescription = if (isFav) MainActivity.SWIPE_DESC_UNGRID else MainActivity.SWIPE_DESC_GRID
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

/** Build one list row's structure (archive layer, pin/favorite layer, face). */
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
    // Reusable favicon badge — avoids recreating views on bind and keeps filtered scaling crisp.
    val favBadge = FaviconBadgeView(this, sizeDp = 22).apply {
        layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
    }
    face.addView(favBadge)
    face.addView(TextView(this).apply {
        textSize = 15.5f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(12), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    face.addView(View(this).apply {
        contentDescription = "読み込み中"
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
            rightMargin = dp(6)
        }
    })
    face.addView(FrameLayout(this).apply {
        contentDescription = "再生を一時停止"
        background = rippleBorderless(14)
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
            rightMargin = dp(2)
        }
        addView(
            SpeakerIconView(this@createTabRowView, themePalette.accentColor),
            FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER)
        )
        setOnClickListener {
            val t = holder()?.tab ?: return@setOnClickListener
            hapticTick(this)
            webViewManager.pipMedia.toggleMediaForTab(t.id)
        }
    })
    face.addView(TextView(this).apply {
        text = "✕"
        textSize = 13f
        setTextColor(muted)
        gravity = Gravity.CENTER
        background = rippleBorderless(14)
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
        onPin = { holder()?.tab?.let { togglePin(it, wrap) } },
        onFav = { holder()?.tab?.let { toggleFavorite(it, wrap) } },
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
