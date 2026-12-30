package ai.muse.archproto

import android.graphics.Color
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.sqrt

// ---- Ghost builders --------------------------------------------------------

private fun MainActivity.tabRowFace(tab: TabData): View {
    val isActive = space.activeTab()?.id == tab.id
    val face = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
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
    val palette = themePalette
    val isActive = space.activeTab()?.id == tab.id
    val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
    val asFav = FavoriteData(tab.title.ifBlank { host }, tab.url)
    return MorphGhost(
        this,
        rowW, tabRowH, gridTileWidth(rowW), dp(64),
        tabRowFace(tab), tileFace(asFav),
        if (isActive) palette.tileSelectedBg else palette.rowSwipeSurface, palette.tileBg
    )
}

private fun MainActivity.buildMorphGhostForFav(fav: FavoriteData, tileW: Int, tileH: Int): MorphGhost {
    val palette = themePalette
    val rowW = if (tabRecycler.width > 0) tabRecycler.width else tileW * 2 + dp(11)
    val asTab = TabData(0L, fav.url, fav.name)
    return MorphGhost(
        this,
        rowW, tabRowH, tileW, tileH,
        tabRowFace(asTab), tileFace(fav),
        palette.rowSwipeSurface, palette.tileBg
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
    val ghostColor = ThemePaletteFactory.withAlpha(themePalette.rowSwipeSurface, 0xCC)
    val ghost = MorphGhost(
        this,
        w, h, w, h,
        pillFace, View(this),
        ghostColor, ghostColor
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

internal fun MainActivity.zoneAt(rawX: Float, rawY: Float): DropZone? {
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
    val palette = themePalette
    when (zone.kind) {
        DropZoneKind.FAV, DropZoneKind.TILE -> Unit
        DropZoneKind.FOLDER -> {
            val folder = zone.folder ?: return
            val hasChildren = !drag.targetFolderChildRects[folder.id].isNullOrEmpty()
            if (hasChildren) return
            val header = zone.view ?: return
            header.background = rounded(palette.tileSelectedBg, 10)
            drag.dragHighlightRestore = { header.background = null }
        }
        DropZoneKind.LIST -> {
            val isEmptyList = if (drag.dragFolder != null) {
                drag.flowFolderBlocks.isEmpty() && drag.flowUnfiledViewsForFolder.isEmpty()
            } else {
                drag.flowSlotViews.isEmpty() && !drag.flowHasFolders
            }
            if (isEmptyList) {
                tabScrollWrap.background = rounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x20),
                    12,
                    palette.accentColor,
                    2
                )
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
                pinnedBox.background = rounded(palette.tileSelectedBg, 10, palette.accentColor, 2)
                drag.dragHighlightRestore = { pinnedBox.background = null }
            }
        }
    }
}

private fun MainActivity.clearDragHighlight() {
    drag.dragHighlightRestore?.invoke()
    drag.dragHighlightRestore = null
}

internal fun MainActivity.cleanupDragViews() {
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
