package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.sqrt

// ---- Drag & drop (unified MorphGhost + live make-room displacement) --------

internal enum class DropZoneKind {
    FAV,
    FOLDER,
    LIST,
    TILE,
    SHELF
}

internal class DropZone(
    val rect: Rect,
    val kind: DropZoneKind,
    val folder: FolderData?,
    val view: View?,
    val favItem: FavoriteData? = null
)

internal class FolderBlock(
    val folder: FolderData,
    val headerView: View,
    val childViews: List<View>,
    val rect: Rect
) {
    val allViews: List<View> = listOf(headerView) + childViews
}

internal class FolderBarOverlay(
    val folderId: Long,
    val pinned: Boolean,
    val color: Int,
    val view: View,
    val hiddenBars: List<View>,
    val baseTopY: Int,
    val baseCount: Int
)

internal class DragDropState {
    var dragGhost: MorphGhost? = null
    var dragSource: View? = null
    var ghostDragActive = false
    var dragTab: TabData? = null
    var dragFav: FavoriteData? = null
    var dragFolder: FolderData? = null
    var draggedFolderChildViews: List<View> = emptyList()
    var draggedFolderBlockH: Int = 0
    var dragGrabFracX = 0f
    var dragGrabFracY = 0f
    var dragRootX = 0
    var dragRootY = 0
    var dragZones: List<DropZone> = emptyList()
    var dragZone: DropZone? = null
    var dragHighlightRestore: (() -> Unit)? = null

    // Favorites grid slots
    var favSlotViews: List<View> = emptyList()
    var favSlotRects: List<Rect> = emptyList()
    var favFromIdx: Int? = null
    var favInsertIdx: Int? = null
    var favBaseHeight: Int = 0
    var favExpandedExtraRows: Int = 0
    var favHeightAnimator: ValueAnimator? = null

    // Stock (pinned) unfiled tab slots
    var shelfSlotViews: List<View> = emptyList()
    var shelfSlotRects: List<Rect> = emptyList()
    var shelfSlotTabs: List<TabData> = emptyList()
    var shelfFromIdx: Int? = null
    var shelfInsertIdx: Int? = null
    var shelfUnfiledTopY: Int = 0
    var shelfHasFolders: Boolean = false

    // Flow (unpinned) unfiled tab slots
    var flowSlotViews: List<View> = emptyList()
    var flowSlotRects: List<Rect> = emptyList()
    var flowSlotTabs: List<TabData> = emptyList()
    var flowFromIdx: Int? = null
    var flowInsertIdx: Int? = null
    var flowUnfiledTopY: Int = 0
    var flowHasFolders: Boolean = false

    // Per-folder slot snapshots for live make-room insertion (external or same-folder)
    var sourceFolderId: Long? = null
    var sourceFolderPinned: Boolean = false
    var sourceFolderFromIdx: Int? = null
    var targetFolderBlocks: List<FolderBlock> = emptyList()
    var targetFolderChildTabs: Map<Long, List<TabData>> = emptyMap()
    var targetFolderChildRects: Map<Long, List<Rect>> = emptyMap()
    var hoveredFolderId: Long? = null
    var hoveredFolderInsertIdx: Int? = null
    val folderBarOverlays = mutableMapOf<Long, FolderBarOverlay>()
    var tabDragPinnedAllBlocks: List<FolderBlock> = emptyList()
    var tabDragFlowAllBlocks: List<FolderBlock> = emptyList()

    // Folder-block slots (when dragging a folder itself)
    var shelfFolderBlocks: List<FolderBlock> = emptyList()
    var shelfUnfiledViewsForFolder: List<View> = emptyList()
    var shelfFolderFromIdx: Int? = null
    var shelfFolderInsertIdx: Int? = null

    var flowFolderBlocks: List<FolderBlock> = emptyList()
    var flowUnfiledViewsForFolder: List<View> = emptyList()
    var flowFolderFromIdx: Int? = null
    var flowFolderInsertIdx: Int? = null
}

/**
 * The single carried element of every drag: a ghost holding both faces of the
 * carried item (row face + tile face) whose size, corner radius, colour and
 * face blend are driven continuously by one morph value (0 = row, 1 = tile).
 */
