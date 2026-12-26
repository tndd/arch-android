package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

// ---- Live view-tree collectors (never rely on stale view caches) -----------

private fun findFolderBar(wrap: View): View? {
    val vg = wrap as? ViewGroup ?: return null
    for (i in 0 until vg.childCount) {
        val child = vg.getChildAt(i)
        if (child.tag == MainActivity.FOLDER_BAR_TAG) return child
    }
    return null
}

internal fun MainActivity.collectPinnedFolderBlocks(): List<FolderBlock> {
    if (!isPinnedBoxInitialized() || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) {
        return emptyList()
    }
    val blocks = mutableListOf<FolderBlock>()
    var curFolder: FolderData? = null
    var curHeader: View? = null
    var curChildren = mutableListOf<View>()
    var curRect: Rect? = null

    fun flush() {
        val f = curFolder
        val h = curHeader
        val r = curRect
        if (f != null && h != null && r != null) {
            blocks += FolderBlock(f, h, curChildren.toList(), r)
        }
        curFolder = null
        curHeader = null
        curChildren = mutableListOf()
        curRect = null
    }

    for (i in 0 until pinnedBox.childCount) {
        val v = pinnedBox.getChildAt(i)
        when (val tag = v.tag) {
            is FolderData -> {
                flush()
                curFolder = tag
                curHeader = v
                curRect = screenRect(v)
            }
            is TabData -> {
                if (curFolder != null && tag.folderId == curFolder!!.id) {
                    curChildren += v
                    curRect?.union(screenRect(v))
                } else {
                    flush()
                }
            }
            else -> flush()
        }
    }
    flush()
    return blocks
}

internal fun MainActivity.collectFlowFolderBlocks(): List<FolderBlock> {
    if (!isTabRecyclerInitialized() || !tabRecycler.isAttachedToWindow) return emptyList()
    val ordered = mutableListOf<Pair<View, Rect>>()
    for (i in 0 until tabRecycler.childCount) {
        val child = tabRecycler.getChildAt(i)
        ordered += child to screenRect(child)
    }
    ordered.sortBy { it.second.top }

    val blocks = mutableListOf<FolderBlock>()
    var curFolder: FolderData? = null
    var curHeader: View? = null
    var curChildren = mutableListOf<View>()
    var curRect: Rect? = null

    fun flush() {
        val f = curFolder
        val h = curHeader
        val r = curRect
        if (f != null && h != null && r != null) {
            blocks += FolderBlock(f, h, curChildren.toList(), r)
        }
        curFolder = null
        curHeader = null
        curChildren = mutableListOf()
        curRect = null
    }

    for ((child, rect) in ordered) {
        when (val holder = tabRecycler.getChildViewHolder(child)) {
            is FolderRowHolder -> {
                val f = holder.folder
                if (f != null) {
                    flush()
                    curFolder = f
                    curHeader = child
                    curRect = Rect(rect)
                } else {
                    flush()
                }
            }
            is TabRowHolder -> {
                val t = holder.tab
                if (curFolder != null && t != null && t.folderId == curFolder!!.id) {
                    curChildren += child
                    curRect?.union(rect)
                } else {
                    flush()
                }
            }
            else -> flush()
        }
    }
    flush()
    return blocks
}

private fun MainActivity.collectPinnedUnfiledTabs(): List<Triple<View, Rect, TabData>> {
    if (!isPinnedBoxInitialized() || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) {
        return emptyList()
    }
    val out = mutableListOf<Triple<View, Rect, TabData>>()
    for (i in 0 until pinnedBox.childCount) {
        val v = pinnedBox.getChildAt(i)
        val t = v.tag as? TabData ?: continue
        if (t.folderId == null) {
            out += Triple(v, screenRect(v), t)
        }
    }
    return out
}

private fun MainActivity.collectFlowUnfiledTabs(): List<Triple<View, Rect, TabData>> {
    if (!isTabRecyclerInitialized() || !tabRecycler.isAttachedToWindow) return emptyList()
    val out = mutableListOf<Triple<View, Rect, TabData>>()
    for (i in 0 until tabRecycler.childCount) {
        val child = tabRecycler.getChildAt(i)
        val holder = tabRecycler.getChildViewHolder(child) as? TabRowHolder ?: continue
        val t = holder.tab ?: continue
        if (t.folderId == null) {
            out += Triple(child, screenRect(child), t)
        }
    }
    out.sortBy { it.second.top }
    return out
}

