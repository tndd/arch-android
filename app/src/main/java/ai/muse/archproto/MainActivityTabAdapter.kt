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
        val hasCachedFavicon: Boolean = false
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
                            old.hasCachedFavicon == nw.hasCachedFavicon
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
    val faviconWrap: FrameLayout = face.getChildAt(0) as FrameLayout
    val faviconFallback: TextView = faviconWrap.getChildAt(0) as TextView
    val faviconImg: ImageView = faviconWrap.getChildAt(1) as ImageView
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
        // A recycled row starts closed and unswiped, whatever the previous occupant was doing.
        if (activity.openSwipeView === face) activity.openSwipeView = null
        face.translationX = 0f
        val isActive = activity.state.activeFavoriteTabId == -1L && activity.space.activeTab()?.id == t.id
        face.background = if (isActive) activity.rounded(activity.tileSel, 10) else null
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
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, dpF(4))
            }
        }
        clipToOutline = true
        visibility = View.GONE
    }, FrameLayout.LayoutParams(-1, -1).apply {
        setMargins(favInset, favInset, favInset, favInset)
    })
    face.addView(favWrap)
    face.addView(TextView(this).apply {
        textSize = 15.5f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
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