internal class MorphGhost(
    context: Context,
    private val rowW: Int,
    private val rowH: Int,
    private val tileW: Int,
    private val tileH: Int,
    rowFace: View,
    tileFace: View,
    private val rowColor: Int,
    private val tileColor: Int
) : FrameLayout(context) {
    private val bg = GradientDrawable()
    private val rowFaceV = rowFace
    private val tileFaceV = tileFace

    var morphW = rowW
        private set
    var morphH = rowH
        private set
    private var morph = -1f

    private fun dpPx(v: Int): Float = v * resources.displayMetrics.density

    init {
        bg.setColor(rowColor)
        bg.cornerRadius = dpPx(10)
        background = bg
        // Above the sidebar (10dp), continuous folder bar overlay (11dp), and full-screen pages (12dp).
        elevation = dpPx(24)
        addView(tileFace, LayoutParams(tileW, tileH).apply {
            gravity = Gravity.CENTER
        })
        addView(rowFace, LayoutParams(rowW, rowH).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        })
        applyMorph(0f)
    }

    fun applyMorph(t: Float) {
        if (t == morph) return
        morph = t
        morphW = (rowW + (tileW - rowW) * t).toInt()
        morphH = (rowH + (tileH - rowH) * t).toInt()
        val lp = layoutParams
        if (lp != null && (lp.width != morphW || lp.height != morphH)) {
            lp.width = morphW
            lp.height = morphH
            layoutParams = lp
        }
        bg.cornerRadius = dpPx(10) + dpPx(5) * t
        bg.setColor(blendArgb(rowColor, tileColor, t))
        rowFaceV.alpha = 1f - t
        tileFaceV.alpha = t
        rowFaceV.visibility = if (t >= 0.999f) INVISIBLE else VISIBLE
        tileFaceV.visibility = if (t <= 0.001f) INVISIBLE else VISIBLE
    }

    private fun blendArgb(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val ca = (a shr shift) and 0xFF
            val cb = (b shr shift) and 0xFF
            return ca + ((cb - ca) * t).toInt()
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

// ---- Live view-tree collectors (never rely on stale view caches) -----------

private fun findFolderBar(wrap: View): View? {
    val vg = wrap as? ViewGroup ?: return null
    for (i in 0 until vg.childCount) {
        val child = vg.getChildAt(i)
        if (child.tag == MainActivity.FOLDER_BAR_TAG) return child
    }
    return null
}

private fun MainActivity.collectPinnedFolderBlocks(): List<FolderBlock> {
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

private fun MainActivity.collectFlowFolderBlocks(): List<FolderBlock> {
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

private fun MainActivity.captureTabFolderSlots(draggedTab: TabData) {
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

private fun MainActivity.ensureFolderBarOverlay(block: FolderBlock): FolderBarOverlay? {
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

private fun MainActivity.captureFolderDragSlots(dragged: FolderData) {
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

private fun MainActivity.favExpansionOffsetY(): Int =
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

private fun MainActivity.applySlotDisplacement(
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

private fun MainActivity.applyTabDragDisplacements() {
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

private fun MainActivity.applyFolderBlockDisplacement(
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

private fun MainActivity.updateFavGridExpansion(nextFav: Int?) {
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

// ---- Hit testing -----------------------------------------------------------

private fun MainActivity.favInsertIndexAt(rawX: Float, rawY: Float): Int? {
    if (!isFavBoxInitialized() || !favBox.isAttachedToWindow) return null
    if (!screenRect(favBox).contains(rawX.toInt(), rawY.toInt())) return null
    val n = drag.favSlotRects.size
    if (n == 0) return 0
    for (i in 0 until n) {
        if (drag.favSlotRects[i].contains(rawX.toInt(), rawY.toInt())) return i
    }
    return if (drag.favFromIdx != null) n - 1 else n
}

private fun MainActivity.folderInsertTargetAt(rawX: Float, adjY: Float): Pair<FolderBlock, Int>? {
    for (block in drag.targetFolderBlocks) {
        if (!block.rect.contains(rawX.toInt(), adjY.toInt())) continue
        val fid = block.folder.id
        val rects = drag.targetFolderChildRects[fid] ?: emptyList()
        if (rects.isEmpty()) return block to 0
        val isSource = fid == drag.sourceFolderId
        if (isSource) {
            if (adjY < rects.first().top) return block to 0
            for (i in rects.indices) {
                if (adjY < rects[i].bottom) return block to i
            }
            return block to rects.lastIndex
        } else {
            // External tab: hovering the header pill inserts at top (0);
            // hovering a child inserts above/below its midpoint.
            if (adjY < rects.first().top) return block to 0
            for (i in rects.indices) {
                if (adjY < rects[i].centerY()) return block to i
            }
            return block to rects.size
        }
    }
    return null
}

private fun MainActivity.shelfUnfiledDropRect(): Rect? {
    if (!isPinnedBoxInitialized() || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) {
        return null
    }
    val r = screenRect(pinnedBox)
    val offset = favExpansionOffsetY()
    // Shift back into snapshot coordinates so all comparisons use adjY consistently.
    r.offset(0, -offset)
    val top = maxOf(r.top, drag.shelfUnfiledTopY)
    val maxBottom = if (isTabScrollWrapInitialized() && tabScrollWrap.isAttachedToWindow) {
        screenRect(tabScrollWrap).top - offset
    } else {
        Int.MAX_VALUE
    }
    var bottom = r.bottom
    if (drag.shelfSlotRects.isEmpty()) {
        bottom = if (!drag.shelfHasFolders) {
            minOf(top + tabRowH, maxBottom)
        } else {
            // Give a small escape strip below pinned folders so a pinned-folder tab
            // can be pulled out into unfiled Stock without dropping straight into Flow.
            minOf(top + dp(24), maxBottom)
        }
    }
    if (bottom <= top) return null
    return Rect(r.left, top, r.right, bottom)
}

private fun MainActivity.shelfInsertIndexAt(rawX: Float, adjY: Float): Int? {
    val r = shelfUnfiledDropRect() ?: return null
    if (!r.contains(rawX.toInt(), adjY.toInt())) return null
    val n = drag.shelfSlotRects.size
    if (n == 0) return 0
    if (drag.shelfFromIdx != null) {
        for (i in 0 until n) {
            if (adjY < drag.shelfSlotRects[i].bottom) return i
        }
        return n - 1
    }
    for (i in 0 until n) {
        if (adjY < drag.shelfSlotRects[i].centerY()) return i
    }
    return n
}

private fun MainActivity.flowUnfiledDropRect(): Rect? {
    if (!isTabScrollWrapInitialized() || !tabScrollWrap.isAttachedToWindow) return null
    val r = screenRect(tabScrollWrap)
    r.offset(0, -favExpansionOffsetY())
    val top = maxOf(r.top, drag.flowUnfiledTopY)
    if (r.bottom <= top) return null
    return Rect(r.left, top, r.right, r.bottom)
}

private fun MainActivity.flowInsertIndexAt(rawX: Float, adjY: Float): Int? {
    val r = flowUnfiledDropRect() ?: return null
    if (!r.contains(rawX.toInt(), adjY.toInt())) return null
    val n = drag.flowSlotRects.size
    if (n == 0) return 0
    if (drag.flowFromIdx != null) {
        for (i in 0 until n) {
            if (adjY < drag.flowSlotRects[i].bottom) return i
        }
        return n - 1
    }
    for (i in 0 until n) {
        if (adjY < drag.flowSlotRects[i].centerY()) return i
    }
    return n
}

private fun MainActivity.folderSectionInsertIndexAt(
    sectionRect: Rect?,
    blocks: List<FolderBlock>,
    fromIdx: Int?,
    rawX: Float,
    rawY: Float
): Int? {
    if (sectionRect == null || !sectionRect.contains(rawX.toInt(), rawY.toInt())) return null
    if (blocks.isEmpty()) return 0
    if (fromIdx != null) {
        for (i in blocks.indices) {
            if (rawY < blocks[i].rect.bottom) return i
        }
        return blocks.lastIndex
    }
    for (i in blocks.indices) {
        if (rawY < blocks[i].rect.centerY()) return i
    }
    return blocks.size
}

private fun MainActivity.hoverFolderZoneAt(rawX: Float, adjY: Float): DropZone? =
    drag.dragZones.firstOrNull {
        it.kind == DropZoneKind.FOLDER && it.rect.contains(rawX.toInt(), adjY.toInt())
    }

internal fun MainActivity.updateCrossAreaDisplacement(rawX: Float, rawY: Float) {
    if (drag.dragFolder != null) {
        val shelfRect = if (isPinnedBoxInitialized() && pinnedBox.isAttachedToWindow && pinnedBox.visibility == View.VISIBLE) {
            screenRect(pinnedBox).apply {
                if (height() == 0) bottom = top + tabRowH
            }
        } else null
        val flowRect = if (isTabScrollWrapInitialized() && tabScrollWrap.isAttachedToWindow) {
            screenRect(tabScrollWrap)
        } else null

        val nextShelfFolder = folderSectionInsertIndexAt(
            shelfRect, drag.shelfFolderBlocks, drag.shelfFolderFromIdx, rawX, rawY
        )
        val nextFlowFolder = if (nextShelfFolder == null) {
            folderSectionInsertIndexAt(
                flowRect, drag.flowFolderBlocks, drag.flowFolderFromIdx, rawX, rawY
            )
        } else null

        if (nextShelfFolder != drag.shelfFolderInsertIdx) {
            if (drag.shelfFolderInsertIdx != null && nextShelfFolder != null) hapticTick(pinnedBox)
            drag.shelfFolderInsertIdx = nextShelfFolder
            applyFolderBlockDisplacement(
                drag.shelfFolderBlocks,
                drag.shelfUnfiledViewsForFolder,
                drag.shelfFolderFromIdx,
                nextShelfFolder
            )
        }
        if (nextFlowFolder != drag.flowFolderInsertIdx) {
            if (drag.flowFolderInsertIdx != null && nextFlowFolder != null) hapticTick(tabRecycler)
            drag.flowFolderInsertIdx = nextFlowFolder
            applyFolderBlockDisplacement(
                drag.flowFolderBlocks,
                drag.flowUnfiledViewsForFolder,
                drag.flowFolderFromIdx,
                nextFlowFolder
            )
        }
        return
    }

    val nextFav = favInsertIndexAt(rawX, rawY)
    if (nextFav != drag.favInsertIdx) {
        if (drag.favInsertIdx != null && nextFav != null) hapticTick(favBox)
        drag.favInsertIdx = nextFav
        updateFavGridExpansion(nextFav)
        applySlotDisplacement(drag.favSlotViews, drag.favSlotRects, drag.favFromIdx, nextFav, gridColumns = 2)
    }

    val adjY = rawY - favExpansionOffsetY()
    val folderHit = if (nextFav == null && drag.dragTab != null) {
        folderInsertTargetAt(rawX, adjY)
    } else null
    val nextFolderId = folderHit?.first?.folder?.id
    val nextFolderInsertIdx = folderHit?.second

    // Lazily create a single continuous vertical bar overlay the first time
    // an external tab hovers over an expanded folder so pushing children down
    // never splits the vertical bar.
    if (folderHit != null) {
        ensureFolderBarOverlay(folderHit.first)
    }

    val nextShelf = if (nextFav == null && folderHit == null) {
        shelfInsertIndexAt(rawX, adjY)
    } else null

    val nextFlow = if (drag.ghostDragActive && nextFav == null && folderHit == null && nextShelf == null) {
        flowInsertIndexAt(rawX, adjY)
    } else null

    val folderChanged = nextFolderId != drag.hoveredFolderId || nextFolderInsertIdx != drag.hoveredFolderInsertIdx
    val shelfChanged = nextShelf != drag.shelfInsertIdx
    val flowChanged = nextFlow != drag.flowInsertIdx

    if (folderChanged && drag.hoveredFolderId != null && nextFolderId != null) {
        val targetBlock = folderHit?.first
        hapticTick(if (targetBlock?.folder?.pinned == true) pinnedBox else tabRecycler)
    }
    if (shelfChanged && drag.shelfInsertIdx != null && nextShelf != null) {
        hapticTick(pinnedBox)
    }
    if (flowChanged && drag.flowInsertIdx != null && nextFlow != null) {
        hapticTick(tabRecycler)
    }

    if (folderChanged || shelfChanged || flowChanged) {
        drag.hoveredFolderId = nextFolderId
        drag.hoveredFolderInsertIdx = nextFolderInsertIdx
        drag.shelfInsertIdx = nextShelf
        drag.flowInsertIdx = nextFlow
        if (drag.dragTab != null) {
            applyTabDragDisplacements()
        } else {
            if (shelfChanged) {
                applySlotDisplacement(drag.shelfSlotViews, drag.shelfSlotRects, drag.shelfFromIdx, nextShelf, gridColumns = null)
            }
            if (flowChanged) {
                applySlotDisplacement(drag.flowSlotViews, drag.flowSlotRects, drag.flowFromIdx, nextFlow, gridColumns = null)
            }
        }
    }
}

internal fun screenRect(v: View): Rect {
    val loc = IntArray(2)
    v.getLocationOnScreen(loc)
    return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
}

// ---- Ghost builders --------------------------------------------------------

private fun MainActivity.tabRowFace(tab: TabData): View {
    val isActive = space.activeTab()?.id == tab.id
    val face = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, dp(4), 0)
    }
    face.addView(faviconDot(tab.url))
    face.addView(TextView(this).apply {
        text = tab.displayTitle
        textSize = 15.5f
        setTextColor(if (isActive) textMain else muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(11), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    return face
}

private fun MainActivity.tileFace(fav: FavoriteData): View {
    val inner = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    inner.addView(favoriteGlyph(fav))
    return inner
}

private fun MainActivity.gridTileWidth(rowW: Int): Int =
    if (favBox.width > 0) (favBox.width - dp(11)) / 2 else (rowW - dp(11)) / 2

internal fun MainActivity.buildMorphGhostForTab(tab: TabData, rowW: Int): MorphGhost {
    val isActive = space.activeTab()?.id == tab.id
    val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
    val asFav = FavoriteData(tab.title.ifBlank { host }, tab.url)
    return MorphGhost(
        this,
        rowW, tabRowH, gridTileWidth(rowW), dp(64),
        tabRowFace(tab), tileFace(asFav),
        if (isActive) tileSel else rowFace, tile
    )
}

private fun MainActivity.buildMorphGhostForFav(fav: FavoriteData, tileW: Int, tileH: Int): MorphGhost {
    val rowW = if (tabRecycler.width > 0) tabRecycler.width else tileW * 2 + dp(11)
    val asTab = TabData(0L, fav.url, fav.name)
    return MorphGhost(
        this,
        rowW, tabRowH, tileW, tileH,
        tabRowFace(asTab), tileFace(fav),
        rowFace, tile
    )
}

internal fun MainActivity.morphForPoint(rawX: Float, rawY: Float): Float {
    if (drag.dragFolder != null) return 0f
    if (!isFavBoxInitialized() || favBox.width == 0) return 0f
    val r = screenRect(favBox)
    if (r.contains(rawX.toInt(), rawY.toInt())) return 1f
    val dx = when {
        rawX < r.left -> r.left - rawX
        rawX > r.right -> rawX - r.right
        else -> 0f
    }
    val dy = when {
        rawY < r.top -> r.top - rawY
        rawY > r.bottom -> rawY - r.bottom
        else -> 0f
    }
    val dist = sqrt(dx * dx + dy * dy)
    return (1f - dist / dpF(40)).coerceIn(0f, 1f)
}

// ---- Drag lifecycle: Tabs --------------------------------------------------

internal fun MainActivity.beginTabDrag(face: View, tab: TabData, downRawX: Float, downRawY: Float) {
    // Row hierarchy is: wrap (FrameLayout, holds folderBar) -> swipeArea (FrameLayout) -> face.
    val swipeArea = face.parent as? View ?: return
    val wrap = swipeArea.parent as? View ?: swipeArea
    drag.ghostDragActive = true
    hapticTick(wrap)
    wrap.parent?.requestDisallowInterceptTouchEvent(true)
    wrap.scaleX = 1f; wrap.scaleY = 1f
    val rootLoc = IntArray(2)
    root.getLocationOnScreen(rootLoc)
    drag.dragRootX = rootLoc[0]; drag.dragRootY = rootLoc[1]
    val loc = IntArray(2)
    wrap.getLocationOnScreen(loc)
    val rowW = wrap.width.coerceAtLeast(dp(180))
    val rowH = wrap.height.coerceAtLeast(tabRowH)
    drag.dragGrabFracX = ((downRawX - loc[0]) / rowW).coerceIn(0f, 1f)
    drag.dragGrabFracY = ((downRawY - loc[1]) / rowH).coerceIn(0f, 1f)

    captureFavSlots(null)
    captureShelfSlots(if (tab.pinned && tab.folderId == null) tab else null)
    captureFlowSlots(if (!tab.pinned && tab.folderId == null) tab else null)
    captureTabFolderSlots(tab)

    val ghost = buildMorphGhostForTab(tab, rowW)
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(rowW, tabRowH))

    positionDragGhost(downRawX, downRawY)
    wrap.alpha = 0.0f
    drag.dragSource = wrap
    drag.dragTab = tab
    drag.dragFav = null
    drag.dragFolder = null
    drag.dragZones = buildTabZones(tab)
    drag.dragZone = null
}

private fun MainActivity.buildTabZones(tab: TabData): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    // Other folders (header pill + all expanded children as one atomic drop block)
    // come first so hovering or dropping onto a folder never splits its vertical bar.
    // The tab's own folder is excluded so it can be reordered inside or dragged out.
    for (block in collectPinnedFolderBlocks() + collectFlowFolderBlocks()) {
        if (block.folder.id == tab.folderId) continue
        zones += DropZone(block.rect, DropZoneKind.FOLDER, block.folder, block.headerView)
    }
    if (isFavBoxInitialized() && favBox.isAttachedToWindow) {
        zones += DropZone(screenRect(favBox), DropZoneKind.FAV, null, favBox)
    }
    shelfUnfiledDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.SHELF, null, pinnedBox)
    }
    flowUnfiledDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.LIST, null, tabScrollWrap)
    }
    return zones
}

// ---- Drag lifecycle: Folders -----------------------------------------------

internal fun MainActivity.beginFolderDrag(row: View, folder: FolderData, downRawX: Float, downRawY: Float) {
    drag.ghostDragActive = true
    hapticTick(row)
    row.parent?.requestDisallowInterceptTouchEvent(true)
    val rootLoc = IntArray(2)
    root.getLocationOnScreen(rootLoc)
    drag.dragRootX = rootLoc[0]; drag.dragRootY = rootLoc[1]
    val loc = IntArray(2)
    row.getLocationOnScreen(loc)
    val w = row.width.coerceAtLeast(dp(180))
    val h = row.height.coerceAtLeast(tabRowH)
    drag.dragGrabFracX = ((downRawX - loc[0]) / w).coerceIn(0f, 1f)
    drag.dragGrabFracY = ((downRawY - loc[1]) / h).coerceIn(0f, 1f)
    val pillFace = buildFolderPillFace(folder, showCount = true)
    val ghost = MorphGhost(
        this,
        w, h, w, h,
        pillFace, View(this),
        ThemePaletteFactory.withAlpha(rowFace, 0xCC), ThemePaletteFactory.withAlpha(rowFace, 0xCC)
    )
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(w, h))
    captureFolderDragSlots(folder)
    drag.dragSource = row
    drag.dragTab = null
    drag.dragFav = null
    drag.dragFolder = folder
    drag.dragZones = buildFolderZones()
    drag.dragZone = null
    positionDragGhost(downRawX, downRawY)
    row.alpha = 0f
    drag.draggedFolderChildViews.forEach { it.alpha = 0f }
}

private fun MainActivity.buildFolderZones(): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    if (isPinnedBoxInitialized() && pinnedBox.isAttachedToWindow && pinnedBox.visibility == View.VISIBLE) {
        val shelfRect = screenRect(pinnedBox)
        if (shelfRect.height() == 0) shelfRect.bottom = shelfRect.top + tabRowH
        zones += DropZone(shelfRect, DropZoneKind.SHELF, null, pinnedBox)
    }
    if (isTabScrollWrapInitialized() && tabScrollWrap.isAttachedToWindow) {
        zones += DropZone(screenRect(tabScrollWrap), DropZoneKind.LIST, null, tabScrollWrap)
    }
    return zones
}

internal fun MainActivity.installFolderDrag(row: View, resolveFolder: () -> FolderData?, claimParentOnDown: Boolean) {
    var downRawX = 0f
    var downRawY = 0f
    var dragging = false

    row.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastTouchRawX = ev.rawX
                lastTouchRawY = ev.rawY
                dragging = false
                if (claimParentOnDown) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeSheetOverlay != null || (dragInProgress && !dragging)) {
                    return@setOnTouchListener false
                }
                lastTouchRawX = ev.rawX
                lastTouchRawY = ev.rawY
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                when {
                    dragging -> {
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    abs(dy) > dpF(6) && abs(dy) > abs(dx) -> {
                        val folder = resolveFolder() ?: return@setOnTouchListener false
                        dragging = true
                        v.cancelLongPress()
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        beginFolderDrag(v, folder, downRawX, downRawY)
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    else -> false
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                    endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                    true
                } else false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    cancelDrag()
                    true
                } else false
            }
            else -> false
        }
    }
}

