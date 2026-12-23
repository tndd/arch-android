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
    ROW,
    FOLDER,
    LIST,
    TILE,
    SHELF
}

internal class DropZone(
    val rect: Rect,
    val kind: DropZoneKind,
    val folder: FolderData?,
    val rowTab: TabData?,
    val view: View?,
    val favItem: FavoriteData? = null
)

internal class DragDropState {
    var dragGhost: MorphGhost? = null
    var dragSource: View? = null
    var ghostDragActive = false
    var dragTab: TabData? = null
    var dragFav: FavoriteData? = null
    var dragFolder: FolderData? = null
    var draggedFolderChildViews: List<View> = emptyList()
    var dragGrabFracX = 0f
    var dragGrabFracY = 0f
    var dragRootX = 0
    var dragRootY = 0
    var dragZones: List<DropZone> = emptyList()
    var dragZone: DropZone? = null
    var dragHighlightRestore: (() -> Unit)? = null

    var favSlotViews: List<View> = emptyList()
    var favSlotRects: List<Rect> = emptyList()
    var favFromIdx: Int? = null
    var favInsertIdx: Int? = null
    var favBaseHeight: Int = 0
    var favExpandedExtraRows: Int = 0
    var favHeightAnimator: ValueAnimator? = null

    var shelfSlotViews: List<View> = emptyList()
    var shelfSlotRects: List<Rect> = emptyList()
    var shelfSlotFolders: List<FolderData?> = emptyList()
    var shelfFromIdx: Int? = null
    var shelfInsertIdx: Int? = null

    var flowSlotViews: List<View> = emptyList()
    var flowSlotRects: List<Rect> = emptyList()
    var flowSlotTabs: List<TabData> = emptyList()
    var flowSlotFolders: List<FolderData?> = emptyList()
    var flowFromIdx: Int? = null
    var flowInsertIdx: Int? = null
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
        // Above the sidebar (10dp) and full-screen pages (12dp).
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
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    var from: Int? = null
    if (isPinnedBoxInitialized()) {
        val pinned = space.tabs.filter { it.pinned && it.folderId == null && !state.isFavoriteUrl(it.url) }
        val unfiledViews = mutableListOf<View>()
        for (i in 0 until pinnedBox.childCount) {
            val v = pinnedBox.getChildAt(i)
            if (v.tag is TabData) unfiledViews += v
        }
        val count = minOf(unfiledViews.size, pinned.size)
        for (i in 0 until count) {
            val v = unfiledViews[i]
            if (dragged != null && pinned[i].id == dragged.id) from = i
            views += v
            rects += screenRect(v)
        }
    }
    drag.shelfSlotViews = views
    drag.shelfSlotRects = rects
    drag.shelfSlotFolders = emptyList()
    drag.shelfFromIdx = from
    drag.shelfInsertIdx = null
}

internal fun MainActivity.captureShelfSlotsForFolder(dragged: FolderData) {
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    val folders = mutableListOf<FolderData?>()
    val childViews = mutableListOf<View>()
    var from: Int? = null
    if (isPinnedBoxInitialized()) {
        for (i in 0 until pinnedBox.childCount) {
            val v = pinnedBox.getChildAt(i)
            when (val tag = v.tag) {
                is FolderData -> {
                    if (tag.id == dragged.id) from = views.size
                    views += v
                    rects += screenRect(v)
                    folders += tag
                }
                is TabData -> {
                    if (tag.folderId == dragged.id) {
                        childViews += v
                    } else if (tag.folderId == null) {
                        views += v
                        rects += screenRect(v)
                        folders += null
                    }
                }
            }
        }
    }
    drag.shelfSlotViews = views
    drag.shelfSlotRects = rects
    drag.shelfSlotFolders = folders
    drag.shelfFromIdx = from
    drag.shelfInsertIdx = null
    drag.draggedFolderChildViews = drag.draggedFolderChildViews + childViews
}

