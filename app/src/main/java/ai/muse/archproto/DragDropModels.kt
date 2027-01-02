package ai.muse.archproto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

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
    /** 一覧で見出しが画面外にあるときは null。 */
    val headerView: View?,
    val childViews: List<View>,
    val rect: Rect
) {
    val allViews: List<View> = listOfNotNull(headerView) + childViews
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