// ---- Drag lifecycle: Favorites ---------------------------------------------

private fun MainActivity.beginFavDrag(tile: View, fav: FavoriteData, downRawX: Float, downRawY: Float) {
    drag.ghostDragActive = true
    hapticTick(tile)
    tile.parent?.requestDisallowInterceptTouchEvent(true)
    tile.scaleX = 1f; tile.scaleY = 1f
    val rootLoc = IntArray(2)
    root.getLocationOnScreen(rootLoc)
    drag.dragRootX = rootLoc[0]; drag.dragRootY = rootLoc[1]
    val loc = IntArray(2)
    tile.getLocationOnScreen(loc)
    drag.dragGrabFracX = if (tile.width > 0) ((downRawX - loc[0]) / tile.width).coerceIn(0f, 1f) else 0.5f
    drag.dragGrabFracY = if (tile.height > 0) ((downRawY - loc[1]) / tile.height).coerceIn(0f, 1f) else 0.5f
    val ghost = buildMorphGhostForFav(fav, tile.width, tile.height)
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(tile.width, tile.height))
    captureFavSlots(fav)
    captureShelfSlots(null)
    captureFlowSlots(null)
    positionDragGhost(downRawX, downRawY)
    tile.alpha = 0.0f
    drag.dragSource = tile
    drag.dragFav = fav
    drag.dragTab = null
    drag.dragFolder = null
    drag.dragZones = buildFavZones(fav)
    drag.dragZone = null
}