internal fun MainActivity.captureFlowSlots(dragged: TabData? = null) {
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    val tabs = mutableListOf<TabData>()
    var from: Int? = null
    if (isTabRecyclerInitialized()) {
        val pairs = mutableListOf<Triple<View, Rect, TabData>>()
        for (i in 0 until tabRecycler.childCount) {
            val child = tabRecycler.getChildAt(i)
            val holder = tabRecycler.getChildViewHolder(child) as? MainActivity.TabRowHolder ?: continue
            val t = holder.tab ?: continue
            pairs += Triple(child, screenRect(child), t)
        }
        pairs.sortBy { it.second.top }
        for ((v, r, t) in pairs) {
            if (dragged != null && t.id == dragged.id) from = views.size
            views += v
            rects += r
            tabs += t
        }
    }
    drag.flowSlotViews = views
    drag.flowSlotRects = rects
    drag.flowSlotTabs = tabs
    drag.flowSlotFolders = emptyList()
    drag.flowFromIdx = from
    drag.flowInsertIdx = null
}

internal fun MainActivity.captureFlowSlotsForFolder(dragged: FolderData) {
    val views = mutableListOf<View>()
    val rects = mutableListOf<Rect>()
    val folders = mutableListOf<FolderData?>()
    val childViews = mutableListOf<View>()
    var from: Int? = null
    if (isTabRecyclerInitialized()) {
        val pairs = mutableListOf<Triple<View, Rect, FolderData?>>()
        for (i in 0 until tabRecycler.childCount) {
            val child = tabRecycler.getChildAt(i)
            when (val holder = tabRecycler.getChildViewHolder(child)) {
                is MainActivity.FolderRowHolder -> {
                    val f = holder.folder ?: continue
                    pairs += Triple(child, screenRect(child), f)
                }
                is MainActivity.TabRowHolder -> {
                    val t = holder.tab ?: continue
                    if (t.folderId == dragged.id) {
                        childViews += child
                    } else if (t.folderId == null) {
                        pairs += Triple(child, screenRect(child), null)
                    }
                }
            }
        }
        pairs.sortBy { it.second.top }
        for ((v, r, f) in pairs) {
            if (f != null && f.id == dragged.id) from = views.size
            views += v
            rects += r
            folders += f
        }
    }
    drag.flowSlotViews = views
    drag.flowSlotRects = rects
    drag.flowSlotTabs = emptyList()
    drag.flowSlotFolders = folders
    drag.flowFromIdx = from
    drag.flowInsertIdx = null
    drag.draggedFolderChildViews = drag.draggedFolderChildViews + childViews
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
    gridColumns: Int?
) {
    val count = minOf(views.size, rects.size)
    for (i in 0 until count) {
        if (fromIdx != null && i == fromIdx) continue
        val v = views[i]
        val targetIdx = when {
            insertIdx == null -> i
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
    drag.favSlotViews = emptyList(); drag.favSlotRects = emptyList()
    drag.favFromIdx = null; drag.favInsertIdx = null
    drag.shelfSlotViews = emptyList(); drag.shelfSlotRects = emptyList()
    drag.shelfSlotFolders = emptyList()
    drag.shelfFromIdx = null; drag.shelfInsertIdx = null
    drag.flowSlotViews = emptyList(); drag.flowSlotRects = emptyList()
    drag.flowSlotTabs = emptyList(); drag.flowSlotFolders = emptyList()
    drag.flowFromIdx = null; drag.flowInsertIdx = null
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
        return
    }
    val anim = ValueAnimator.ofInt(startH, targetH).apply {
        duration = 140L
        addUpdateListener { va ->
            val lp = favBox.layoutParams ?: return@addUpdateListener
            lp.height = va.animatedValue as Int
            favBox.layoutParams = lp
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (drag.favHeightAnimator === animation && extraRows == 0) {
                    val lp = favBox.layoutParams ?: return
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    favBox.layoutParams = lp
                }
            }
        })
    }
    drag.favHeightAnimator = anim
    anim.start()
}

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

private fun MainActivity.shelfInsertIndexAt(rawX: Float, rawY: Float): Int? {
    if (!isPinnedBoxInitialized() || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) return null
    val r = screenRect(pinnedBox)
    if (r.height() == 0) r.bottom = r.top + tabRowH
    if (!r.contains(rawX.toInt(), rawY.toInt())) return null
    val n = drag.shelfSlotRects.size
    if (n == 0) return 0
    if (drag.shelfFromIdx != null) {
        for (i in 0 until n) {
            if (rawY < drag.shelfSlotRects[i].bottom) return i
        }
        return n - 1
    }
    for (i in 0 until n) {
        if (rawY < drag.shelfSlotRects[i].centerY()) return i
    }
    return n
}

