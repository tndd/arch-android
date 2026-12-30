package ai.muse.archproto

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
    val overlay = activeSheetOverlay ?: return
    val card = activeSheetCard
    val centered = activeSheetIsCentered
    activeSheetOverlay = null
    activeSheetCard = null
    activeSheetIsCentered = false
    // Release touch interception immediately so taps during the 150-180ms fade-out are never swallowed.
    overlay.isClickable = false
    overlay.setOnClickListener(null)
    card?.setOnTouchListener(null)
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
                    val currentOverlay = activeSheetOverlay
                    onPositive?.invoke()
                    if (activeSheetOverlay === currentOverlay) {
                        dismissActiveSheet()
                    }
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
        background = rounded(themePalette.tileBg, 11)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