private fun MainActivity.buildFavZones(dragged: FavoriteData): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    for (block in collectPinnedFolderBlocks() + collectFlowFolderBlocks()) {
        zones += DropZone(block.rect, DropZoneKind.FOLDER, block.folder, block.headerView)
    }
    for (i in 0 until favBox.childCount) {
        val rowBox = favBox.getChildAt(i) as? LinearLayout ?: continue
        for (j in 0 until rowBox.childCount) {
            val v = rowBox.getChildAt(j)
            val f = v.tag as? FavoriteData ?: continue
            if (f === dragged) continue
            zones += DropZone(screenRect(v), DropZoneKind.TILE, null, v, f)
        }
    }
    shelfUnfiledDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.SHELF, null, pinnedBox)
    }
    flowUnfiledDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.LIST, null, tabScrollWrap)
    }
    return zones
}

internal fun MainActivity.installFavDrag(tile: View, fav: FavoriteData) {
    var downRawX = 0f
    var downRawY = 0f
    var armed = false
    var dragging = false
    var dragFromPress = false

    tile.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX; downRawY = ev.rawY
                armed = false; dragging = false; dragFromPress = false
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeSheetOverlay != null || (dragInProgress && !dragging)) {
                    return@setOnTouchListener false
                }
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                when {
                    dragging -> {
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    abs(dx) > dpF(6) || abs(dy) > dpF(6) -> {
                        dragging = true
                        dragFromPress = armed
                        tile.cancelLongPress()
                        beginFavDrag(tile, fav, downRawX, downRawY)
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    else -> false
                }
            }
            MotionEvent.ACTION_UP -> {
                when {
                    dragging -> {
                        dragging = false; armed = false
                        val movedFar = abs(ev.rawX - downRawX) > dpF(12) ||
                            abs(ev.rawY - downRawY) > dpF(12)
                        if (!dragFromPress && !movedFar &&
                            zoneAt(ev.rawX, ev.rawY) == null
                        ) {
                            cancelDrag()
                        } else {
                            endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                        }
                        true
                    }
                    armed -> {
                        armed = false
                        tile.scaleX = 1f; tile.scaleY = 1f
                        true
                    }
                    else -> false
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                tile.scaleX = 1f; tile.scaleY = 1f
                if (dragging) {
                    dragging = false
                    cancelDrag()
                }
                armed = false
                false
            }
            else -> false
        }
    }
}

