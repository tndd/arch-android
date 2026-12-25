package ai.muse.archproto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

// ---- Unified custom bottom sheets, popups & space management dialogs -------

private val SPACE_COLOR_CHOICES = listOf(
    Color.rgb(0x5B, 0x8C, 0xFF), Color.rgb(0x7C, 0x5C, 0xFF),
    Color.rgb(0xFF, 0x7A, 0x59), Color.rgb(0x3E, 0xCF, 0x8E),
    Color.rgb(0xFF, 0xC2, 0x4B), Color.rgb(0xFF, 0x5C, 0x8A)
)

internal fun MainActivity.sheetCardBackground(): GradientDrawable {
    val palette = themePalette
    return GradientDrawable().apply {
        setColor(palette.sheetBg)
        val r = dpF(22)
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setStroke(dp(1), palette.sheetBorder)
    }
}

internal fun MainActivity.centerPopupCardBackground(): GradientDrawable {
    val palette = themePalette
    return GradientDrawable().apply {
        setColor(palette.sheetBg)
        cornerRadius = dpF(22)
        setStroke(dp(1), palette.sheetBorder)
    }
}

/**
 * Full-width bottom-sheet drag handle container with a generous vertical hit
 * target (32dp tall) wrapping the centered pill bar.
 */
internal fun MainActivity.sheetHandleView(): View = FrameLayout(this).apply {
    layoutParams = LinearLayout.LayoutParams(-1, dp(32))
    addView(View(this@sheetHandleView).apply {
        background = rounded(ThemePaletteFactory.withAlpha(muted, 0x7A), 3)
        layoutParams = FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER)
    })
}

/**
 * Bottom-sheet card container that supports reliable downward drag-to-dismiss:
 * - Touching anywhere in [handleArea] always initiates downward dismissal.
 * - Touching anywhere else on the card initiates downward dismissal whenever
 *   [nestedScrollView] is null or scrolled to the top (`scrollY <= 0`).
 * - Intercepts only after vertical movement exceeds touchSlop so child taps
 *   and horizontal gestures remain responsive.
 * - Supports both distance threshold and downward fling velocity dismissal.
 */
internal class BottomSheetCardLayout(context: Context) : LinearLayout(context) {
    var onDismiss: (() -> Unit)? = null
    var handleArea: View? = null
    var nestedScrollView: ScrollView? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = context.resources.displayMetrics.density
    private var velocityTracker: VelocityTracker? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragStartRawY = 0f
    private var startedOnHandle = false
    private var dragging = false

    init {
        orientation = VERTICAL
    }

    private fun canDragDown(): Boolean {
        if (startedOnHandle) return true
        val sv = nestedScrollView ?: return true
        return sv.scrollY <= 0
    }

    private fun isPointInHandle(rawX: Float, rawY: Float): Boolean {
        val h = handleArea ?: return false
        val loc = IntArray(2)
        h.getLocationOnScreen(loc)
        // Treat the top padding above the handle and the handle itself as drag zone.
        val top = loc[1] - (16f * density)
        val bottom = loc[1] + h.height + (8f * density)
        return rawY in top..bottom && rawX >= loc[0] - (24f * density) && rawX <= loc[0] + h.width + (24f * density)
    }

    private fun obtainTracker(ev: MotionEvent) {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        velocityTracker?.addMovement(copy)
        copy.recycle()
    }