private fun MainActivity.collectFolderChildTabs(folderId: Long, pinned: Boolean): List<Triple<View, Rect, TabData>> {
    val out = mutableListOf<Triple<View, Rect, TabData>>()
    if (pinned) {
        if (!isPinnedBoxInitialized() || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) {
            return emptyList()
        }
        for (i in 0 until pinnedBox.childCount) {
            val v = pinnedBox.getChildAt(i)
            val t = v.tag as? TabData ?: continue
            if (t.folderId == folderId) {
                out += Triple(v, screenRect(v), t)
            }
        }
    } else {
        if (!isTabRecyclerInitialized() || !tabRecycler.isAttachedToWindow) return emptyList()
        for (i in 0 until tabRecycler.childCount) {
            val child = tabRecycler.getChildAt(i)
            val holder = tabRecycler.getChildViewHolder(child) as? TabRowHolder ?: continue
            val t = holder.tab ?: continue
            if (t.folderId == folderId) {
                out += Triple(child, screenRect(child), t)
            }
        }
    }
    out.sortBy { it.second.top }
    return out
}

// ---- Slot capture ----------------------------------------------------------

internal fun MainActivity.captureFavSlots(dragged: FavoriteData?) {
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    var from: Int? = null
    if (isFavBoxInitialized()) {
        for (i in 0 until favBox.childCount) {
            val rowBox = favBox.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until rowBox.childCount) {
                val v = rowBox.getChildAt(j)
                val f = v.tag as? FavoriteData ?: continue
                if (f === dragged) from = views.size
                views += v
                rects += screenRect(v)
            }
        }
    }
    drag.favSlotViews = views
    drag.favSlotRects = rects
    drag.favFromIdx = from
    drag.favInsertIdx = null
    drag.favBaseHeight = if (isFavBoxInitialized()) favBox.height else 0
    drag.favExpandedExtraRows = 0
}

internal fun MainActivity.captureShelfSlots(dragged: TabData?) {
    val blocks = collectPinnedFolderBlocks()
    val unfiled = collectPinnedUnfiledTabs()
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    val tabs = mutableListOf<TabData>()
    var from: Int? = null
    for ((v, r, t) in unfiled) {
        if (dragged != null && t.id == dragged.id) from = views.size
        views += v
        rects += r
        tabs += t
    }
    val pinnedRect = if (isPinnedBoxInitialized() && pinnedBox.isAttachedToWindow) screenRect(pinnedBox) else Rect()
    drag.shelfSlotViews = views
    drag.shelfSlotRects = rects
    drag.shelfSlotTabs = tabs
    drag.shelfFromIdx = from
    drag.shelfInsertIdx = null
    drag.shelfHasFolders = blocks.isNotEmpty()
    drag.shelfUnfiledTopY = blocks.lastOrNull()?.rect?.bottom ?: pinnedRect.top
}

internal fun MainActivity.captureFlowSlots(dragged: TabData? = null) {
    val blocks = collectFlowFolderBlocks()
    val unfiled = collectFlowUnfiledTabs()
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    val tabs = mutableListOf<TabData>()
    var from: Int? = null
    for ((v, r, t) in unfiled) {
        if (dragged != null && t.id == dragged.id) from = views.size
        views += v
        rects += r
        tabs += t
    }
    val wrapRect = if (isTabScrollWrapInitialized() && tabScrollWrap.isAttachedToWindow) screenRect(tabScrollWrap) else Rect()
    drag.flowSlotViews = views
    drag.flowSlotRects = rects
    drag.flowSlotTabs = tabs
    drag.flowFromIdx = from
    drag.flowInsertIdx = null
    drag.flowHasFolders = blocks.isNotEmpty()
    drag.flowUnfiledTopY = blocks.lastOrNull()?.rect?.bottom ?: wrapRect.top
}

internal fun MainActivity.captureTabFolderSlots(draggedTab: TabData) {
    clearFolderSlotsAndOverlays()
    val pinnedBlocks = collectPinnedFolderBlocks()
    val flowBlocks = collectFlowFolderBlocks()
    val allBlocks = pinnedBlocks + flowBlocks
    val tabsByFolder = mutableMapOf<Long, List<TabData>>()
    val rectsByFolder = mutableMapOf<Long, List<Rect>>()

    drag.sourceFolderId = null
    drag.sourceFolderPinned = false
    drag.sourceFolderFromIdx = null

    for (block in allBlocks) {
        val fid = block.folder.id
        val children = collectFolderChildTabs(fid, block.folder.pinned)
        tabsByFolder[fid] = children.map { it.third }
        rectsByFolder[fid] = children.map { it.second }
        if (draggedTab.folderId == fid && draggedTab.pinned == block.folder.pinned) {
            val fromIdx = children.indexOfFirst { it.third.id == draggedTab.id }.takeIf { it >= 0 }
            if (fromIdx != null) {
                drag.sourceFolderId = fid
                drag.sourceFolderPinned = draggedTab.pinned
                drag.sourceFolderFromIdx = fromIdx
                drag.hoveredFolderId = fid
                drag.hoveredFolderInsertIdx = fromIdx
                // Replace source folder's per-row bars immediately so pulling a tab out never splits the bar.
                ensureFolderBarOverlay(block)
            }
        }
    }

    drag.tabDragPinnedAllBlocks = pinnedBlocks
    drag.tabDragFlowAllBlocks = flowBlocks
    drag.targetFolderBlocks = allBlocks
    drag.targetFolderChildTabs = tabsByFolder
    drag.targetFolderChildRects = rectsByFolder
}