private fun MainActivity.flowInsertIndexAt(rawX: Float, rawY: Float): Int? {
    if (!isTabScrollWrapInitialized() || !tabScrollWrap.isAttachedToWindow) return null
    if (!screenRect(tabScrollWrap).contains(rawX.toInt(), rawY.toInt())) return null
    val n = drag.flowSlotRects.size
    if (n == 0) return 0
    if (drag.flowFromIdx != null) {
        for (i in 0 until n) {
            if (rawY < drag.flowSlotRects[i].bottom) return i
        }
        return n - 1
    }
    for (i in 0 until n) {
        if (rawY < drag.flowSlotRects[i].centerY()) return i
    }
    return n
}

internal fun MainActivity.updateCrossAreaDisplacement(rawX: Float, rawY: Float) {
    if (drag.dragFolder == null) {
        val nextFav = favInsertIndexAt(rawX, rawY)
        if (nextFav != drag.favInsertIdx) {
            if (drag.favInsertIdx != null && nextFav != null) hapticTick(favBox)
            drag.favInsertIdx = nextFav
            updateFavGridExpansion(nextFav)
            applySlotDisplacement(drag.favSlotViews, drag.favSlotRects, drag.favFromIdx, nextFav, gridColumns = 2)
        }
    }
    val nextShelf = shelfInsertIndexAt(rawX, rawY)
    if (nextShelf != drag.shelfInsertIdx) {
        if (drag.shelfInsertIdx != null && nextShelf != null) hapticTick(pinnedBox)
        drag.shelfInsertIdx = nextShelf
        applySlotDisplacement(drag.shelfSlotViews, drag.shelfSlotRects, drag.shelfFromIdx, nextShelf, gridColumns = null)
    }
    if (drag.ghostDragActive) {
        val nextFlow = flowInsertIndexAt(rawX, rawY)
        if (nextFlow != drag.flowInsertIdx) {
            if (drag.flowInsertIdx != null && nextFlow != null) hapticTick(tabRecycler)
            drag.flowInsertIdx = nextFlow
            applySlotDisplacement(drag.flowSlotViews, drag.flowSlotRects, drag.flowFromIdx, nextFlow, gridColumns = null)
        }
    }
}

internal fun screenRect(v: View): Rect {
    val loc = IntArray(2)
    v.getLocationOnScreen(loc)
    return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
}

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

internal fun MainActivity.beginTabDrag(face: View, tab: TabData, downRawX: Float, downRawY: Float) {
    val wrap = face.parent as? View ?: return
    drag.ghostDragActive = true
    hapticTick(wrap)
    face.parent?.requestDisallowInterceptTouchEvent(true)
    wrap.scaleX = 1f; wrap.scaleY = 1f
    val rootLoc = IntArray(2)
    root.getLocationOnScreen(rootLoc)
    drag.dragRootX = rootLoc[0]; drag.dragRootY = rootLoc[1]
    val loc = IntArray(2)
    wrap.getLocationOnScreen(loc)
    drag.dragGrabFracX = if (wrap.width > 0) (downRawX - loc[0]) / wrap.width else 0.5f
    drag.dragGrabFracY = if (wrap.height > 0) (downRawY - loc[1]) / wrap.height else 0.5f
    val ghost = buildMorphGhostForTab(tab, wrap.width)
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(wrap.width, tabRowH))
    captureFavSlots(null)
    captureShelfSlots(if (tab.pinned) tab else null)
    captureFlowSlots(if (!tab.pinned) tab else null)
    positionDragGhost(downRawX, downRawY)
    wrap.alpha = 0.0f
    drag.dragSource = wrap
    drag.dragTab = tab
    drag.dragFav = null
    drag.dragFolder = null
    drag.dragZones = buildTabZones(tab)
    drag.dragZone = null
}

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
    drag.dragGrabFracX = if (w > 0) (downRawX - loc[0]) / w else 0.5f
    drag.dragGrabFracY = if (h > 0) (downRawY - loc[1]) / h else 0.5f
    val pillFace = buildFolderPillFace(folder, showCount = true)
    val ghost = MorphGhost(
        this,
        w, h, w, h,
        pillFace, View(this),
        ThemePaletteFactory.withAlpha(rowFace, 0xCC), ThemePaletteFactory.withAlpha(rowFace, 0xCC)
    )
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(w, h))
    drag.draggedFolderChildViews = emptyList()
    captureShelfSlotsForFolder(folder)
    captureFlowSlotsForFolder(folder)
    drag.dragSource = row
    drag.dragTab = null
    drag.dragFav = null
    drag.dragFolder = folder
    drag.dragZones = buildFolderZones(folder)
    drag.dragZone = null
    positionDragGhost(downRawX, downRawY)
    row.alpha = 0f
    drag.draggedFolderChildViews.forEach { it.alpha = 0f }
}