// ---- Move / Highlight / Cleanup --------------------------------------------

private fun MainActivity.positionDragGhost(rawX: Float, rawY: Float) {
    val ghost = drag.dragGhost ?: return
    ghost.applyMorph(morphForPoint(rawX, rawY))
    ghost.x = rawX - drag.dragRootX - drag.dragGrabFracX * ghost.morphW
    ghost.y = rawY - drag.dragRootY - drag.dragGrabFracY * ghost.morphH
}

internal fun MainActivity.dragMove(rawX: Float, rawY: Float) {
    positionDragGhost(rawX, rawY)
    updateCrossAreaDisplacement(rawX, rawY)
    updateDragZone(rawX, rawY)
}

private fun MainActivity.zoneAt(rawX: Float, rawY: Float): DropZone? {
    val adjY = rawY - favExpansionOffsetY()
    return drag.dragZones.firstOrNull { z ->
        val y = if (z.kind == DropZoneKind.FAV || z.kind == DropZoneKind.TILE) rawY else adjY
        z.rect.contains(rawX.toInt(), y.toInt())
    }
}

private fun MainActivity.updateDragZone(rawX: Float, rawY: Float) {
    val zone = zoneAt(rawX, rawY)
    if (zone === drag.dragZone) return
    clearDragHighlight()
    drag.dragZone = zone
    if (zone == null) return
    when (zone.kind) {
        DropZoneKind.FAV, DropZoneKind.TILE -> Unit
        DropZoneKind.FOLDER -> {
            val folder = zone.folder ?: return
            val hasChildren = !drag.targetFolderChildRects[folder.id].isNullOrEmpty()
            if (hasChildren) return
            val header = zone.view ?: return
            header.background = rounded(tileSel, 10)
            drag.dragHighlightRestore = { header.background = null }
        }
        DropZoneKind.LIST -> {
            val isEmptyList = if (drag.dragFolder != null) {
                drag.flowFolderBlocks.isEmpty() && drag.flowUnfiledViewsForFolder.isEmpty()
            } else {
                drag.flowSlotViews.isEmpty() && !drag.flowHasFolders
            }
            if (isEmptyList) {
                tabScrollWrap.background =
                    rounded(Color.argb(0x20, 0x5B, 0x8C, 0xFF), 12, accent, 2)
                drag.dragHighlightRestore = { tabScrollWrap.background = null }
            }
        }
        DropZoneKind.SHELF -> {
            val isEmptyShelf = if (drag.dragFolder != null) {
                drag.shelfFolderBlocks.isEmpty() && drag.shelfUnfiledViewsForFolder.isEmpty()
            } else {
                drag.shelfSlotViews.isEmpty() && !drag.shelfHasFolders
            }
            if (isEmptyShelf) {
                pinnedBox.background = rounded(tileSel, 10, accent, 2)
                drag.dragHighlightRestore = { pinnedBox.background = null }
            }
        }
    }
}

