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
    snackbarPresenter?.dismiss()
}

internal fun MainActivity.showUndoSnackbar(
    message: String,
    actionLabel: String = "元に戻す",
    onUndo: () -> Unit
) {
    snackbarPresenter?.show(message, actionLabel, onUndo)
}