    private fun releaseTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragStartRawY = ev.rawY
                dragging = false
                startedOnHandle = isPointInHandle(ev.rawX, ev.rawY)
                releaseTracker()
                obtainTracker(ev)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                obtainTracker(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (canDragDown() && dy > touchSlop && dy > abs(dx) * 1.15f) {
                    dragging = true
                    dragStartRawY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                startedOnHandle = false
                releaseTracker()
                return false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragStartRawY = ev.rawY
                dragging = false
                startedOnHandle = isPointInHandle(ev.rawX, ev.rawY)
                releaseTracker()
                obtainTracker(ev)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                obtainTracker(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!dragging && canDragDown() && dy > touchSlop && dy > abs(dx) * 1.15f) {
                    dragging = true
                    dragStartRawY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    translationY = (ev.rawY - dragStartRawY).coerceAtLeast(0f)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                obtainTracker(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                val shouldDismiss = ev.actionMasked == MotionEvent.ACTION_UP && dragging && (
                    translationY > 70f * density ||
                        (vy > 600f * density && translationY > 14f * density)
                )
                releaseTracker()
                dragging = false
                startedOnHandle = false
                if (shouldDismiss) {
                    onDismiss?.invoke()
                } else if (translationY > 0f) {
                    animate().translationY(0f).setDuration(160)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                return true
            }
        }
        return true
    }
}

internal fun MainActivity.dismissActiveSheet() {
    val overlay = activeSheetOverlay ?: return
    val card = activeSheetCard
    val centered = activeSheetIsCentered
    activeSheetOverlay = null
    activeSheetCard = null
    activeSheetIsCentered = false
    hideKeyboard()
    overlay.animate().alpha(0f).setDuration(150).start()
    if (card != null) {
        if (centered) {
            card.animate().scaleX(0.94f).scaleY(0.94f).alpha(0f).setDuration(150)
                .withEndAction { root.removeView(overlay) }
                .start()
        } else {
            val h = card.height.toFloat().coerceAtLeast(dpF(260))
            card.animate().translationY(h).setDuration(180)
                .withEndAction { root.removeView(overlay) }
                .start()
        }
    } else {
        root.removeView(overlay)
    }
}

internal fun MainActivity.showCenterPopup(content: View) {
    dismissActiveSheet()
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.argb(0xA6, 8, 9, 22))
        elevation = dpF(28)
        alpha = 0f
        setPadding(0, lastTopInset, 0, maxOf(lastBottomInset, lastImeInset))
        setOnClickListener { dismissActiveSheet() }
    }
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = centerPopupCardBackground()
        elevation = dpF(18)
        setPadding(dp(22), dp(20), dp(22), dp(18))
        setOnTouchListener { _, _ -> true }
        alpha = 0f
        scaleX = 0.92f
        scaleY = 0.92f
    }
    card.addView(content)

    overlay.addView(card, FrameLayout.LayoutParams(-1, -2).apply {
        gravity = Gravity.CENTER
        leftMargin = dp(28)
        rightMargin = dp(28)
    })
    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    activeSheetOverlay = overlay
    activeSheetCard = card
    activeSheetIsCentered = true

    overlay.animate().alpha(1f).setDuration(170).start()
    card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190)
        .setInterpolator(DecelerateInterpolator())
        .start()
}

internal fun MainActivity.showDarkCenterInputDialog(
    title: String,
    hintText: String,
    initial: String = "",
    positiveLabel: String = "保存",
    negativeLabel: String = "キャンセル",
    selectAllOnFocus: Boolean = false,
    onPositive: (String) -> Unit
) {
    val input = darkDialogInput(hintText, initial).apply {
        imeOptions = EditorInfo.IME_ACTION_DONE
        if (selectAllOnFocus && initial.isNotEmpty()) {
            selectAll()
        }
    }
    val submit = {
        val value = input.text.toString().trim()
        dismissActiveSheet()
        onPositive(value)
    }
    input.setOnEditorActionListener { _, actionId, event ->
        if (actionId == EditorInfo.IME_ACTION_DONE ||
            (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
        ) {
            submit()
            true
        } else {
            false
        }
    }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(TextView(this).apply {
        text = title
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, 0, 0, dp(14))
    })
    box.addView(input)
    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(18), 0, 0)
    }
    btnRow.addView(TextView(this).apply {
        text = negativeLabel
        textSize = 14.5f
        setTextColor(muted)
        background = rounded(ThemePaletteFactory.withAlpha(themePalette.tileBg, 0x58), 11)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { dismissActiveSheet() }
    })
    btnRow.addView(TextView(this).apply {
        text = positiveLabel
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = rounded(themePalette.accentColor, 11)
        setPadding(dp(20), dp(10), dp(20), dp(10))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) }
        setOnClickListener { submit() }
    })
    box.addView(btnRow)
    showCenterPopup(box)
    showKeyboard(input)
}

