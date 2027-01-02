package ai.muse.archproto

import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

// ---- Unified custom bottom sheets & popup dialogs --------------------------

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

internal fun MainActivity.dismissActiveSheet() {
    sheetPresenter?.dismiss()
}

internal fun MainActivity.showCenterPopup(content: View) {
    sheetPresenter?.showCenterPopup(content)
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
    box.addView(dialogTitle(title))
    box.addView(input)
    box.addView(dialogButtonRow(listOf(
        dialogButton(negativeLabel, DialogButtonStyle.SECONDARY) { dismissActiveSheet() },
        dialogButton(positiveLabel, DialogButtonStyle.PRIMARY) { submit() }
    )))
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
        contentDescription = "フォルダ名"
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
    box.addView(dialogTitle(title))
    box.addView(input)

    // Horizontal row of circular color swatches with a checkmark on the active one.
    val swatchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, 0)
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
            textSize = TextSize.BODY
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isDarkText) Color.rgb(0x1B, 0x1D, 0x24) else Color.WHITE)
            gravity = Gravity.CENTER
        }
        checkView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        val swatch = FrameLayout(this).apply {
            contentDescription = "色 ${idx + 1}"
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(TOUCH_TARGET_DP))
            setOnClickListener {
                selectedColor = color
                updateSwatches()
            }
            addView(checkView, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        }
        swatchChecks += color to checkView
        swatchRow.addView(swatch)
    }
    val swatchScroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(swatchRow)
    }
    box.addView(swatchScroll)

    val padding = if (onDelete != null) 14 else 18
    box.addView(dialogButtonRow(
        buttons = listOf(
            dialogButton(negativeLabel, DialogButtonStyle.SECONDARY, padding) { dismissActiveSheet() },
            dialogButton(positiveLabel, DialogButtonStyle.PRIMARY, padding) { submit() }
        ),
        leading = onDelete?.let { delete ->
            dialogButton("削除", DialogButtonStyle.DANGER_TEXT, padding) {
                dismissActiveSheet()
                delete()
            }
        }
    ))
    showCenterPopup(box)
    showKeyboard(input)
}

internal fun MainActivity.showBottomSheet(content: View, onDismiss: (() -> Unit)? = null) {
    sheetPresenter?.showBottomSheet(content, onDismiss)
}

/** ボタン・背景タップ・戻るのどれで閉じても、コールバックはいずれか1つが1回だけ呼ばれる。 */
internal fun MainActivity.showDarkDialog(
    title: String,
    body: View,
    positiveLabel: String? = null,
    negativeLabel: String? = "キャンセル",
    danger: Boolean = false,
    onNegative: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    onPositive: (() -> Unit)? = null
) {
    var settled = false
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(dialogTitle(title))
    box.addView(body)
    val buttons = listOfNotNull(
        negativeLabel?.let { label ->
            dialogButton(label, DialogButtonStyle.SECONDARY) {
                if (settled) return@dialogButton
                settled = true
                onNegative?.invoke()
                dismissActiveSheet()
            }
        },
        positiveLabel?.let { label ->
            dialogButton(label, if (danger) DialogButtonStyle.DANGER else DialogButtonStyle.PRIMARY) {
                if (settled) return@dialogButton
                settled = true
                val currentOverlay = activeSheetOverlay
                onPositive?.invoke()
                if (activeSheetOverlay === currentOverlay) {
                    dismissActiveSheet()
                }
            }
        }
    )
    if (buttons.isNotEmpty()) box.addView(dialogButtonRow(buttons))
    showBottomSheet(box) {
        if (!settled) {
            settled = true
            onDismiss?.invoke()
        }
    }
}

internal fun MainActivity.showDarkMenuDialog(
    title: String,
    items: List<String>,
    icons: List<MenuIcon> = emptyList(),
    onSelect: (Int) -> Unit
) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(TextView(this).apply {
        text = title
        textSize = TextSize.ITEM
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
            textSize = TextSize.ITEM
            val color = if (isDanger) themePalette.dangerText else textMain
            setTextColor(color)
            background = rippleBorderless(12)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            icons.getOrNull(idx)?.let { icon ->
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(14)
                setCompoundDrawablesRelative(menuIconDrawable(icon, color), null, null, null)
            }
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
        textSize = TextSize.ITEM
        setTextColor(textMain)
        setHintTextColor(muted)
        background = rounded(themePalette.tileBg, 11)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

private fun MainActivity.menuIconDrawable(icon: MenuIcon, color: Int): Drawable {
    val size = dp(22)
    val view = MenuIconView(this, icon, color)
    view.measure(
        View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
    )
    view.layout(0, 0, size, size)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    return BitmapDrawable(resources, bitmap).apply { setBounds(0, 0, size, size) }
}
