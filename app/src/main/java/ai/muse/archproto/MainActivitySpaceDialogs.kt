package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

// ---- Space management dialogs & floating Undo snackbar ---------------------

private val SPACE_COLOR_CHOICES = listOf(
    Color.rgb(0x5B, 0x8C, 0xFF), Color.rgb(0x7C, 0x5C, 0xFF),
    Color.rgb(0xFF, 0x7A, 0x59), Color.rgb(0x3E, 0xCF, 0x8E),
    Color.rgb(0xFF, 0xC2, 0x4B), Color.rgb(0xFF, 0x5C, 0x8A)
)

internal fun MainActivity.showSpaceActionsMenu() {
    val current = space
    val canDelete = state.spaces.size > 1
    val items = mutableListOf(
        "スペースを追加",
        "フォルダを作成",
        "スペース名を変更"
    )
    if (canDelete) items += "スペースを削除"
    showDarkMenuDialog(current.name, items) { which ->
        when (items[which]) {
            "スペースを追加" -> promptNewSpace()
            "フォルダを作成" -> promptNewFolder()
            "スペース名を変更" -> showSpaceManageMenu()
            "スペースを削除" -> confirmDeleteCurrentSpace(current)
        }
    }
}

internal fun MainActivity.showSpaceManageMenu() {
    val current = space
    val canDelete = state.spaces.size > 1
    showFolderConfigDialog(
        title = "スペースを編集",
        placeholderName = current.name,
        initialName = current.name,
        initialColor = current.color,
        positiveLabel = "保存",
        colorChoices = SPACE_COLOR_CHOICES,
        onDelete = if (canDelete) ({ confirmDeleteCurrentSpace(current) }) else null
    ) { name, color ->
        current.name = name
        current.color = color
        saveState()
        refreshSidebarDynamic()
    }
}

internal fun MainActivity.confirmDeleteCurrentSpace(target: SpaceData) {
    if (state.spaces.size <= 1) return
    val msg = TextView(this).apply {
        text = "「${target.name}」と中のタブを削除しますか？"
        textSize = 14.5f
        setTextColor(muted)
    }
    showDarkDialog("スペースを削除", msg, positiveLabel = "削除", danger = true) {
        val idx = state.spaces.indexOf(target)
        if (idx >= 0 && state.spaces.size > 1) {
            target.tabs.forEach { destroyTabWebView(it.id) }
            state.spaces.removeAt(idx)
            val next = state.spaces[minOf(idx, state.spaces.lastIndex)]
            state.currentSpaceId = next.id
            next.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
            saveState()
            refreshSidebarDynamic()
        }
    }
}

internal fun MainActivity.switchSpace(target: SpaceData) {
    if (target.id == state.currentSpaceId && state.activeFavoriteTabId == -1L) return
    state.activeFavoriteTabId = -1L
    state.currentSpaceId = target.id
    val tab = target.activeTab() ?: TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE).also {
        target.tabs += it
        target.activeTabId = it.id
    }
    showTabWebView(tab, quietInitialLoad = true)
    saveState()
    refreshSidebarDynamic()
}

internal fun MainActivity.promptNewSpace() {
    var chosenColor = SPACE_COLOR_CHOICES[state.spaces.size % SPACE_COLOR_CHOICES.size]
    val input = darkDialogInput("スペース名")
    val colorRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, 0)
    }
    val dots = mutableListOf<TextView>()
    SPACE_COLOR_CHOICES.forEach { color ->
        val dot = TextView(this).apply {
            text = if (color == chosenColor) "●" else "○"
            textSize = 24f
            setTextColor(color)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener {
                chosenColor = color
                dots.forEachIndexed { i, d -> d.text = if (SPACE_COLOR_CHOICES[i] == chosenColor) "●" else "○" }
            }
        }
        dots += dot
        colorRow.addView(dot)
    }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(input)
        addView(colorRow)
    }
    showDarkDialog("スペースを追加", body, positiveLabel = "作成") {
        val name = input.text.toString().trim()
            .ifEmpty { "Space ${state.spaces.size + 1}" }
        val fresh = SpaceData(state.newId(), name, chosenColor)
        val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
        fresh.tabs += tab
        fresh.activeTabId = tab.id
        state.spaces += fresh
        switchSpace(fresh)
    }
}

// ---- Floating Undo Snackbar ------------------------------------------------

internal fun MainActivity.dismissUndoSnackbar() {
    undoSnackbarRunnable?.let { root.removeCallbacks(it) }
    undoSnackbarRunnable = null
    val view = undoSnackbarView ?: return
    undoSnackbarView = null
    view.animate().cancel()
    view.animate().alpha(0f).translationY(dpF(24)).setDuration(150)
        .withEndAction { root.removeView(view) }
        .start()
}

internal fun MainActivity.showUndoSnackbar(
    message: String,
    actionLabel: String = "元に戻す",
    onUndo: () -> Unit
) {
    dismissUndoSnackbar()
    val palette = themePalette
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(palette.snackbarBg, 14, palette.snackbarBorder, strokeDp = 1)
        elevation = dpF(26)
        setPadding(dp(16), dp(12), dp(12), dp(12))
        alpha = 0f
        translationY = dpF(24)
    }
    bar.addView(TextView(this).apply {
        text = message
        textSize = 13.5f
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(12) }
    })
    bar.addView(TextView(this).apply {
        text = actionLabel
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(themePalette.accentColor)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = rounded(ThemePaletteFactory.withAlpha(themePalette.accentColor, 0x28), 8)
        setOnClickListener {
            hapticTick(this)
            dismissUndoSnackbar()
            onUndo()
        }
    })
    val lp = FrameLayout.LayoutParams(-1, -2).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        leftMargin = dp(16)
        rightMargin = dp(16)
        bottomMargin = maxOf(lastBottomInset, dp(12)) + dp(14)
    }
    root.addView(bar, lp)
    undoSnackbarView = bar
    bar.animate().alpha(1f).translationY(0f).setDuration(180)
        .setInterpolator(DecelerateInterpolator())
        .start()
    val dismissTask = Runnable { dismissUndoSnackbar() }
    undoSnackbarRunnable = dismissTask
    root.postDelayed(dismissTask, 4_000L)
}