private fun MainActivity.clearDragHighlight() {
    drag.dragHighlightRestore?.invoke()
    drag.dragHighlightRestore = null
}

private fun MainActivity.cleanupDragViews() {
    drag.ghostDragActive = false
    clearDragHighlight()
    resetAllDisplacements()
    drag.dragGhost?.let { root.removeView(it) }
    drag.dragGhost = null
    drag.dragSource?.alpha = 1f
    drag.dragSource = null
    drag.draggedFolderChildViews.forEach { it.alpha = 1f }
    drag.draggedFolderChildViews = emptyList()
    drag.dragTab = null
    drag.dragFav = null
    drag.dragFolder = null
    drag.dragZones = emptyList()
    drag.dragZone = null
}

internal fun MainActivity.cancelDrag() {
    cleanupDragViews()
}

// ---- Drop execution --------------------------------------------------------

internal fun MainActivity.endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
    val zone = zoneAt(rawX, rawY)
    val tab = drag.dragTab
    val fav = drag.dragFav
    val folder = drag.dragFolder

    val favTargetIdx = drag.favInsertIdx
    val shelfTargetIdx = drag.shelfInsertIdx
    val flowTargetIdx = drag.flowInsertIdx
    val hoveredFolderId = drag.hoveredFolderId
    val hoveredFolderInsertIdx = drag.hoveredFolderInsertIdx
    val hoveredFolderSnapshot = hoveredFolderId?.let { drag.targetFolderChildTabs[it]?.toList() } ?: emptyList()
    val zoneFolderSnapshot = zone?.folder?.id?.let { drag.targetFolderChildTabs[it]?.toList() } ?: emptyList()
    val hoveredFolderObj = hoveredFolderId?.let { fid ->
        drag.targetFolderBlocks.firstOrNull { it.folder.id == fid }?.folder
    }
    val shelfSnapshot = drag.shelfSlotTabs.toList()
    val flowSnapshot = drag.flowSlotTabs.toList()

    val shelfFolderTargetIdx = drag.shelfFolderInsertIdx
    val flowFolderTargetIdx = drag.flowFolderInsertIdx
    val shelfFolderSnapshot = drag.shelfFolderBlocks.map { it.folder }
    val flowFolderSnapshot = drag.flowFolderBlocks.map { it.folder }

    val moved = abs(rawX - startRawX) > dpF(12) || abs(rawY - startRawY) > dpF(12)
    cleanupDragViews()

    when {
        // 1. Folder drags
        folder != null && shelfFolderTargetIdx != null -> {
            executeFolderSlotDrop(folder, newPinned = true, targetIdx = shelfFolderTargetIdx, sectionFolders = shelfFolderSnapshot)
        }
        folder != null && flowFolderTargetIdx != null -> {
            executeFolderSlotDrop(folder, newPinned = false, targetIdx = flowFolderTargetIdx, sectionFolders = flowFolderSnapshot)
        }
        folder != null && zone != null -> {
            executeFolderFallbackDrop(folder, zone)
        }

        // 2. Tab drags
        tab != null && favTargetIdx != null -> {
            executeTabToFav(tab, favTargetIdx)
        }
        tab != null && hoveredFolderObj != null && hoveredFolderInsertIdx != null -> {
            executeTabToFolderAt(tab, hoveredFolderObj, hoveredFolderInsertIdx, hoveredFolderSnapshot)
        }
        tab != null && zone?.kind == DropZoneKind.FOLDER && zone.folder != null -> {
            executeTabToFolderAt(tab, zone.folder, zoneFolderSnapshot.size, zoneFolderSnapshot)
        }
        tab != null && shelfTargetIdx != null -> {
            executeTabToUnfiledShelf(tab, shelfTargetIdx, shelfSnapshot)
        }
        tab != null && flowTargetIdx != null -> {
            executeTabToUnfiledFlow(tab, flowTargetIdx, flowSnapshot)
        }
        tab != null && zone?.kind == DropZoneKind.SHELF -> {
            executeTabToUnfiledShelf(tab, shelfSnapshot.size, shelfSnapshot)
        }
        tab != null && zone?.kind == DropZoneKind.LIST -> {
            executeTabToUnfiledFlow(tab, flowSnapshot.size, flowSnapshot)
        }

        // 3. Favorite tile drags
        fav != null && zone?.kind == DropZoneKind.FOLDER && zone.folder != null -> {
            executeTileToFolder(fav, zone.folder)
        }
        fav != null && shelfTargetIdx != null -> {
            executeTileToShelf(fav, shelfTargetIdx)
        }
        fav != null && zone?.kind == DropZoneKind.SHELF -> {
            executeTileToShelf(fav, shelfTargetIdx)
        }
        fav != null && favTargetIdx != null && moved -> {
            executeTileReorder(fav, favTargetIdx)
        }
        fav != null && zone?.kind == DropZoneKind.TILE && zone.favItem != null -> {
            val anchorIdx = state.favorites.indexOf(zone.favItem)
            if (anchorIdx >= 0) executeTileReorder(fav, anchorIdx)
        }
        fav != null && zone != null -> {
            state.favorites.remove(fav)
            saveState()
            addTabWithUrl(fav.url, fav.name)
        }

        else -> Unit
    }
}