private fun MainActivity.buildFolderZones(dragged: FolderData): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    for (other in space.folders) {
        if (other.id == dragged.id) continue
        val header = folderHeaderViews[other.id] ?: continue
        if (!header.isAttachedToWindow) continue
        zones += DropZone(screenRect(header), DropZoneKind.FOLDER, other, null, header)
    }
    if (isPinnedBoxInitialized() && pinnedBox.isAttachedToWindow && pinnedBox.visibility == View.VISIBLE) {
        val shelfRect = screenRect(pinnedBox)
        if (shelfRect.height() == 0) shelfRect.bottom = shelfRect.top + tabRowH
        zones += DropZone(shelfRect, DropZoneKind.SHELF, null, null, pinnedBox)
    }
    if (isTabScrollWrapInitialized() && tabScrollWrap.isAttachedToWindow) {
        zones += DropZone(screenRect(tabScrollWrap), DropZoneKind.LIST, null, null, tabScrollWrap)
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
    drag.dragGrabFracX = if (tile.width > 0) (downRawX - loc[0]) / tile.width else 0.5f
    drag.dragGrabFracY = if (tile.height > 0) (downRawY - loc[1]) / tile.height else 0.5f
    val ghost = buildMorphGhostForFav(fav, tile.width, tile.height)
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(tile.width, tile.height))
    captureFavSlots(fav)
    captureShelfSlots(null)
    captureFlowSlots()
    positionDragGhost(downRawX, downRawY)
    tile.alpha = 0.0f
    drag.dragSource = tile
    drag.dragFav = fav
    drag.dragTab = null
    drag.dragZones = buildFavZones(fav)
    drag.dragZone = null
}

private fun MainActivity.buildFavZones(dragged: FavoriteData): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    for (i in 0 until favBox.childCount) {
        val rowBox = favBox.getChildAt(i) as? LinearLayout ?: continue
        for (j in 0 until rowBox.childCount) {
            val v = rowBox.getChildAt(j)
            val f = v.tag as? FavoriteData ?: continue
            if (f === dragged) continue
            zones += DropZone(screenRect(v), DropZoneKind.TILE, null, null, v, f)
        }
    }
    val shelfRect = screenRect(pinnedBox)
    if (shelfRect.height() == 0) shelfRect.bottom = shelfRect.top + tabRowH
    zones += DropZone(shelfRect, DropZoneKind.SHELF, null, null, pinnedBox)
    zones += DropZone(screenRect(tabScrollWrap), DropZoneKind.LIST, null, null, tabScrollWrap)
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