internal fun MainActivity.showFolderConfigDialog(
    title: String,
    placeholderName: String,
    initialName: String = "",
    initialColor: Int = DEFAULT_FOLDER_COLOR,
    positiveLabel: String = "作成",
    negativeLabel: String = "キャンセル",
    colorChoices: List<Int> = FOLDER_COLOR_CHOICES,
    onDelete: (() -> Unit)? = null,
    onPositive: (name: String, color: Int) -> Unit
) {
    var selectedColor = initialColor
    val input = darkDialogInput(placeholderName, initialName).apply {
        imeOptions = EditorInfo.IME_ACTION_DONE
        if (initialName.isNotEmpty()) selectAll()
    }
    val submit = {
        val raw = input.text.toString().trim()
        val finalName = if (raw.isNotEmpty()) raw else placeholderName
        dismissActiveSheet()
        onPositive(finalName, selectedColor)
    }
    input.setOnEditorActionListener { _, actionId, event ->
        if (actionId == EditorInfo.IME_ACTION_DONE ||
            (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
        ) {
            submit()
            true
        } else {
            false
        }
    }

    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(TextView(this).apply {
        text = title
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, 0, 0, dp(14))
    })
    box.addView(input)

    // Horizontal row of circular color swatches with a checkmark on the active one.
    val swatchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, 0)
    }
    val swatchChecks = mutableListOf<Pair<Int, TextView>>()
    fun updateSwatches() {
        for ((color, check) in swatchChecks) {
            check.text = if (color == selectedColor) "✓" else ""
        }
    }
    colorChoices.forEachIndexed { idx, color ->
        val isDarkText = Color.luminance(color) > 0.24f
        val checkView = TextView(this).apply {
            text = if (color == selectedColor) "✓" else ""
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isDarkText) Color.rgb(0x1B, 0x1D, 0x24) else Color.WHITE)
            gravity = Gravity.CENTER
        }
        val swatch = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                if (idx > 0) leftMargin = dp(8)
            }
            setOnClickListener {
                selectedColor = color
                updateSwatches()
            }
            addView(checkView, FrameLayout.LayoutParams(-1, -1))
        }
        swatchChecks += color to checkView
        swatchRow.addView(swatch)
    }
    val swatchScroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(swatchRow)
    }
    box.addView(swatchScroll)

    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(18), 0, 0)
    }
    if (onDelete != null) {
        btnRow.addView(TextView(this).apply {
            text = "削除"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(0xFF, 0x6B, 0x73))
            background = rounded(Color.argb(0x28, 0xD9, 0x43, 0x4E), 11)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                dismissActiveSheet()
                onDelete()
            }
        })
    }
    btnRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
    val cancelPadH = if (onDelete != null) dp(12) else dp(16)
    val positivePadH = if (onDelete != null) dp(16) else dp(20)
    btnRow.addView(TextView(this).apply {
        text = negativeLabel
        textSize = 14.5f
        setTextColor(muted)
        background = rounded(ThemePaletteFactory.withAlpha(themePalette.tileBg, 0x58), 11)
        setPadding(cancelPadH, dp(10), cancelPadH, dp(10))
        setOnClickListener { dismissActiveSheet() }
    })
    btnRow.addView(TextView(this).apply {
        text = positiveLabel
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = rounded(themePalette.accentColor, 11)
        setPadding(positivePadH, dp(10), positivePadH, dp(10))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) }
        setOnClickListener { submit() }
    })
    box.addView(btnRow)
    showCenterPopup(box)
    showKeyboard(input)
}

internal fun MainActivity.showBottomSheet(content: View) {
    dismissActiveSheet()
    activeSheetIsCentered = false
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.argb(0x99, 8, 9, 22))
        elevation = dpF(28)
        alpha = 0f
        setOnClickListener { dismissActiveSheet() }
    }
    val card = BottomSheetCardLayout(this).apply {
        background = sheetCardBackground()
        setPadding(dp(20), dp(4), dp(20), dp(18) + maxOf(lastBottomInset, lastImeInset))
        onDismiss = { dismissActiveSheet() }
    }
    val handle = sheetHandleView()
    card.handleArea = handle
    card.addView(handle)
    card.addView(content)

    overlay.addView(card, FrameLayout.LayoutParams(-1, -2).apply {
        gravity = Gravity.BOTTOM
    })
    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    activeSheetOverlay = overlay
    activeSheetCard = card

    card.translationY = dpF(360)
    overlay.animate().alpha(1f).setDuration(180).start()
    card.post {
        card.translationY = card.height.toFloat().coerceAtLeast(dpF(220))
        card.animate().translationY(0f).setDuration(220)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }
}

