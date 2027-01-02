package ai.muse.archproto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// ---- 長押しした場所に出すメニュー -----------------------------------------

internal class PointMenuItem(val label: String, val icon: MenuIcon? = null, val run: () -> Unit)

/**
 * 長押しした場所のすぐそばにメニューを出す。[anchor] があればその項目を明るく残して下(入らなければ上)に、
 * 無ければ最後に触れた指の位置に出す。
 */
internal fun MainActivity.showPointMenu(items: List<PointMenuItem>, anchor: View? = null) {
    val presenter = sheetPresenter ?: return
    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(4), 0, dp(4))
    }
    items.forEach { list.addView(pointMenuRow(it), LinearLayout.LayoutParams(-1, dp(48))) }
    val card = ScrollView(this).apply {
        background = rounded(themePalette.sheetBg, 14, themePalette.sheetBorder, 1)
        clipToOutline = true
        isVerticalScrollBarEnabled = false
        minimumWidth = dp(232)
        addView(list)
    }
    val origin = screenRect(root)
    val margin = dp(8)
    val maxWidth = root.width - margin * 2
    val maxHeight = root.height - lastTopInset - lastBottomInset - margin * 2
    list.measure(
        View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    )
    val width = list.measuredWidth.coerceIn(minOf(dp(232), maxWidth), maxWidth)
    val height = minOf(list.measuredHeight, maxHeight)

    var copy: ImageView? = null
    var copyParams: FrameLayout.LayoutParams? = null
    val left: Int
    var top: Int
    val gap = dp(6)
    val bottomLimit = root.height - lastBottomInset - margin
    if (anchor != null && anchor.isAttachedToWindow && anchor.width > 0 && anchor.height > 0) {
        // 押した時の光が写り込まないようにしてから写し取る。
        anchor.isPressed = false
        // 押した時の縮みや持ち上げの途中でもずれないよう、変形を含まない配置の位置を使う。
        val parent = screenRect(anchor.parent as View)
        val rect = Rect(0, 0, anchor.width, anchor.height)
        rect.offset(parent.left + anchor.left, parent.top + anchor.top)
        val bitmap = Bitmap.createBitmap(anchor.width, anchor.height, Bitmap.Config.ARGB_8888)
        anchor.draw(Canvas(bitmap))
        copy = ImageView(this).apply {
            setImageBitmap(bitmap)
            background = rounded(themePalette.rowSwipeSurface, 10)
        }
        copyParams = FrameLayout.LayoutParams(anchor.width, anchor.height).apply {
            leftMargin = rect.left - origin.left
            topMargin = rect.top - origin.top
        }
        left = rect.left - origin.left + dp(12)
        top = rect.bottom - origin.top + gap
        if (top + height > bottomLimit) top = rect.top - origin.top - gap - height
    } else {
        left = lastTouchX.toInt() - origin.left - width / 2
        top = lastTouchY.toInt() - origin.top + dp(12)
        if (top + height > bottomLimit) top = lastTouchY.toInt() - origin.top - dp(12) - height
    }

    presenter.showAnchored(card) { overlay ->
        copy?.let { overlay.addView(it, copyParams) }
        overlay.addView(card, FrameLayout.LayoutParams(width, height).apply {
            leftMargin = left.coerceIn(margin, maxOf(margin, root.width - width - margin))
            topMargin = top.coerceAtLeast(lastTopInset + margin)
        })
    }
}

private fun MainActivity.pointMenuRow(item: PointMenuItem): View = TextView(this).apply {
    text = item.label
    textSize = TextSize.ITEM
    maxLines = 1
    gravity = Gravity.CENTER_VERTICAL
    val color = if (item.label.contains("削除")) themePalette.dangerText else textMain
    setTextColor(color)
    background = rippleBorderless(12)
    setPadding(dp(16), 0, dp(20), 0)
    item.icon?.let {
        compoundDrawablePadding = dp(14)
        setCompoundDrawablesRelative(menuIconDrawable(it, color), null, null, null)
    }
    setOnClickListener {
        dismissActiveSheet()
        item.run()
    }
}

// ---- サイドバーの長押し ----------------------------------------------------

internal fun MainActivity.showTabMenu(tab: TabData, anchor: View) {
    val items = mutableListOf<PointMenuItem>()
    if (tab.hasDriftedFromPinnedUrl()) {
        items += PointMenuItem("今のページでピン", MenuIcon.PIN) { repinTab(tab) }
    }
    items += PointMenuItem("名前を変更", MenuIcon.RENAME) { promptRenameTab(tab) }
    items += PointMenuItem("タブを閉じる", MenuIcon.CLOSE) { closeTab(tab) }
    showPointMenu(items, anchor)
}

internal fun MainActivity.showFolderPointMenu(folder: FolderData, anchor: View) {
    val owner = space
    showPointMenu(
        listOf(
            PointMenuItem("名前と色を変更", MenuIcon.RENAME) { showFolderMenu(folder) },
            PointMenuItem("フォルダを削除", MenuIcon.DELETE) {
                owner.deleteFolder(folder)
                saveState()
                refreshSidebarDynamic()
            }
        ),
        anchor
    )
}

internal fun MainActivity.showSpacePointMenu(anchor: View) {
    val current = space
    val items = mutableListOf(PointMenuItem("名前と色を変更", MenuIcon.RENAME) { showSpaceManageMenu() })
    if (state.spaces.size > 1) {
        items += PointMenuItem("スペースを削除", MenuIcon.DELETE) { confirmDeleteCurrentSpace(current) }
    }
    showPointMenu(items, anchor)
}

internal fun MainActivity.showTileMenu(fav: FavoriteData, anchor: View) {
    val items = mutableListOf<PointMenuItem>()
    if (fav.hasDrifted()) items += PointMenuItem("今のページでピン", MenuIcon.PIN) { repinFavorite(fav) }
    items += PointMenuItem("タイルを削除", MenuIcon.DELETE) { deleteFavorite(fav) }
    showPointMenu(items, anchor)
}

// ---- ピンの付け直しとタイルの削除 ------------------------------------------

private fun MainActivity.repinTab(tab: TabData) {
    val url = tab.pinnedUrl
    val title = tab.pinnedTitle
    if (!tab.repin()) return
    saveState()
    refreshSidebarDynamic()
    showUndoSnackbar("今のページでピンしました") {
        tab.pinnedUrl = url
        tab.pinnedTitle = title
        saveState()
        refreshSidebarDynamic()
    }
}

private fun MainActivity.repinFavorite(fav: FavoriteData) {
    val url = fav.url
    if (!state.repinFavorite(fav)) {
        showInfoSnackbar("すでにお気に入りに登録されています")
        return
    }
    saveState()
    refreshSidebarDynamic()
    showUndoSnackbar("今のページでピンしました") {
        fav.url = url
        saveState()
        refreshSidebarDynamic()
    }
}

private fun MainActivity.deleteFavorite(fav: FavoriteData) {
    val index = state.favorites.indexOf(fav)
    if (index < 0) return
    val wasActive = state.activeFavoriteTabId == fav.tabId
    state.removeFavorite(fav)
    destroyTabWebView(fav.tabId)
    if (wasActive) showTabWebView(state.ensureSelectedTab(), quietInitialLoad = true)
    saveState()
    syncActiveTabPipState(forceReportMedia = false)
    refreshSidebarDynamic()
    showUndoSnackbar("タイルを削除しました") {
        state.favorites.add(index.coerceIn(0, state.favorites.size), fav)
        if (wasActive) selectFavorite(fav)
        saveState()
        refreshSidebarDynamic()
    }
}