private fun MainActivity.buildTabZones(tab: TabData): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    // Put folder headers first so dropping directly onto a folder pill wins over SHELF/LIST/ROW.
    for (folder in space.folders) {
        val header = folderHeaderViews[folder.id] ?: continue
        if (!header.isAttachedToWindow) continue
        // Only the folder header pill itself is a FOLDER drop zone so dragging a tab
        // downward past the folder's children can reorder within or escape the folder.
        zones += DropZone(screenRect(header), DropZoneKind.FOLDER, folder, null, header)
    }
    zones += DropZone(screenRect(favBox), DropZoneKind.FAV, null, null, favBox)
    if (isPinnedBoxInitialized() && pinnedBox.visibility == View.VISIBLE) {
        val shelfRect = screenRect(pinnedBox)
        if (shelfRect.height() == 0) shelfRect.bottom = shelfRect.top + tabRowH
        zones += DropZone(shelfRect, DropZoneKind.SHELF, null, null, pinnedBox)
    }
    for (t in space.tabs) {
        if (t.id == tab.id) continue
        val wrap = tabRowWraps[t.id] ?: listRowView(t.id) ?: continue
        zones += DropZone(screenRect(wrap), DropZoneKind.ROW, null, t, wrap)
    }
    zones += DropZone(screenRect(tabScrollWrap), DropZoneKind.LIST, null, null, tabScrollWrap)
    return zones
}

private fun MainActivity.listRowView(tabId: Long): View? {
    if (!isTabRecyclerInitialized()) return null
    for (i in 0 until tabRecycler.childCount) {
        val child = tabRecycler.getChildAt(i)
        val holder = tabRecycler.getChildViewHolder(child) as? MainActivity.TabRowHolder ?: continue
        if (holder.tab?.id == tabId) return child
    }
    return null
}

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

