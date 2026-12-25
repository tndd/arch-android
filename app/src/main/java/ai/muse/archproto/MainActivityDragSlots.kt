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
            is MainActivity.FolderRowHolder -> {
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
            is MainActivity.TabRowHolder -> {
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
        val holder = tabRecycler.getChildViewHolder(child) as? MainActivity.TabRowHolder ?: continue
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
            val holder = tabRecycler.getChildViewHolder(child) as? MainActivity.TabRowHolder ?: continue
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

private fun MainActivity.clearFolderSlotsAndOverlays() {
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

// ---- Displacement math -----------------------------------------------------

internal fun MainActivity.favExpansionOffsetY(): Int =
    if (isFavBoxInitialized() && drag.favBaseHeight > 0) {
        (favBox.height - drag.favBaseHeight).coerceAtLeast(0)
    } else {
        0
    }

private fun MainActivity.slotTargetPoint(rects: List<Rect>, slotIdx: Int, gridColumns: Int?): Pair<Float, Float> {
    if (slotIdx in rects.indices) {
        return rects[slotIdx].left.toFloat() to rects[slotIdx].top.toFloat()
    }
    if (rects.isEmpty()) return 0f to 0f
    if (gridColumns != null && gridColumns >= 2) {
        val gap = dp(11)
        val cellW = rects[0].width() + gap
        val cellH = rects[0].height() + gap
        val originX = rects[0].left
        val originY = rects[0].top
        val col = slotIdx % gridColumns
        val row = slotIdx / gridColumns
        return (originX + col * cellW).toFloat() to (originY + row * cellH).toFloat()
    }
    val last = rects.last()
    val extra = slotIdx - rects.lastIndex
    return last.left.toFloat() to (last.top + extra * tabRowH).toFloat()
}

internal fun MainActivity.applySlotDisplacement(
    views: List<View>,
    rects: List<Rect>,
    fromIdx: Int?,
    insertIdx: Int?,
    gridColumns: Int?,
    collapseWhenOutside: Boolean = false
) {
    val count = minOf(views.size, rects.size)
    for (i in 0 until count) {
        if (fromIdx != null && i == fromIdx) continue
        val v = views[i]
        val targetIdx = when {
            insertIdx == null -> {
                if (collapseWhenOutside && fromIdx != null && i > fromIdx) i - 1 else i
            }
            fromIdx == null -> if (i >= insertIdx) i + 1 else i
            fromIdx < insertIdx && i in (fromIdx + 1)..insertIdx -> i - 1
            fromIdx > insertIdx && i in insertIdx until fromIdx -> i + 1
            else -> i
        }
        val dx: Float
        val dy: Float
        if (targetIdx == i) {
            dx = 0f
            dy = 0f
        } else {
            val (tx, ty) = slotTargetPoint(rects, targetIdx, gridColumns)
            dx = tx - rects[i].left
            dy = ty - rects[i].top
        }
        if (v.translationX != dx || v.translationY != dy) {
            v.animate().translationX(dx).translationY(dy).setDuration(140).start()
        }
    }
}

private fun MainActivity.updateAllFolderBarOverlays(
    pinnedBlockShiftByIdx: List<Float>,
    flowBlockShiftByIdx: List<Float>
) {
    val favOffset = favExpansionOffsetY().toFloat()
    val hoveredId = drag.hoveredFolderId
    val sourceId = drag.sourceFolderId

    fun updateForBlock(idx: Int, block: FolderBlock, shiftDy: Float) {
        val fid = block.folder.id
        val overlay = drag.folderBarOverlays[fid] ?: return
        val delta = when {
            fid == sourceId && hoveredId != sourceId -> -1
            fid != sourceId && hoveredId == fid -> +1
            else -> 0
        }
        val displayCount = overlay.baseCount + delta
        if (displayCount <= 0) {
            overlay.view.visibility = View.GONE
            return
        }
        overlay.view.visibility = View.VISIBLE
        val targetH = (displayCount * tabRowH - dp(4)).coerceAtLeast(dp(4))
        val lp = overlay.view.layoutParams
        if (lp != null && lp.height != targetH) {
            lp.height = targetH
            overlay.view.layoutParams = lp
        }
        overlay.view.translationY = favOffset + shiftDy
    }

    drag.tabDragPinnedAllBlocks.forEachIndexed { idx, block ->
        updateForBlock(idx, block, pinnedBlockShiftByIdx.getOrElse(idx) { 0f })
    }
    drag.tabDragFlowAllBlocks.forEachIndexed { idx, block ->
        updateForBlock(idx, block, flowBlockShiftByIdx.getOrElse(idx) { 0f })
    }
}

internal fun MainActivity.applyTabDragDisplacements() {
    val sourceId = drag.sourceFolderId
    val sourceFrom = drag.sourceFolderFromIdx
    val hoveredId = drag.hoveredFolderId
    val hoveredIdx = drag.hoveredFolderInsertIdx
    val nextShelf = drag.shelfInsertIdx
    val nextFlow = drag.flowInsertIdx

    fun computeSection(
        blocks: List<FolderBlock>,
        unfiledViews: List<View>,
        unfiledRects: List<Rect>,
        unfiledFrom: Int?,
        unfiledInsert: Int?
    ): List<Float> {
        var cumulativeDelta = 0f
        val blockShifts = mutableListOf<Float>()
        for (block in blocks) {
            val fid = block.folder.id
            val blockShift = cumulativeDelta
            blockShifts += blockShift
            val isSource = fid == sourceId
            val isHovered = fid == hoveredId

            // Header moves only by cumulative shift from folders above it.
            val headerV = block.headerView
            if (headerV.translationY != blockShift) {
                headerV.animate().translationY(blockShift).setDuration(140).start()
            }

            // Children shift by cumulative shift plus intra-folder make-room/collapse.
            val childViews = block.childViews
            for (i in childViews.indices) {
                if (isSource && sourceFrom != null && i == sourceFrom) continue
                val intraDy = when {
                    isSource && isHovered && hoveredIdx != null && sourceFrom != null -> {
                        when {
                            sourceFrom < hoveredIdx && i in (sourceFrom + 1)..hoveredIdx -> -tabRowH.toFloat()
                            sourceFrom > hoveredIdx && i in hoveredIdx until sourceFrom -> tabRowH.toFloat()
                            else -> 0f
                        }
                    }
                    isSource && !isHovered && sourceFrom != null -> {
                        if (i > sourceFrom) -tabRowH.toFloat() else 0f
                    }
                    !isSource && isHovered && hoveredIdx != null -> {
                        if (i >= hoveredIdx) tabRowH.toFloat() else 0f
                    }
                    else -> 0f
                }
                val totalDy = blockShift + intraDy
                val cv = childViews[i]
                if (cv.translationY != totalDy) {
                    cv.animate().translationY(totalDy).setDuration(140).start()
                }
            }

            // Update cumulative delta for everything below this folder.
            cumulativeDelta += when {
                isSource && !isHovered -> -tabRowH.toFloat()
                !isSource && isHovered -> tabRowH.toFloat()
                else -> 0f
            }
        }

        // Unfiled tabs in this section get cumulative shift from folders above plus own reorder/insert.
        val count = minOf(unfiledViews.size, unfiledRects.size)
        for (i in 0 until count) {
            if (unfiledFrom != null && i == unfiledFrom) continue
            val v = unfiledViews[i]
            val targetIdx = when {
                unfiledInsert == null -> i
                unfiledFrom == null -> if (i >= unfiledInsert) i + 1 else i
                unfiledFrom < unfiledInsert && i in (unfiledFrom + 1)..unfiledInsert -> i - 1
                unfiledFrom > unfiledInsert && i in unfiledInsert until unfiledFrom -> i + 1
                else -> i
            }
            val intraDy = if (targetIdx == i) 0f else {
                val (_, ty) = slotTargetPoint(unfiledRects, targetIdx, gridColumns = null)
                ty - unfiledRects[i].top
            }
            val totalDy = cumulativeDelta + intraDy
            if (v.translationY != totalDy) {
                v.animate().translationY(totalDy).setDuration(140).start()
            }
        }
        return blockShifts
    }

    val pinnedShifts = computeSection(
        drag.tabDragPinnedAllBlocks,
        drag.shelfSlotViews,
        drag.shelfSlotRects,
        drag.shelfFromIdx,
        nextShelf
    )
    val flowShifts = computeSection(
        drag.tabDragFlowAllBlocks,
        drag.flowSlotViews,
        drag.flowSlotRects,
        drag.flowFromIdx,
        nextFlow
    )
    updateAllFolderBarOverlays(pinnedShifts, flowShifts)
}

internal fun MainActivity.applyFolderBlockDisplacement(
    blocks: List<FolderBlock>,
    unfiledViews: List<View>,
    fromIdx: Int?,
    insertIdx: Int?
) {
    val blockShift = drag.draggedFolderBlockH.coerceAtLeast(tabRowH).toFloat()
    val incomingShift = tabRowH.toFloat()

    for (i in blocks.indices) {
        if (fromIdx != null && i == fromIdx) continue
        val dy = when {
            insertIdx == null -> 0f
            fromIdx == null -> if (i >= insertIdx) incomingShift else 0f
            fromIdx < insertIdx && i in (fromIdx + 1)..insertIdx -> -blockShift
            fromIdx > insertIdx && i in insertIdx until fromIdx -> blockShift
            else -> 0f
        }
        for (v in blocks[i].allViews) {
            if (v.translationY != dy) {
                v.animate().translationY(dy).setDuration(140).start()
            }
        }
    }

    val unfiledDy = if (fromIdx == null && insertIdx != null) incomingShift else 0f
    for (v in unfiledViews) {
        if (v.translationY != unfiledDy) {
            v.animate().translationY(unfiledDy).setDuration(140).start()
        }
    }
}

private fun resetSlotDisplacement(views: List<View>, immediate: Boolean) {
    for (v in views) {
        v.animate().cancel()
        if (immediate) {
            v.translationX = 0f
            v.translationY = 0f
        } else if (v.translationX != 0f || v.translationY != 0f) {
            v.animate().translationX(0f).translationY(0f).setDuration(140).start()
        }
    }
}

internal fun MainActivity.resetAllDisplacements() {
    drag.favHeightAnimator?.cancel()
    drag.favHeightAnimator = null
    drag.favBaseHeight = 0
    drag.favExpandedExtraRows = 0
    if (isFavBoxInitialized()) {
        val lp = favBox.layoutParams
        if (lp != null && lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            favBox.layoutParams = lp
        }
    }
    resetSlotDisplacement(drag.favSlotViews, immediate = true)
    resetSlotDisplacement(drag.shelfSlotViews, immediate = true)
    resetSlotDisplacement(drag.flowSlotViews, immediate = true)
    clearFolderSlotsAndOverlays()
    drag.shelfFolderBlocks.forEach { resetSlotDisplacement(it.allViews, immediate = true) }
    resetSlotDisplacement(drag.shelfUnfiledViewsForFolder, immediate = true)
    drag.flowFolderBlocks.forEach { resetSlotDisplacement(it.allViews, immediate = true) }
    resetSlotDisplacement(drag.flowUnfiledViewsForFolder, immediate = true)

    drag.favSlotViews = emptyList(); drag.favSlotRects = emptyList()
    drag.favFromIdx = null; drag.favInsertIdx = null
    drag.shelfSlotViews = emptyList(); drag.shelfSlotRects = emptyList()
    drag.shelfSlotTabs = emptyList()
    drag.shelfFromIdx = null; drag.shelfInsertIdx = null
    drag.shelfUnfiledTopY = 0; drag.shelfHasFolders = false
    drag.flowSlotViews = emptyList(); drag.flowSlotRects = emptyList()
    drag.flowSlotTabs = emptyList()
    drag.flowFromIdx = null; drag.flowInsertIdx = null
    drag.flowUnfiledTopY = 0; drag.flowHasFolders = false
    drag.shelfFolderBlocks = emptyList(); drag.shelfUnfiledViewsForFolder = emptyList()
    drag.shelfFolderFromIdx = null; drag.shelfFolderInsertIdx = null
    drag.flowFolderBlocks = emptyList(); drag.flowUnfiledViewsForFolder = emptyList()
    drag.flowFolderFromIdx = null; drag.flowFolderInsertIdx = null
    drag.draggedFolderBlockH = 0
}

internal fun MainActivity.updateFavGridExpansion(nextFav: Int?) {
    if (!isFavBoxInitialized() || drag.favBaseHeight <= 0) return
    val currentCount = drag.favSlotViews.size
    val currentRows = maxOf(2, (currentCount + 1) / 2)
    val willAddItem = drag.favFromIdx == null && nextFav != null
    val neededRows = if (willAddItem) maxOf(2, (currentCount + 2) / 2) else currentRows
    val extraRows = (neededRows - currentRows).coerceAtLeast(0)
    if (extraRows == drag.favExpandedExtraRows) return
    drag.favExpandedExtraRows = extraRows
    drag.favHeightAnimator?.cancel()
    val rowStride = (drag.favSlotRects.firstOrNull()?.height() ?: dp(64)) + dp(11)
    val targetH = drag.favBaseHeight + extraRows * rowStride
    val startH = favBox.height
    if (startH == targetH) {
        val lp = favBox.layoutParams
        if (lp != null) {
            lp.height = if (extraRows == 0) ViewGroup.LayoutParams.WRAP_CONTENT else targetH
            favBox.layoutParams = lp
        }
        drag.folderBarOverlays.values.forEach { it.view.translationY = favExpansionOffsetY().toFloat() }
        return
    }
    val anim = ValueAnimator.ofInt(startH, targetH).apply {
        duration = 140L
        addUpdateListener { va ->
            val lp = favBox.layoutParams ?: return@addUpdateListener
            lp.height = va.animatedValue as Int
            favBox.layoutParams = lp
            drag.folderBarOverlays.values.forEach { it.view.translationY = favExpansionOffsetY().toFloat() }
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (drag.favHeightAnimator === animation && extraRows == 0) {
                    val lp = favBox.layoutParams ?: return
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    favBox.layoutParams = lp
                    drag.folderBarOverlays.values.forEach { it.view.translationY = 0f }
                }
            }
        })
    }
    drag.favHeightAnimator = anim
    anim.start()
}
