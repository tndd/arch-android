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
        if (isActive) palette.tileSelectedBg else palette.rowSwipeSurface, tileSurfaceColor()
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
        palette.rowSwipeSurface, tileSurfaceColor()
    )
}

internal fun MainActivity.morphForPoint(rawX: Float, rawY: Float): Float {
    if (drag.dragFolder != null) return 0f
    if (!uiReady || !favBox.isAttachedToWindow || favBox.width == 0) return 0f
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

// ---- Long press to pick up ---------------------------------------------------

/**
 * 長押しが成立した行やタイルを「持ち上げた」状態にする。長押しの前の指は親のスクロールへ渡り、
 * 成立後は親に奪わせず、そのまま動かすとドラッグになる。
 */
internal fun MainActivity.liftForDrag(view: View) {
    hapticTick(view)
    view.parent?.requestDisallowInterceptTouchEvent(true)
    // 持ち上げた項目に、押した時の傾きは残さない。
    view.animate().scaleX(LIFT_SCALE).scaleY(LIFT_SCALE).rotationY(0f).setDuration(90).start()
}

internal fun settleLifted(view: View) {
    if (view.scaleX == 1f && view.scaleY == 1f) return
    view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
}

private const val LIFT_SCALE = 1.03f

// ---- Drag lifecycle: Tabs --------------------------------------------------

internal fun MainActivity.beginTabDrag(face: View, tab: TabData, downRawX: Float, downRawY: Float) {
    // Row hierarchy is: wrap (FrameLayout, holds folderBar) -> swipeArea (FrameLayout) -> face.
    val swipeArea = face.parent as? View ?: return
    val wrap = swipeArea.parent as? View ?: swipeArea
    drag.ghostDragActive = true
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

    showStockDropTrayIfNeeded()

    val ghost = buildMorphGhostForTab(tab, rowW)
    drag.dragGhost = ghost
    root.addView(ghost, FrameLayout.LayoutParams(rowW, tabRowH))

    positionDragGhost(downRawX, downRawY)
    wrap.alpha = 0.0f
    drag.dragSource = wrap
    drag.dragTab = tab
    drag.dragFav = null
    drag.dragFolder = null
    captureDragTargets()
    drag.dragZone = null
}

/** 開始時と自動スクロール終了時に同じ手順で移動先を取得する。 */
internal fun MainActivity.captureDragTargets() {
    val folder = drag.dragFolder
    if (folder != null) {
        captureFolderDragSlots(folder)
        drag.draggedFolderChildViews.forEach { it.alpha = 0f }
        drag.dragZones = buildFolderZones()
        return
    }
    val tab = drag.dragTab
    captureFavSlots(drag.dragFav)
    captureShelfSlots(tab?.takeIf { it.pinned && it.folderId == null })
    captureFlowSlots(tab?.takeIf { !it.pinned && it.folderId == null })
    drag.dragZones = if (tab != null) {
        captureTabFolderSlots(tab)
        buildTabZones(tab)
    } else {
        buildFavZones(requireNotNull(drag.dragFav))
    }
}

internal fun MainActivity.releaseDragTargets() {
    clearDragHighlight()
    resetAllDisplacements()
    drag.dragZones = emptyList()
    drag.dragZone = null
    drag.dragSource?.alpha = 1f
    drag.draggedFolderChildViews.forEach { it.alpha = 1f }
    drag.draggedFolderChildViews = emptyList()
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
    if (uiReady && favBox.isAttachedToWindow) {
        zones += DropZone(screenRect(favBox), DropZoneKind.FAV, null, favBox)
    }
    shelfUnfiledDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.SHELF, null, pinnedBox)
    }
    flowUnfiledDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.LIST, null, tabRecycler)
    }
    return zones
}

// ---- Drag lifecycle: Folders -----------------------------------------------

internal fun MainActivity.beginFolderDrag(row: View, folder: FolderData, downRawX: Float, downRawY: Float) {
    drag.ghostDragActive = true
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
    showStockDropTrayIfNeeded()
    drag.dragSource = row
    drag.dragTab = null
    drag.dragFav = null
    drag.dragFolder = folder
    captureDragTargets()
    drag.dragZone = null
    positionDragGhost(downRawX, downRawY)
    row.alpha = 0f
}

private fun MainActivity.buildFolderZones(): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    shelfFolderDropRect()?.let { r ->
        zones += DropZone(r, DropZoneKind.SHELF, null, pinnedBox)
    }
    if (uiReady && tabRecycler.isAttachedToWindow) {
        zones += DropZone(tabRecycler.flowViewport(), DropZoneKind.LIST, null, tabRecycler)
    }
    return zones
}