private fun MainActivity.updateDragZone(rawX: Float, rawY: Float) {
    val zone = drag.dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }
    if (zone === drag.dragZone) return
    clearDragHighlight()
    drag.dragZone = zone
    if (zone == null) return
    when (zone.kind) {
        DropZoneKind.FAV, DropZoneKind.ROW, DropZoneKind.TILE -> Unit
        DropZoneKind.FOLDER -> {
            val header = zone.view ?: return
            header.background = rounded(tileSel, 10)
            drag.dragHighlightRestore = { header.background = null }
        }
        DropZoneKind.LIST -> {
            if (drag.flowSlotViews.isEmpty()) {
                tabScrollWrap.background =
                    rounded(Color.argb(0x20, 0x5B, 0x8C, 0xFF), 12, accent, 2)
                drag.dragHighlightRestore = { tabScrollWrap.background = null }
            }
        }
        DropZoneKind.SHELF -> {
            if (drag.shelfSlotViews.isEmpty()) {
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

private fun MainActivity.zoneAt(rawX: Float, rawY: Float): DropZone? =
    drag.dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }

internal fun MainActivity.endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
    val zone = zoneAt(rawX, rawY)
    val tab = drag.dragTab
    val fav = drag.dragFav
    val folder = drag.dragFolder
    val favTargetIdx = drag.favInsertIdx
    val shelfTargetIdx = drag.shelfInsertIdx
    val flowTargetIdx = drag.flowInsertIdx
    val shelfFolderSnapshot = drag.shelfSlotFolders.toList()
    val flowFolderSnapshot = drag.flowSlotFolders.toList()
    val flowSnapshot = drag.flowSlotTabs.toList()
    val flowTargetAnchor = if (flowTargetIdx != null && flowTargetIdx in flowSnapshot.indices) {
        flowSnapshot[flowTargetIdx]
    } else null
    val moved = abs(rawX - startRawX) > dpF(12) || abs(rawY - startRawY) > dpF(12)
    cleanupDragViews()
    when {
        folder != null && shelfTargetIdx != null -> {
            executeFolderSlotDrop(folder, newPinned = true, targetIdx = shelfTargetIdx, slotFolders = shelfFolderSnapshot)
        }
        folder != null && flowTargetIdx != null -> {
            executeFolderSlotDrop(folder, newPinned = false, targetIdx = flowTargetIdx, slotFolders = flowFolderSnapshot)
        }
        folder != null && zone != null -> {
            executeFolderDrop(folder, zone, rawY)
        }
        tab != null && favTargetIdx != null -> {
            executeTabDrop(tab, DropZone(Rect(), DropZoneKind.FAV, null, null, favBox), rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
        }
        tab != null && zone?.kind == DropZoneKind.FOLDER -> {
            executeTabDrop(tab, zone, rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
        }
        tab != null && shelfTargetIdx != null -> {
            executeTabDrop(tab, DropZone(Rect(), DropZoneKind.SHELF, null, null, pinnedBox), rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
        }
        tab != null && zone != null -> {
            executeTabDrop(tab, zone, rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
        }
        tab != null && flowTargetIdx != null -> {
            executeTabDrop(tab, DropZone(Rect(), DropZoneKind.LIST, null, null, tabScrollWrap), rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
        }
        fav != null && shelfTargetIdx != null -> {
            executeTileToShelf(fav, shelfTargetIdx)
        }
        fav != null && zone != null && zone.kind == DropZoneKind.SHELF -> {
            executeTileToShelf(fav, shelfTargetIdx)
        }
        fav != null && favTargetIdx != null && moved -> {
            executeTileReorder(fav, favTargetIdx)
        }
        fav != null && zone != null && zone.kind == DropZoneKind.TILE && zone.favItem != null -> {
            val anchorIdx = state.favorites.indexOf(zone.favItem)
            if (anchorIdx >= 0) executeTileReorder(fav, anchorIdx)
        }
        fav != null && zone != null -> {
            state.favorites.remove(fav)
            saveState()
            addTabWithUrl(fav.url, fav.name)
        }
        tab != null && !moved -> Unit
        fav != null && !moved -> Unit
    }
}

private fun MainActivity.executeTabDrop(
    tab: TabData,
    zone: DropZone,
    rawY: Float,
    favTargetIdx: Int? = null,
    shelfTargetIdx: Int? = null,
    flowTargetIdx: Int? = null,
    flowSnapshot: List<TabData> = emptyList(),
    flowTargetAnchor: TabData? = null
) {
    when (zone.kind) {
        DropZoneKind.FAV -> {
            if (state.favorites.none { it.url == tab.url }) {
                val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
                val entry = FavoriteData(tab.title.ifBlank { host }, tab.url)
                val pos = (favTargetIdx ?: state.favorites.size).coerceIn(0, state.favorites.size)
                state.favorites.add(pos, entry)
            }
            saveState()
            refreshSidebarDynamic()
        }
        DropZoneKind.SHELF -> {
            val sp = space
            tab.pinned = true
            tab.folderId = null
            val pinnedNow = sp.tabs.filter { it.pinned && it.id != tab.id }.toMutableList()
            val pos = (shelfTargetIdx ?: pinnedNow.size).coerceIn(0, pinnedNow.size)
            pinnedNow.add(pos, tab)
            val rest = sp.tabs.filter { !it.pinned && it.id != tab.id }
            sp.tabs.clear()
            sp.tabs.addAll(pinnedNow)
            sp.tabs.addAll(rest)
            saveState()
            refreshSidebarDynamic()
        }
        DropZoneKind.FOLDER -> {
            val folder = zone.folder ?: return
            val sp = space
            sp.tabs.remove(tab)
            tab.pinned = folder.pinned
            tab.folderId = folder.id
            sp.tabs += tab
            saveState()
            refreshSidebarDynamic()
        }
        DropZoneKind.ROW, DropZoneKind.LIST -> {
            val sp = space
            if (flowTargetIdx != null) {
                val remaining = flowSnapshot.filter { it.id != tab.id }.toMutableList()
                val pos = flowTargetIdx.coerceIn(0, remaining.size)
                tab.pinned = false
                val prevFolderId = remaining.getOrNull(pos - 1)?.folderId
                val nextFolderId = remaining.getOrNull(pos)?.folderId
                // Only keep/join a folder when inserted strictly between two tabs of that folder.
                // Dropping below a folder's last tab (or into empty space) pulls the tab out.
                tab.folderId = if (prevFolderId != null && prevFolderId == nextFolderId) {
                    prevFolderId
                } else {
                    null
                }
                remaining.add(pos, tab)
                val inFlow = remaining.map { it.id }.toHashSet()
                val newTabs = mutableListOf<TabData>()
                newTabs += sp.tabs.filter { it.pinned && it.id != tab.id }
                newTabs += remaining
                newTabs += sp.tabs.filter { !it.pinned && it.id !in inFlow && it.id != tab.id }
                sp.tabs.clear()
                sp.tabs.addAll(newTabs)
                saveState()
                refreshSidebarDynamic()
                return
            }
            if (zone.kind == DropZoneKind.ROW) {
                val anchor = zone.rowTab ?: return
                val before = rawY < zone.rect.centerY()
                sp.tabs.remove(tab)
                if (!anchor.pinned) tab.pinned = false
                if (!tab.pinned) tab.folderId = anchor.folderId
                val idx = sp.tabs.indexOf(anchor)
                if (idx < 0) sp.tabs += tab else sp.tabs.add(if (before) idx else idx + 1, tab)
                saveState()
                refreshSidebarDynamic()
            } else if (tab.pinned || tab.folderId != null) {
                sp.tabs.remove(tab)
                tab.pinned = false
                tab.folderId = null
                val idx = flowTargetAnchor?.let { sp.tabs.indexOf(it) } ?: -1
                if (idx < 0) sp.tabs += tab else sp.tabs.add(idx, tab)
                saveState()
                refreshSidebarDynamic()
            }
        }
        DropZoneKind.TILE -> Unit
    }
}

private fun MainActivity.executeFolderSlotDrop(
    folder: FolderData,
    newPinned: Boolean,
    targetIdx: Int,
    slotFolders: List<FolderData?>
) {
    val sp = space
    val fromPinned = folder.pinned
    folder.pinned = newPinned
    sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = newPinned }

    // Rebuild the target section's folder order using the slot snapshot captured at drag start.
    val remainingFolders = slotFolders
        .filterNotNull()
        .filter { it.id != folder.id }
    val posInSlots = targetIdx.coerceIn(0, slotFolders.size)
    // Count how many non-dragged folders appear before the insertion point.
    var insertOrderIdx = 0
    val seenIds = HashSet<Long>()
    for (i in 0 until posInSlots) {
        val f = slotFolders.getOrNull(i) ?: continue
        if (f.id != folder.id && seenIds.add(f.id)) insertOrderIdx++
    }
    val orderedSection = remainingFolders.toMutableList()
    insertOrderIdx = insertOrderIdx.coerceIn(0, orderedSection.size)
    orderedSection.add(insertOrderIdx, folder)

    val otherSection = sp.folders.filter { it.id != folder.id && it.pinned != newPinned }
    val newAllFolders = mutableListOf<FolderData>()
    if (newPinned) {
        newAllFolders += orderedSection
        newAllFolders += otherSection
    } else {
        newAllFolders += otherSection
        newAllFolders += orderedSection
    }
    // Preserve any folders not present in the viewport snapshot.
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

private fun MainActivity.executeFolderDrop(folder: FolderData, zone: DropZone, rawY: Float) {
    val sp = space
    when (zone.kind) {
        DropZoneKind.FOLDER -> {
            val target = zone.folder ?: return
            if (target.id == folder.id) return
            val before = rawY < zone.rect.centerY()
            val newPinned = target.pinned
            folder.pinned = newPinned
            sp.tabs.forEach { if (it.folderId == folder.id) it.pinned = newPinned }
            sp.folders.remove(folder)
            val idx = sp.folders.indexOf(target)
            if (idx < 0) sp.folders += folder else sp.folders.add(if (before) idx else idx + 1, folder)
            saveState()
            refreshSidebarDynamic()
        }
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
                val pinnedNow = sp.tabs.filter { it.pinned && it.id != existing.id }.toMutableList()
                pinnedNow.add(insertIndex.coerceIn(0, pinnedNow.size), existing)
                val rest = sp.tabs.filter { !it.pinned }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedNow)
                sp.tabs.addAll(rest)
            }
        }
        else -> {
            val tab = TabData(state.newId(), fav.url, fav.name, pinned = true)
            val pinnedNow = sp.tabs.filter { it.pinned }.toMutableList()
            val pos = (insertIndex ?: pinnedNow.size).coerceIn(0, pinnedNow.size)
            pinnedNow.add(pos, tab)
            val rest = sp.tabs.filter { !it.pinned }
            sp.tabs.clear()
            sp.tabs.addAll(pinnedNow)
            sp.tabs.addAll(rest)
            if (sp.activeTab() == null) sp.activeTabId = tab.id
            state.favorites.remove(fav)
        }
    }
    saveState()
    refreshSidebarDynamic()
}