private fun MainActivity.executeTabToFav(tab: TabData, favTargetIdx: Int?) {
    if (state.favorites.none { it.url == tab.url }) {
        val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
        val entry = FavoriteData(tab.title.ifBlank { host }, tab.url)
        val pos = (favTargetIdx ?: state.favorites.size).coerceIn(0, state.favorites.size)
        state.favorites.add(pos, entry)
    }
    saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTabToFolderAt(
    tab: TabData,
    folder: FolderData,
    targetIdx: Int,
    folderSnapshot: List<TabData>
) {
    val sp = space
    val wasPinned = tab.pinned
    val wasFolderId = tab.folderId
    tab.pinned = folder.pinned
    tab.folderId = folder.id

    val remaining = folderSnapshot.filter { it.id != tab.id }.toMutableList()
    val pos = targetIdx.coerceIn(0, remaining.size)
    remaining.add(pos, tab)

    // Keep any offscreen/hidden tabs in the same folder right after the visible slice.
    val placedIds = remaining.mapTo(HashSet()) { it.id }
    val extraInFolder = sp.tabs.filter {
        it.folderId == folder.id && it.pinned == folder.pinned && it.id !in placedIds
    }
    val reorderedFolderTabs = remaining + extraInFolder
    val folderTabIds = reorderedFolderTabs.mapTo(HashSet()) { it.id }

    // Replace in-place at the first index where this folder's tabs appear (or append if empty).
    val firstIdx = sp.tabs.indexOfFirst { it.id in folderTabIds }
    val others = sp.tabs.filter { it.id !in folderTabIds }.toMutableList()
    val insertAt = if (firstIdx >= 0) firstIdx.coerceIn(0, others.size) else others.size
    others.addAll(insertAt, reorderedFolderTabs)

    val unchanged = wasPinned == folder.pinned &&
        wasFolderId == folder.id &&
        others.map { it.id } == sp.tabs.map { it.id }
    if (!unchanged) {
        sp.tabs.clear()
        sp.tabs.addAll(others)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeTabToUnfiledShelf(
    tab: TabData,
    targetIdx: Int,
    shelfSnapshot: List<TabData>
) {
    val sp = space
    val wasPinned = tab.pinned
    val wasFolderId = tab.folderId
    tab.pinned = true
    tab.folderId = null

    val remainingUnfiled = shelfSnapshot.filter { it.id != tab.id }.toMutableList()
    val pos = targetIdx.coerceIn(0, remainingUnfiled.size)
    remainingUnfiled.add(pos, tab)

    val unfiledIds = remainingUnfiled.mapTo(HashSet()) { it.id }
    val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null && it.id != tab.id }
    val otherUnfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null && it.id !in unfiledIds }
    val unpinnedTabs = sp.tabs.filter { !it.pinned && it.id != tab.id }

    val newTabs = mutableListOf<TabData>()
    newTabs += pinnedFolderTabs
    newTabs += remainingUnfiled
    newTabs += otherUnfiledPinned
    newTabs += unpinnedTabs

    val unchanged = wasPinned && wasFolderId == null && newTabs.map { it.id } == sp.tabs.map { it.id }
    if (!unchanged) {
        sp.tabs.clear()
        sp.tabs.addAll(newTabs)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeTabToUnfiledFlow(
    tab: TabData,
    targetIdx: Int,
    flowSnapshot: List<TabData>
) {
    val sp = space
    val wasPinned = tab.pinned
    val wasFolderId = tab.folderId
    tab.pinned = false
    tab.folderId = null

    val remainingUnfiled = flowSnapshot.filter { it.id != tab.id }.toMutableList()
    val pos = targetIdx.coerceIn(0, remainingUnfiled.size)
    remainingUnfiled.add(pos, tab)

    val unfiledIds = remainingUnfiled.mapTo(HashSet()) { it.id }
    val pinnedTabs = sp.tabs.filter { it.pinned && it.id != tab.id }
    val flowFolderTabs = sp.tabs.filter { !it.pinned && it.folderId != null && it.id != tab.id }
    val otherUnfiledFlow = sp.tabs.filter { !it.pinned && it.folderId == null && it.id !in unfiledIds }

    val newTabs = mutableListOf<TabData>()
    newTabs += pinnedTabs
    newTabs += flowFolderTabs
    newTabs += remainingUnfiled
    newTabs += otherUnfiledFlow

    val unchanged = !wasPinned && wasFolderId == null && newTabs.map { it.id } == sp.tabs.map { it.id }
    if (!unchanged) {
        sp.tabs.clear()
        sp.tabs.addAll(newTabs)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeFolderSlotDrop(
    folder: FolderData,
    newPinned: Boolean,
    targetIdx: Int,
    sectionFolders: List<FolderData>
) {
    val sp = space
    val fromPinned = folder.pinned
    folder.pinned = newPinned
    sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = newPinned }

    val remainingFolders = sectionFolders
        .filter { it.id != folder.id }
        .toMutableList()
    val insertOrderIdx = targetIdx.coerceIn(0, remainingFolders.size)
    remainingFolders.add(insertOrderIdx, folder)

    val otherSection = sp.folders.filter { it.id != folder.id && it.pinned != newPinned }
    val newAllFolders = mutableListOf<FolderData>()
    if (newPinned) {
        newAllFolders += remainingFolders
        newAllFolders += otherSection
    } else {
        newAllFolders += otherSection
        newAllFolders += remainingFolders
    }
    // Preserve any folders not visible in the viewport snapshot.
    val placedIds = newAllFolders.mapTo(HashSet()) { it.id }
    newAllFolders += sp.folders.filter { it.id !in placedIds }

    val unchanged = fromPinned == newPinned && newAllFolders.map { it.id } == sp.folders.map { it.id }
    if (!unchanged) {
        sp.folders.clear()
        sp.folders.addAll(newAllFolders)
        saveState()
    }
    refreshSidebarDynamic()
}

private fun MainActivity.executeFolderFallbackDrop(folder: FolderData, zone: DropZone) {
    val sp = space
    when (zone.kind) {
        DropZoneKind.SHELF -> {
            if (!folder.pinned) {
                folder.pinned = true
                sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = true }
                sp.folders.remove(folder)
                sp.folders += folder
                saveState()
                refreshSidebarDynamic()
            }
        }
        DropZoneKind.LIST -> {
            if (folder.pinned) {
                folder.pinned = false
                sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = false }
                sp.folders.remove(folder)
                val firstFlowIdx = sp.folders.indexOfFirst { !it.pinned }
                if (firstFlowIdx < 0) sp.folders += folder else sp.folders.add(firstFlowIdx, folder)
                saveState()
                refreshSidebarDynamic()
            }
        }
        else -> Unit
    }
}

private fun MainActivity.executeTileReorder(fav: FavoriteData, targetIndex: Int) {
    val from = state.favorites.indexOf(fav)
    if (from < 0) return
    val dest = targetIndex.coerceIn(0, state.favorites.lastIndex)
    if (from == dest) return
    state.favorites.removeAt(from)
    state.favorites.add(dest, fav)
    saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTileToFolder(fav: FavoriteData, folder: FolderData) {
    val sp = space
    val existing = sp.tabs.firstOrNull { it.url == fav.url }
    if (existing != null) {
        sp.tabs.remove(existing)
        existing.pinned = folder.pinned
        existing.folderId = folder.id
        sp.tabs += existing
    } else {
        val tab = TabData(
            state.newId(),
            fav.url,
            fav.name,
            pinned = folder.pinned,
            folderId = folder.id
        )
        sp.tabs += tab
        if (sp.activeTab() == null) sp.activeTabId = tab.id
    }
    state.favorites.remove(fav)
    saveState()
    refreshSidebarDynamic()
}

private fun MainActivity.executeTileToShelf(fav: FavoriteData, insertIndex: Int? = null) {
    val sp = space
    val existing = sp.tabs.firstOrNull { it.url == fav.url }
    when {
        existing != null && existing.pinned -> Unit
        existing != null -> {
            existing.pinned = true
            existing.folderId = null
            state.favorites.remove(fav)
            if (insertIndex != null) {
                val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null && it.id != existing.id }
                val unfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null && it.id != existing.id }.toMutableList()
                unfiledPinned.add(insertIndex.coerceIn(0, unfiledPinned.size), existing)
                val rest = sp.tabs.filter { !it.pinned }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedFolderTabs)
                sp.tabs.addAll(unfiledPinned)
                sp.tabs.addAll(rest)
            }
        }
        else -> {
            val tab = TabData(state.newId(), fav.url, fav.name, pinned = true)
            val pinnedFolderTabs = sp.tabs.filter { it.pinned && it.folderId != null }
            val unfiledPinned = sp.tabs.filter { it.pinned && it.folderId == null }.toMutableList()
            val pos = (insertIndex ?: unfiledPinned.size).coerceIn(0, unfiledPinned.size)
            unfiledPinned.add(pos, tab)
            val rest = sp.tabs.filter { !it.pinned }
            sp.tabs.clear()
            sp.tabs.addAll(pinnedFolderTabs)
            sp.tabs.addAll(unfiledPinned)
            sp.tabs.addAll(rest)
            if (sp.activeTab() == null) sp.activeTabId = tab.id
            state.favorites.remove(fav)
        }
    }
    saveState()
    refreshSidebarDynamic()
}