internal fun MainActivity.showDarkDialog(
    title: String,
    body: View,
    positiveLabel: String? = null,
    negativeLabel: String? = "キャンセル",
    danger: Boolean = false,
    onPositive: (() -> Unit)? = null
) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(TextView(this).apply {
        text = title
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, 0, 0, dp(14))
    })
    box.addView(body)
    if (positiveLabel != null || negativeLabel != null) {
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(18), 0, 0)
        }
        if (negativeLabel != null) {
            btnRow.addView(TextView(this).apply {
                text = negativeLabel
                textSize = 14.5f
                setTextColor(muted)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setOnClickListener { dismissActiveSheet() }
            })
        }
        if (positiveLabel != null) {
            val bgCol = if (danger) Color.rgb(0xD9, 0x43, 0x4E) else themePalette.accentColor
            btnRow.addView(TextView(this).apply {
                text = positiveLabel
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                background = rounded(bgCol, 11)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) }
                setOnClickListener {
                    dismissActiveSheet()
                    onPositive?.invoke()
                }
            })
        }
        box.addView(btnRow)
    }
    showBottomSheet(box)
}

internal fun MainActivity.showDarkMenuDialog(title: String, items: List<String>, onSelect: (Int) -> Unit) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(TextView(this).apply {
        text = title
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), 0, dp(4), dp(12))
    })
    val palette = themePalette
    val group = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(ThemePaletteFactory.withAlpha(palette.tileBg, 0x62), 14)
    }
    items.forEachIndexed { idx, label ->
        val isDanger = label.contains("削除") || label.contains("消去")
        if (idx > 0) {
            group.addView(View(this).apply {
                setBackgroundColor(Color.argb(0x38, 0xA3, 0xA8, 0xC2))
                layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
                    leftMargin = dp(14)
                    rightMargin = dp(14)
                }
            })
        }
        group.addView(TextView(this).apply {
            text = label
            textSize = 15.5f
            setTextColor(if (isDanger) Color.rgb(0xFF, 0x6B, 0x73) else textMain)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener {
                dismissActiveSheet()
                onSelect(idx)
            }
        })
    }
    box.addView(group)
    showBottomSheet(box)
}

internal fun MainActivity.darkDialogInput(hintText: String, initial: String = ""): EditText =
    EditText(this).apply {
        setText(initial)
        setSelection(initial.length)
        hint = hintText
        isSingleLine = true
        textSize = 15f
        setTextColor(textMain)
        setHintTextColor(muted)
        background = rounded(tile, 11)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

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
            "スペース名を変更" -> promptRenameSpace(current)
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

internal fun MainActivity.promptRenameSpace(target: SpaceData) {
    val input = darkDialogInput("スペース名", target.name)
    showDarkDialog("スペース名を変更", input, positiveLabel = "保存") {
        val name = input.text.toString().trim()
        if (name.isNotEmpty()) {
            target.name = name
            saveState()
            refreshSidebarDynamic()
        }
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

internal fun MainActivity.showSpaceChooser() {
    val names = state.spaces.map {
        if (it.id == state.currentSpaceId) "● ${it.name}" else "○ ${it.name}"
    }
    showDarkMenuDialog("スペース", names) { which ->
        switchSpace(state.spaces[which])
    }
}

internal fun MainActivity.switchSpace(target: SpaceData) {
    if (target.id == state.currentSpaceId) return
    state.currentSpaceId = target.id
    target.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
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

internal fun MainActivity.promptDeleteSpace() {
    val deletable = state.spaces.filter { it.id != state.currentSpaceId }
    if (deletable.isEmpty()) return
    showDarkMenuDialog("スペースを削除", deletable.map { it.name }) { which ->
        deletable[which].tabs.forEach { destroyTabWebView(it.id) }
        state.spaces.remove(deletable[which])
        saveState()
        refreshSidebarDynamic()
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

internal fun MainActivity.showUndoSnackbar(message: String, actionLabel: String = "元に戻す", onUndo: () -> Unit) {
    dismissUndoSnackbar()
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(Color.rgb(0x16, 0x19, 0x33), 14, Color.argb(0x55, 0xA3, 0xA8, 0xC2), strokeDp = 1)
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