internal fun MainActivity.installFolderDrag(row: View, resolveFolder: () -> FolderData?) {
    var downRawX = 0f
    var downRawY = 0f
    var touching = false
    var armed = false
    var dragging = false

    row.setOnLongClickListener {
        val folder = resolveFolder() ?: return@setOnLongClickListener false
        if (activeSheetOverlay != null || dragInProgress) return@setOnLongClickListener false
        if (touching) {
            armed = true
            liftForDrag(row)
        } else {
            // アクセシビリティ操作の長押しには指の移動が続かないため、すぐメニューを出す。
            showFolderPointMenu(folder, row)
        }
        true
    }

    row.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                touching = true
                armed = false
                dragging = false
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeSheetOverlay != null || (dragInProgress && !dragging)) {
                    return@setOnTouchListener false
                }
                val moved = abs(ev.rawX - downRawX) > dpF(6) || abs(ev.rawY - downRawY) > dpF(6)
                when {
                    dragging -> {
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    armed && moved -> {
                        val folder = resolveFolder() ?: return@setOnTouchListener false
                        dragging = true
                        armed = false
                        v.isPressed = false
                        v.animate().cancel()
                        v.scaleX = 1f; v.scaleY = 1f
                        beginFolderDrag(v, folder, downRawX, downRawY)
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    else -> {
                        if (moved) v.cancelLongPress()
                        false
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                touching = false
                when {
                    dragging -> {
                        dragging = false
                        endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                        true
                    }
                    armed -> {
                        armed = false
                        settleLifted(v)
                        resolveFolder()?.let { showFolderPointMenu(it, v) }
                        false
                    }
                    else -> false
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                touching = false
                armed = false
                settleLifted(v)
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
    showStockDropTrayIfNeeded()
    positionDragGhost(downRawX, downRawY)
    tile.alpha = 0.0f
    drag.dragSource = tile
    drag.dragFav = fav
    drag.dragTab = null
    drag.dragFolder = null
    captureDragTargets()
    drag.dragZone = null
}

private fun MainActivity.buildFavZones(dragged: FavoriteData): List<DropZone> {
    val zones = mutableListOf<DropZone>()
    for (block in collectPinnedFolderBlocks() + collectFlowFolderBlocks()) {
        zones += DropZone(block.rect, DropZoneKind.FOLDER, block.folder, block.headerView)
    }
    val rowCount = if (favBox.isAttachedToWindow) favBox.childCount else 0
    for (i in 0 until rowCount) {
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
        zones += DropZone(r, DropZoneKind.LIST, null, tabRecycler)
    }
    return zones
}

internal fun MainActivity.installFavDrag(tile: View, fav: FavoriteData) {
    var downRawX = 0f
    var downRawY = 0f
    var armed = false
    var dragging = false

    var touching = false

    tile.setOnLongClickListener {
        if (activeSheetOverlay != null || dragInProgress) return@setOnLongClickListener false
        if (!touching) {
            showTileMenu(fav, tile)
            return@setOnLongClickListener true
        }
        armed = true
        liftForDrag(tile)
        true
    }

    tile.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX; downRawY = ev.rawY
                touching = true
                armed = false; dragging = false
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeSheetOverlay != null || (dragInProgress && !dragging)) {
                    return@setOnTouchListener false
                }
                val moved = abs(ev.rawX - downRawX) > dpF(6) || abs(ev.rawY - downRawY) > dpF(6)
                when {
                    dragging -> {
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    armed && moved -> {
                        dragging = true
                        armed = false
                        tile.isPressed = false
                        tile.animate().cancel()
                        tile.scaleX = 1f; tile.scaleY = 1f
                        beginFavDrag(tile, fav, downRawX, downRawY)
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    else -> {
                        if (moved) tile.cancelLongPress()
                        false
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                touching = false
                val held = armed
                armed = false
                settleLifted(tile)
                if (held) showTileMenu(fav, tile)
                if (dragging) {
                    dragging = false
                    endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                    true
                } else false
            }
            MotionEvent.ACTION_CANCEL -> {
                touching = false
                armed = false
                settleLifted(tile)
                if (dragging) {
                    dragging = false
                    cancelDrag()
                }
                false
            }
            else -> false
        }
    }
}

// ---- Move / Highlight / Cleanup --------------------------------------------

internal fun MainActivity.positionDragGhost(rawX: Float, rawY: Float) {
    val ghost = drag.dragGhost ?: return
    ghost.applyMorph(morphForPoint(rawX, rawY))
    ghost.x = rawX - drag.dragRootX - drag.dragGrabFracX * ghost.morphW
    ghost.y = rawY - drag.dragRootY - drag.dragGrabFracY * ghost.morphH
}

internal fun MainActivity.dragMove(rawX: Float, rawY: Float) {
    positionDragGhost(rawX, rawY)
    // 表示範囲外に隠れた行を移動先にしない。グリッド拡張分は開始時の座標へ戻す。
    val inside = tabRecycler.containsPointer(rawX, rawY)
    val x = if (inside) rawX else -1f
    val adjY = rawY - favExpansionOffsetY()
    updateCrossAreaDisplacement(x, rawY, adjY)
    val zone = if (!inside) null else drag.dragZones.firstOrNull { z ->
        val y = if (z.kind == DropZoneKind.FAV || z.kind == DropZoneKind.TILE) rawY else adjY
        z.rect.contains(x.toInt(), y.toInt())
    }
    updateDragZone(zone)
}

private fun MainActivity.updateDragZone(zone: DropZone?) {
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
                val highlight = rounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x20),
                    12,
                    palette.accentColor,
                    2
                )
                val bounds = tabRecycler.flowViewport()
                val list = screenRect(tabRecycler)
                bounds.offset(-list.left, -list.top)
                highlight.bounds = bounds
                tabRecycler.overlay.add(highlight)
                drag.dragHighlightRestore = { tabRecycler.overlay.remove(highlight) }
            }
        }
        DropZoneKind.SHELF -> {
            if (stockDropTray.visibility == View.VISIBLE) {
                styleStockDropTray(hovered = true)
                drag.dragHighlightRestore = { styleStockDropTray(hovered = false) }
                return
            }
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
    releaseDragTargets()
    hideStockDropTray()
    drag.dragGhost?.let { root.removeView(it) }
    drag.dragGhost = null
    drag.dragSource = null
    drag.dragTab = null
    drag.dragFav = null
    drag.dragFolder = null
}

internal fun MainActivity.cancelDrag() {
    if (!tabRecycler.takingOverDrag) cleanupDragViews()
}
