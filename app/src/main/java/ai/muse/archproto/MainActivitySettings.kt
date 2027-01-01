package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// ---- Two-Stage Settings Controller (Quick Sheet + Full-Screen Detail) ------

internal const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

internal class SettingsController(internal val activity: MainActivity) : OverlayPanel {

    val quickOverlay: FrameLayout
    val detailOverlay: LinearLayout

    private val quickCard: BottomSheetCardLayout
    private val detailBackIcon: BackArrowIconView
    private val detailTitleView: TextView
    internal val quickBody: LinearLayout
    internal val detailBody: LinearLayout
    private var quickOpen = false
    private var detailOpen = false

    init {
        quickOverlay = FrameLayout(activity).apply {
            setBackgroundColor(Color.argb(0x99, 8, 9, 22))
            elevation = activity.dpF(20)
            visibility = View.GONE
            alpha = 0f
            setOnClickListener { hideQuickSheet() }
        }
        quickCard = BottomSheetCardLayout(activity).apply {
            background = activity.sheetCardBackground()
            setPadding(activity.dp(18), activity.dp(4), activity.dp(18), activity.dp(18) + activity.lastBottomInset)
            onDismiss = { hideQuickSheet() }
        }
        val handle = activity.sheetHandleView()
        quickCard.handleArea = handle
        quickCard.addView(handle)

        quickBody = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val quickScroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            addView(quickBody)
        }
        quickCard.nestedScrollView = quickScroll
        quickCard.addView(quickScroll, LinearLayout.LayoutParams(-1, -2))
        quickOverlay.addView(quickCard, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            topMargin = activity.dp(64)
        })

        // Full-screen Detailed Settings overlay
        detailOverlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = detailBackground()
            elevation = activity.dpF(24)
            visibility = View.GONE
            setPadding(0, activity.lastTopInset, 0, activity.lastBottomInset)
            setOnTouchListener { _, _ -> true }
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(10), activity.dp(10), activity.dp(18), activity.dp(10))
        }
        val backBtn = FrameLayout(activity).apply {
            contentDescription = "戻る"
            layoutParams = LinearLayout.LayoutParams(activity.dp(TOUCH_TARGET_DP), activity.dp(TOUCH_TARGET_DP))
            setOnClickListener { hideDetailedSettings() }
        }
        detailBackIcon = BackArrowIconView(activity, activity.textMain)
        backBtn.addView(
            detailBackIcon,
            FrameLayout.LayoutParams(activity.dp(22), activity.dp(22), Gravity.CENTER)
        )
        header.addView(backBtn)
        detailTitleView = TextView(activity).apply {
            text = "設定"
            textSize = TextSize.PAGE_TITLE
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        header.addView(detailTitleView)
        detailOverlay.addView(header)

        detailBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(18), activity.dp(4), activity.dp(18), activity.dp(28))
        }
        val detailScroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            addView(detailBody, FrameLayout.LayoutParams(-1, -2))
        }
        detailOverlay.addView(detailScroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun detailBackground(): GradientDrawable {
        val p = activity.themePalette
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(p.sidebarTop, p.sidebarBottom)
        )
    }

    fun attachTo(root: FrameLayout) {
        root.addView(quickOverlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(detailOverlay, FrameLayout.LayoutParams(-1, -1))
    }

    override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
        quickCard.setPadding(
            activity.dp(18),
            activity.dp(4),
            activity.dp(18),
            activity.dp(18) + bottomInset
        )
        detailOverlay.setPadding(0, topInset, 0, bottomInset)
    }

    override fun applyTheme(palette: ThemePalette) {
        quickOverlay.setBackgroundColor(palette.scrimColor)
        quickCard.background = activity.sheetCardBackground()
        detailOverlay.background = detailBackground()
        detailBackIcon.tintColor = palette.textMain
        detailTitleView.setTextColor(palette.textMain)
        if (quickOpen) refreshQuickSheet()
        if (detailOpen) refreshDetailedSettings()
    }

    fun isShown(): Boolean = quickOpen || detailOpen

    fun syncIfVisible() {
        if (quickOpen) refreshQuickSheet()
        if (detailOpen) refreshDetailedSettings()
    }

    fun showQuickSheet() {
        refreshQuickSheet()
        quickOpen = true
        quickOverlay.visibility = View.VISIBLE
        quickOverlay.animate().cancel()
        quickCard.animate().cancel()
        quickOverlay.alpha = 0f
        quickOverlay.animate().alpha(1f).setDuration(180).start()
        quickCard.translationY = activity.dpF(380)
        quickCard.post {
            if (!quickOpen) return@post
            quickCard.translationY = quickCard.height.toFloat().coerceAtLeast(activity.dpF(260))
            quickCard.animate().translationY(0f).setDuration(220)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { notifyPanelShown() }
                .start()
        }
        activity.hideKeyboard()
        activity.syncSystemBarAppearance(animate = true)
    }

    fun hideQuickSheet(immediate: Boolean = false) {
        if (!quickOpen) return
        quickOpen = false
        quickOverlay.animate().cancel()
        quickCard.animate().cancel()
        if (immediate) {
            quickOverlay.visibility = View.GONE
            quickOverlay.alpha = 0f
            quickCard.translationY = 0f
            activity.syncSystemBarAppearance(animate = true)
            return
        }
        quickOverlay.animate().alpha(0f).setDuration(160).start()
        val h = quickCard.height.toFloat().coerceAtLeast(activity.dpF(260))
        quickCard.animate().translationY(h).setDuration(180)
            .withEndAction {
                quickOverlay.visibility = View.GONE
                quickCard.translationY = 0f
                activity.syncSystemBarAppearance(animate = true)
            }
            .start()
    }

    fun showDetailedSettings() {
        hideQuickSheet()
        refreshDetailedSettings()
        detailOpen = true
        detailOverlay.background = detailBackground()
        detailOverlay.visibility = View.VISIBLE
        detailOverlay.animate().cancel()
        val w = activity.root.width.toFloat().coerceAtLeast(activity.dpF(360))
        detailOverlay.translationX = w * 0.24f
        detailOverlay.alpha = 0f
        detailOverlay.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(220)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { notifyPanelShown() }
            .start()
        activity.hideKeyboard()
        activity.syncSystemBarAppearance(animate = true)
    }

    fun hideDetailedSettings() {
        if (!detailOpen) return
        detailOpen = false
        detailOverlay.animate().cancel()
        val w = activity.root.width.toFloat().coerceAtLeast(activity.dpF(360))
        detailOverlay.animate()
            .translationX(w * 0.24f)
            .alpha(0f)
            .setDuration(180)
            .withEndAction {
                detailOverlay.visibility = View.GONE
                detailOverlay.translationX = 0f
                detailOverlay.alpha = 1f
                activity.syncSystemBarAppearance(animate = true)
            }
            .start()
    }

    /**
     * 開くアニメーション中は、透明または画面外の要素が支援技術から見えない。
     * 表示し終えても通知は自動では出ないため、古い画面内容が残らないように知らせる。
     * 見えなかった要素は親の子一覧にも無いので、親である root から全体を更新する。
     */
    private fun notifyPanelShown() {
        val manager = activity.getSystemService(AccessibilityManager::class.java)
        if (manager?.isEnabled != true) return
        @Suppress("DEPRECATION") // 引数付きコンストラクタは API 30 以降
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        activity.root.sendAccessibilityEventUnchecked(event)
    }

    fun dismissActive(): Boolean {
        if (detailOpen) {
            hideDetailedSettings()
            return true
        }
        if (quickOpen) {
            hideQuickSheet()
            return true
        }
        return false
    }

    // ---- Shared UI building blocks (ThemePalette-aware) --------------------

    internal fun cardSurfaceColor(alpha: Int = 0x58): Int =
        ThemePaletteFactory.withAlpha(activity.themePalette.tileBg, alpha)

    private fun dividerColor(): Int =
        ThemePaletteFactory.withAlpha(activity.muted, 0x2E)

    private fun pillTrackColor(): Int =
        ThemePaletteFactory.withAlpha(activity.themePalette.commandBarCard, 0xB8)

    internal fun sectionLabel(text: String): TextView = TextView(activity).apply {
        this.text = text
        textSize = TextSize.SMALL
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ThemePaletteFactory.withAlpha(activity.muted, 0xCC))
        setPadding(activity.dp(6), activity.dp(16), activity.dp(6), activity.dp(7))
    }

    internal fun cardGroup(vararg rows: View): LinearLayout {
        val group = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.rounded(cardSurfaceColor(0x5A), 15)
        }
        rows.forEachIndexed { idx, row ->
            if (idx > 0) {
                group.addView(View(activity).apply {
                    setBackgroundColor(dividerColor())
                    layoutParams = LinearLayout.LayoutParams(-1, activity.dp(1)).apply {
                        leftMargin = activity.dp(14)
                        rightMargin = activity.dp(14)
                    }
                })
            }
            group.addView(row)
        }
        return group
    }

    internal fun toggleRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): View {
        val palette = activity.themePalette
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
        }
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                rightMargin = activity.dp(10)
            }
        }
        texts.addView(TextView(activity).apply {
            text = title
            textSize = TextSize.ITEM
            setTextColor(activity.textMain)
        })
        texts.addView(TextView(activity).apply {
            text = subtitle
            textSize = TextSize.SMALL
            setTextColor(activity.muted)
            setPadding(0, activity.dp(2), 0, 0)
        })
        row.addView(texts)
        val toggle = ArcToggleView(activity, palette.accentColor, palette.switchOffTrack, checked, activity::hapticTick, onChange)
        toggle.contentDescription = title
        row.addView(toggle)
        // スイッチだけでなく行全体で切り替えられるようにする。
        row.background = activity.rippleBorderless(12)
        row.minimumHeight = activity.dp(TOUCH_TARGET_DP)
        row.setOnClickListener { toggle.performClick() }
        return row
    }

    internal fun navRow(
        title: String,
        valueText: String? = null,
        danger: Boolean = false,
        leadingIcon: View? = null,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activity.rippleBorderless(12)
            setPadding(activity.dp(14), activity.dp(13), activity.dp(14), activity.dp(13))
            minimumHeight = activity.dp(TOUCH_TARGET_DP)
            setOnClickListener { onClick() }
        }
        if (leadingIcon != null) {
            row.addView(leadingIcon, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply {
                rightMargin = activity.dp(10)
            })
        }
        row.addView(TextView(activity).apply {
            text = title
            textSize = TextSize.ITEM
            setTextColor(if (danger) activity.themePalette.dangerText else activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (valueText != null) {
            row.addView(TextView(activity).apply {
                text = valueText
                textSize = TextSize.LABEL
                setTextColor(activity.muted)
                setPadding(activity.dp(6), 0, activity.dp(6), 0)
            })
        }
        row.addView(TextView(activity).apply {
            text = "›"
            textSize = 18f
            setTextColor(activity.muted)
        })
        return row
    }

    internal fun segmentedOptionRow(
        title: String,
        subtitle: String,
        options: List<Pair<Int, String>>,
        selectedValue: Int,
        onSelect: (Int) -> Unit
    ): LinearLayout {
        val palette = activity.themePalette
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
        }
        row.addView(TextView(activity).apply {
            text = title
            textSize = TextSize.ITEM
            setTextColor(activity.textMain)
        })
        row.addView(TextView(activity).apply {
            text = subtitle
            textSize = TextSize.SMALL
            setTextColor(activity.muted)
            setPadding(0, activity.dp(2), 0, activity.dp(10))
        })
        val segContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = activity.rounded(pillTrackColor(), 10)
            setPadding(activity.dp(3), activity.dp(3), activity.dp(3), activity.dp(3))
        }
        for ((value, label) in options) {
            val selected = selectedValue == value
            segContainer.addView(TextView(activity).apply {
                text = label
                textSize = TextSize.SMALL
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) activity.textMain else activity.muted)
                gravity = Gravity.CENTER
                background = if (selected) activity.rounded(palette.tileSelectedBg, 8) else null
                minHeight = activity.dp(TOUCH_TARGET_DP - 6)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener {
                    onSelect(value)
                    activity.hapticTick(this)
                }
            })
        }
        row.addView(segContainer)
        return row
    }

    internal fun zoomStepperPill(
        currentZoom: Int,
        highlighted: Boolean,
        onDecrease: () -> Unit,
        onIncrease: () -> Unit,
        trackColor: Int = pillTrackColor(),
        onResetTap: (() -> Unit)? = null
    ): LinearLayout {
        val palette = activity.themePalette
        val pill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (highlighted) {
                activity.rounded(
                    trackColor,
                    10,
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x99),
                    1
                )
            } else {
                activity.rounded(trackColor, 10)
            }
            setPadding(activity.dp(4), activity.dp(3), activity.dp(4), activity.dp(3))
        }
        pill.addView(TextView(activity).apply {
            text = "−"
            contentDescription = "倍率を下げる"
            textSize = 16f
            setTextColor(if (currentZoom > MIN_TEXT_ZOOM) activity.textMain else activity.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(40), activity.dp(TOUCH_TARGET_DP - 6))
            setOnClickListener {
                onDecrease()
                activity.hapticTick(this)
            }
        })
        pill.addView(TextView(activity).apply {
            text = "$currentZoom%"
            textSize = TextSize.LABEL
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (highlighted) palette.accentColor else activity.textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(50), activity.dp(TOUCH_TARGET_DP - 6))
            if (onResetTap != null) {
                setOnClickListener {
                    onResetTap()
                    activity.hapticTick(this)
                }
            }
        })
        pill.addView(TextView(activity).apply {
            text = "+"
            contentDescription = "倍率を上げる"
            textSize = 16f
            setTextColor(if (currentZoom < MAX_TEXT_ZOOM) activity.textMain else activity.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(40), activity.dp(TOUCH_TARGET_DP - 6))
            setOnClickListener {
                onIncrease()
                activity.hapticTick(this)
            }
        })
        return pill
    }
}
