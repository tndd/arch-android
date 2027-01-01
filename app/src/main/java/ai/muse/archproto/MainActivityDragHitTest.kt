package ai.muse.archproto

import android.graphics.Rect
import android.view.View

// ---- Hit testing -----------------------------------------------------------

private fun MainActivity.favInsertIndexAt(rawX: Float, rawY: Float): Int? {
    if (!uiReady || !favBox.isAttachedToWindow) return null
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

/** ストックに落とす先の行がない(空、または閉じている)ときだけ受け皿を出す。 */
internal fun MainActivity.showStockDropTrayIfNeeded() {
    if (!uiReady) return
    val isEmpty = space.tabs.none { it.pinned } && space.folders.none { it.pinned }
    if (stockExpanded && !isEmpty) return
    styleStockDropTray(hovered = false)
    stockDropTray.visibility = View.VISIBLE
    spaceHeaderBox.alpha = 0f
}

internal fun MainActivity.hideStockDropTray() {
    if (!uiReady) return
    stockDropTray.visibility = View.INVISIBLE
    spaceHeaderBox.alpha = 1f
}

internal fun MainActivity.styleStockDropTray(hovered: Boolean) {
    val palette = themePalette
    stockDropTray.setTextColor(if (hovered) textMain else muted)
    stockDropTray.background = rounded(
        if (hovered) palette.tileSelectedBg else palette.tileBg,
        10,
        palette.accentColor,
        if (hovered) 2 else 1
    )
}

/** 受け皿の判定範囲。見出しの上端から区切り線まで(画面座標)。表示していなければ null。 */
private fun MainActivity.stockDropTrayRect(): Rect? {
    if (!uiReady || stockDropTray.visibility != View.VISIBLE) return null
    val r = screenRect(spaceHeaderBox)
    r.bottom = screenRect(sidebarDividerLine).top
    return r
}

internal fun MainActivity.shelfUnfiledDropRect(): Rect? {
    stockDropTrayRect()?.let { return it.apply { offset(0, -favExpansionOffsetY()) } }
    if (!uiReady || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) {
        return null
    }
    val r = screenRect(pinnedBox)
    val offset = favExpansionOffsetY()
    // Shift back into snapshot coordinates so all comparisons use adjY consistently.
    r.offset(0, -offset)
    val top = maxOf(r.top, drag.shelfUnfiledTopY)
    val maxBottom = if (uiReady && tabScrollWrap.isAttachedToWindow) {
        flowViewport().top - offset
    } else {
        Int.MAX_VALUE
    }
    var bottom = r.bottom
    if (drag.shelfSlotRects.isEmpty() && drag.shelfHasFolders) {
        // Give a small escape strip below pinned folders so a pinned-folder tab
        // can be pulled out into unfiled Stock without dropping straight into Flow.
        bottom = minOf(top + dp(24), maxBottom)
    }
    if (bottom <= top) return null
    return Rect(r.left, top, r.right, bottom)
}

/** フォルダのドラッグで使うストック全体の範囲(画面座標)。受け皿があればその範囲。 */
internal fun MainActivity.shelfFolderDropRect(): Rect? = stockDropTrayRect()
    ?: if (uiReady && pinnedBox.isAttachedToWindow && pinnedBox.visibility == View.VISIBLE) {
        screenRect(pinnedBox)
    } else null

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

/** 一覧のうち、グリッド・ストック・下部の操作列を除いたドロップ範囲。 */
internal fun MainActivity.flowViewport(): Rect = screenRect(tabScrollWrap).apply {
    val newTab = sidebarNewTabLabel.parent as View
    if (newTab.isAttachedToWindow) top = maxOf(top, screenRect(newTab).bottom)
    if (sidebarAddSpaceBtn.isAttachedToWindow) bottom = minOf(bottom, screenRect(sidebarAddSpaceBtn).top)
}

internal fun MainActivity.flowUnfiledDropRect(): Rect? {
    if (!uiReady || !tabScrollWrap.isAttachedToWindow) return null
    val r = flowViewport()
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

internal fun MainActivity.updateCrossAreaDisplacement(rawX: Float, rawY: Float) {
    if (drag.dragFolder != null) {
        val shelfRect = shelfFolderDropRect()
        val flowRect = if (uiReady && tabScrollWrap.isAttachedToWindow) {
            flowViewport()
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