internal fun MainActivity.ensureFolderBarOverlay(block: FolderBlock): FolderBarOverlay? {
    val fid = block.folder.id
    drag.folderBarOverlays[fid]?.let { return it }
    val childRects = drag.targetFolderChildRects[fid] ?: return null
    val childViews = block.childViews
    if (childViews.isEmpty() || childRects.isEmpty()) return null

    val hiddenBars = mutableListOf<View>()
    for (v in childViews) {
        val bar = findFolderBar(v)
        if (bar != null && bar.visibility == View.VISIBLE) {
            bar.visibility = View.INVISIBLE
            hiddenBars += bar
        }
    }

    val firstRect = childRects.first()
    val barCol = folderBarColor(block.folder.color)
    val initialH = (childViews.size * tabRowH - dp(4)).coerceAtLeast(dp(4))
    val overlayView = View(this).apply {
        background = roundedSide(barCol, 0, 0, 2, 2)
        // Above sidebar (10dp), below MorphGhost (24dp).
        elevation = dpF(11)
        isClickable = false
        isFocusable = false
    }
    val lp = FrameLayout.LayoutParams(dp(3), initialH).apply {
        leftMargin = firstRect.left + dp(8) - drag.dragRootX
        topMargin = firstRect.top - drag.dragRootY
    }
    root.addView(overlayView, lp)
    val overlay = FolderBarOverlay(
        folderId = fid,
        pinned = block.folder.pinned,
        color = block.folder.color,
        view = overlayView,
        hiddenBars = hiddenBars,
        baseTopY = firstRect.top,
        baseCount = childViews.size
    )
    drag.folderBarOverlays[fid] = overlay
    return overlay
}

internal fun MainActivity.clearFolderSlotsAndOverlays() {
    for (overlay in drag.folderBarOverlays.values) {
        root.removeView(overlay.view)
        overlay.hiddenBars.forEach { it.visibility = View.VISIBLE }
    }
    drag.folderBarOverlays.clear()
    for (block in drag.targetFolderBlocks) {
        resetSlotDisplacement(block.allViews, immediate = true)
    }
    drag.sourceFolderId = null
    drag.sourceFolderPinned = false
    drag.sourceFolderFromIdx = null
    drag.targetFolderBlocks = emptyList()
    drag.targetFolderChildTabs = emptyMap()
    drag.targetFolderChildRects = emptyMap()
    drag.hoveredFolderId = null
    drag.hoveredFolderInsertIdx = null
    drag.tabDragPinnedAllBlocks = emptyList()
    drag.tabDragFlowAllBlocks = emptyList()
}

internal fun MainActivity.captureFolderDragSlots(dragged: FolderData) {
    val shelfBlocks = collectPinnedFolderBlocks()
    val flowBlocks = collectFlowFolderBlocks()
    val shelfUnfiled = collectPinnedUnfiledTabs().map { it.first }
    val flowUnfiled = collectFlowUnfiledTabs().map { it.first }

    val shelfFrom = shelfBlocks.indexOfFirst { it.folder.id == dragged.id }.takeIf { it >= 0 }
    val flowFrom = flowBlocks.indexOfFirst { it.folder.id == dragged.id }.takeIf { it >= 0 }

    val draggedBlock = shelfFrom?.let { shelfBlocks[it] } ?: flowFrom?.let { flowBlocks[it] }

    drag.shelfFolderBlocks = shelfBlocks
    drag.shelfUnfiledViewsForFolder = shelfUnfiled
    drag.shelfFolderFromIdx = shelfFrom
    drag.shelfFolderInsertIdx = shelfFrom

    drag.flowFolderBlocks = flowBlocks
    drag.flowUnfiledViewsForFolder = flowUnfiled
    drag.flowFolderFromIdx = flowFrom
    drag.flowFolderInsertIdx = flowFrom

    drag.draggedFolderChildViews = draggedBlock?.childViews ?: emptyList()
    drag.draggedFolderBlockH = draggedBlock?.rect?.height()?.coerceAtLeast(tabRowH) ?: tabRowH
}
