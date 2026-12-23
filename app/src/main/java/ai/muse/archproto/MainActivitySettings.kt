package ai.muse.archproto

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// ---- Two-Stage Settings Controller (Quick Sheet + Full-Screen Detail) ------

internal const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

internal class SettingsController(private val activity: MainActivity) : OverlayPanel {

    val quickOverlay: FrameLayout
    val detailOverlay: LinearLayout

    private val quickCard: BottomSheetCardLayout
    private val quickBody: LinearLayout
    private val detailBody: LinearLayout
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
            layoutParams = LinearLayout.LayoutParams(activity.dp(40), activity.dp(40)).apply {
                rightMargin = activity.dp(6)
            }
            setOnClickListener { hideDetailedSettings() }
        }
        backBtn.addView(
            BackArrowIconView(activity, activity.textMain),
            FrameLayout.LayoutParams(activity.dp(22), activity.dp(22), Gravity.CENTER)
        )
        header.addView(backBtn)
        header.addView(TextView(activity).apply {
            text = "設定"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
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
        quickCard.background = activity.sheetCardBackground()
        detailOverlay.background = detailBackground()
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
            quickCard.translationY = quickCard.height.toFloat().coerceAtLeast(activity.dpF(260))
            quickCard.animate().translationY(0f).setDuration(220)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        activity.hideKeyboard()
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
            return
        }
        quickOverlay.animate().alpha(0f).setDuration(160).start()
        val h = quickCard.height.toFloat().coerceAtLeast(activity.dpF(260))
        quickCard.animate().translationY(h).setDuration(180)
            .withEndAction {
                quickOverlay.visibility = View.GONE
                quickCard.translationY = 0f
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
            .start()
        activity.hideKeyboard()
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
            }
            .start()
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

    private fun cardSurfaceColor(alpha: Int = 0x58): Int =
        ThemePaletteFactory.withAlpha(activity.themePalette.tileBg, alpha)

    private fun dividerColor(): Int =
        ThemePaletteFactory.withAlpha(activity.muted, 0x2E)

    private fun pillTrackColor(): Int =
        ThemePaletteFactory.withAlpha(activity.themePalette.commandBarCard, 0xB8)

    private fun sectionLabel(text: String): TextView = TextView(activity).apply {
        this.text = text
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ThemePaletteFactory.withAlpha(activity.muted, 0xCC))
        setPadding(activity.dp(6), activity.dp(16), activity.dp(6), activity.dp(7))
    }

    private fun cardGroup(vararg rows: View): LinearLayout {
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

    private fun toggleRow(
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
            textSize = 15f
            setTextColor(activity.textMain)
        })
        texts.addView(TextView(activity).apply {
            text = subtitle
            textSize = 12f
            setTextColor(activity.muted)
            setPadding(0, activity.dp(2), 0, 0)
        })
        row.addView(texts)
        row.addView(ArcToggleView(activity, palette.accentColor, checked, activity::hapticTick, onChange))
        return row
    }

    private fun navRow(
        title: String,
        valueText: String? = null,
        danger: Boolean = false,
        leadingIcon: View? = null,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(13), activity.dp(14), activity.dp(13))
            setOnClickListener { onClick() }
        }
        if (leadingIcon != null) {
            row.addView(leadingIcon, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply {
                rightMargin = activity.dp(10)
            })
        }
        row.addView(TextView(activity).apply {
            text = title
            textSize = 15f
            setTextColor(if (danger) Color.rgb(0xFF, 0x6B, 0x73) else activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (valueText != null) {
            row.addView(TextView(activity).apply {
                text = valueText
                textSize = 13.5f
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

    private fun quickActionTile(
        icon: View,
        label: String,
        highlighted: Boolean = false,
        onClick: () -> Unit
    ): View {
        val palette = activity.themePalette
        val tileBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = if (highlighted) {
                activity.rounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x3D),
                    12,
                    palette.accentColor,
                    1
                )
            } else {
                activity.rounded(cardSurfaceColor(0x6E), 12)
            }
            setPadding(activity.dp(4), activity.dp(11), activity.dp(4), activity.dp(9))
            setOnClickListener { onClick() }
        }
        tileBox.addView(icon, LinearLayout.LayoutParams(activity.dp(20), activity.dp(20)).apply {
            bottomMargin = activity.dp(4)
        })
        tileBox.addView(TextView(activity).apply {
            text = label
            textSize = 11f
            setTextColor(if (highlighted) activity.textMain else activity.muted)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, activity.dp(3), 0, 0)
        })
        return tileBox
    }

    private fun quickToggleChip(
        icon: View,
        label: String,
        checked: Boolean,
        onToggle: () -> Unit
    ): View {
        val palette = activity.themePalette
        val chip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (checked) {
                activity.rounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x33),
                    13,
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0xA8),
                    1
                )
            } else {
                activity.rounded(cardSurfaceColor(0x5A), 13)
            }
            setPadding(activity.dp(12), activity.dp(11), activity.dp(12), activity.dp(11))
            setOnClickListener {
                activity.hapticTick(this)
                onToggle()
            }
        }
        chip.addView(icon, LinearLayout.LayoutParams(activity.dp(17), activity.dp(17)).apply {
            rightMargin = activity.dp(8)
        })
        chip.addView(TextView(activity).apply {
            text = label
            textSize = 13f
            typeface = if (checked) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (checked) activity.textMain else activity.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        chip.addView(TextView(activity).apply {
            text = if (checked) "ON" else "OFF"
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (checked) palette.accentColor else activity.muted)
            setPadding(activity.dp(6), 0, 0, 0)
        })
        return chip
    }

    private fun segmentedOptionRow(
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
            textSize = 15f
            setTextColor(activity.textMain)
        })
        row.addView(TextView(activity).apply {
            text = subtitle
            textSize = 12f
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
                textSize = 12.5f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) activity.textMain else activity.muted)
                gravity = Gravity.CENTER
                background = if (selected) activity.rounded(palette.tileSelectedBg, 8) else null
                setPadding(0, activity.dp(7), 0, activity.dp(7))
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

    private fun zoomStepperPill(
        currentZoom: Int,
        highlighted: Boolean,
        onDecrease: () -> Unit,
        onIncrease: () -> Unit,
        onResetTap: (() -> Unit)? = null
    ): LinearLayout {
        val palette = activity.themePalette
        val pill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (highlighted) {
                activity.rounded(
                    pillTrackColor(),
                    10,
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x99),
                    1
                )
            } else {
                activity.rounded(pillTrackColor(), 10)
            }
            setPadding(activity.dp(4), activity.dp(3), activity.dp(4), activity.dp(3))
        }
        pill.addView(TextView(activity).apply {
            text = "−"
            textSize = 16f
            setTextColor(if (currentZoom > MIN_TEXT_ZOOM) activity.textMain else activity.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(32), activity.dp(30))
            setOnClickListener {
                onDecrease()
                activity.hapticTick(this)
            }
        })
        pill.addView(TextView(activity).apply {
            text = "$currentZoom%"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (highlighted) palette.accentColor else activity.textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(50), activity.dp(30))
            if (onResetTap != null) {
                setOnClickListener {
                    onResetTap()
                    activity.hapticTick(this)
                }
            }
        })
        pill.addView(TextView(activity).apply {
            text = "+"
            textSize = 16f
            setTextColor(if (currentZoom < MAX_TEXT_ZOOM) activity.textMain else activity.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(32), activity.dp(30))
            setOnClickListener {
                onIncrease()
                activity.hapticTick(this)
            }
        })
        return pill
    }

    // ---- Stage 1: Compact Quick Sheet (Pattern 2) --------------------------

    private fun refreshQuickSheet() {
        quickBody.removeAllViews()
        val palette = activity.themePalette
        val cur = activity.space.activeTab()
        val curUrl = cur?.url ?: ""
        val curHost = Uri.parse(curUrl).host?.ifBlank { null } ?: curUrl
        val isHttps = curUrl.startsWith("https://")
        val iconTint = ThemePaletteFactory.withAlpha(activity.textMain, 0xDC)

        // 1. Site hero card + 4 quick tiles + Find in Page
        val heroCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.rounded(cardSurfaceColor(0x5A), 16)
            setPadding(activity.dp(14), activity.dp(14), activity.dp(14), activity.dp(12))
        }
        val siteRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, activity.dp(12))
        }
        siteRow.addView(activity.faviconDot(curUrl, sizeDp = 30))
        val siteTexts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), 0, activity.dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        siteTexts.addView(TextView(activity).apply {
            text = cur?.title?.ifBlank { curHost } ?: "Site Control Center"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val hostRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, activity.dp(2), 0, 0)
        }
        if (isHttps) {
            hostRow.addView(LockIconView(activity, activity.muted), LinearLayout.LayoutParams(activity.dp(12), activity.dp(12)).apply {
                rightMargin = activity.dp(4)
            })
        }
        hostRow.addView(TextView(activity).apply {
            text = curHost
            textSize = 12f
            setTextColor(activity.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        siteTexts.addView(hostRow)
        siteRow.addView(siteTexts)

        // Compact gear shortcut button in hero header
        val gearBtn = FrameLayout(activity).apply {
            background = activity.rounded(cardSurfaceColor(0x70), 11)
            layoutParams = LinearLayout.LayoutParams(activity.dp(36), activity.dp(36))
            setOnClickListener { showDetailedSettings() }
        }
        gearBtn.addView(
            SettingsGearIconView(activity, iconTint),
            FrameLayout.LayoutParams(activity.dp(19), activity.dp(19), Gravity.CENTER)
        )
        siteRow.addView(gearBtn)
        heroCard.addView(siteRow)

        val quickRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val quickLp = { isLast: Boolean ->
            LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (!isLast) rightMargin = activity.dp(8)
            }
        }
        quickRow.addView(quickActionTile(ReloadIconView(activity, iconTint), "再読込") {
            if (activity.isWebViewInitialized()) activity.webView.reload()
            hideQuickSheet()
        }, quickLp(false))
        quickRow.addView(quickActionTile(CopyIconView(activity, iconTint), "コピー") {
            if (curUrl.isNotBlank()) activity.copyTextToClipboard("URL", curUrl)
            hideQuickSheet()
        }, quickLp(false))
        quickRow.addView(quickActionTile(ShareIconView(activity, iconTint), "共有") {
            if (curUrl.isNotBlank()) activity.shareUrl(curUrl, cur?.title)
            hideQuickSheet()
        }, quickLp(false))
        quickRow.addView(quickActionTile(
            DesktopIconView(activity, if (activity.state.desktopMode) activity.textMain else iconTint),
            "PC版",
            highlighted = activity.state.desktopMode
        ) {
            activity.state.desktopMode = !activity.state.desktopMode
            activity.saveState()
            activity.applyDesktopMode()
            if (activity.isWebViewInitialized()) activity.webView.reload()
            refreshQuickSheet()
        }, quickLp(true))
        heroCard.addView(quickRow)

        val findBtn = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activity.rounded(cardSurfaceColor(0x6E), 12)
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(10) }
            setOnClickListener {
                hideQuickSheet()
                activity.showFindInPage()
            }
        }
        findBtn.addView(SearchIconView(activity, iconTint), LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply {
            rightMargin = activity.dp(10)
        })
        findBtn.addView(TextView(activity).apply {
            text = "ページ内を検索"
            textSize = 13.5f
            setTextColor(activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        findBtn.addView(TextView(activity).apply {
            text = "›"
            textSize = 16f
            setTextColor(activity.muted)
        })
        heroCard.addView(findBtn)
        quickBody.addView(heroCard)

        // 2. Per-domain zoom card
        val domainKey = normalizeZoomDomain(curUrl)
        val effectiveZoom = activity.state.effectiveTextZoomForUrl(curUrl)
        val isCustomDomain = domainKey != null && activity.state.hasCustomDomainZoom(curUrl)
        val zoomRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(11), activity.dp(14), activity.dp(11))
        }
        val zoomTexts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                rightMargin = activity.dp(8)
            }
        }
        zoomTexts.addView(TextView(activity).apply {
            text = if (domainKey != null) "このサイトの倍率" else "基本の画面倍率"
            textSize = 14.5f
            setTextColor(activity.textMain)
        })
        zoomTexts.addView(TextView(activity).apply {
            text = when {
                domainKey == null -> "全サイト共通のデフォルト設定"
                isCustomDomain -> "カスタム · 数値タップで標準(${activity.state.textZoom}%)へ"
                else -> "標準 (${activity.state.textZoom}%) · このサイト専用に調整"
            }
            textSize = 11.5f
            setTextColor(if (isCustomDomain) palette.accentColor else activity.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, activity.dp(2), 0, 0)
        })
        zoomRow.addView(zoomTexts)
        zoomRow.addView(zoomStepperPill(
            currentZoom = effectiveZoom,
            highlighted = isCustomDomain,
            onDecrease = {
                val next = (effectiveZoom - TEXT_ZOOM_STEP).coerceAtLeast(MIN_TEXT_ZOOM)
                if (domainKey != null) {
                    activity.state.setDomainTextZoom(curUrl, next)
                } else {
                    activity.state.setDefaultTextZoom(next)
                }
                activity.saveState()
                activity.applyTextZoom()
                refreshQuickSheet()
            },
            onIncrease = {
                val next = (effectiveZoom + TEXT_ZOOM_STEP).coerceAtMost(MAX_TEXT_ZOOM)
                if (domainKey != null) {
                    activity.state.setDomainTextZoom(curUrl, next)
                } else {
                    activity.state.setDefaultTextZoom(next)
                }
                activity.saveState()
                activity.applyTextZoom()
                refreshQuickSheet()
            },
            onResetTap = if (isCustomDomain) {
                {
                    activity.state.resetDomainTextZoom(curUrl)
                    activity.saveState()
                    activity.applyTextZoom()
                    Toast.makeText(
                        activity,
                        "$domainKey の倍率を標準 (${activity.state.textZoom}%) に戻しました",
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshQuickSheet()
                }
            } else null
        ))
        val zoomCard = cardGroup(zoomRow).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(10) }
        }
        quickBody.addView(zoomCard)

        // 3. Pattern 2: Compact 2-column quick toggles (Ad Block + Dark Mode)
        val toggleChipRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(10) }
        }
        toggleChipRow.addView(
            quickToggleChip(
                icon = ShieldIconView(activity, if (activity.state.adBlock) palette.accentColor else activity.muted),
                label = "広告ブロック",
                checked = activity.state.adBlock
            ) {
                activity.state.adBlock = !activity.state.adBlock
                activity.saveState()
                if (activity.isWebViewInitialized()) activity.webView.reload()
                refreshQuickSheet()
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(8) }
        )
        toggleChipRow.addView(
            quickToggleChip(
                icon = MoonIconView(activity, if (activity.state.darkMode) palette.accentColor else activity.muted),
                label = "ダークモード",
                checked = activity.state.darkMode
            ) {
                activity.state.darkMode = !activity.state.darkMode
                activity.saveState()
                activity.applyDarkMode()
                if (activity.isWebViewInitialized()) activity.webView.reload()
                refreshQuickSheet()
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        quickBody.addView(toggleChipRow)

        // 4. Footer entry to full-screen Detailed Settings
        val allSettingsCard = cardGroup(
            navRow(
                title = "すべての設定",
                leadingIcon = SettingsGearIconView(activity, iconTint)
            ) {
                showDetailedSettings()
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(10) }
        }
        quickBody.addView(allSettingsCard)
    }

    // ---- Stage 2: Full-Screen Detailed Settings ----------------------------

    private fun refreshDetailedSettings() {
        detailBody.removeAllViews()

        // 1. Display
        detailBody.addView(sectionLabel("表示"))
        val defaultZoomRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(11), activity.dp(14), activity.dp(11))
        }
        val defaultZoomTexts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(8) }
        }
        defaultZoomTexts.addView(TextView(activity).apply {
            text = "基本の画面倍率"
            textSize = 15f
            setTextColor(activity.textMain)
        })
        defaultZoomTexts.addView(TextView(activity).apply {
            text = "サイト別設定がないページに適用"
            textSize = 12f
            setTextColor(activity.muted)
            setPadding(0, activity.dp(2), 0, 0)
        })
        defaultZoomRow.addView(defaultZoomTexts)
        defaultZoomRow.addView(zoomStepperPill(
            currentZoom = activity.state.textZoom,
            highlighted = activity.state.textZoom != 100,
            onDecrease = {
                activity.state.setDefaultTextZoom(activity.state.textZoom - TEXT_ZOOM_STEP)
                activity.saveState()
                activity.applyTextZoom()
                refreshDetailedSettings()
            },
            onIncrease = {
                activity.state.setDefaultTextZoom(activity.state.textZoom + TEXT_ZOOM_STEP)
                activity.saveState()
                activity.applyTextZoom()
                refreshDetailedSettings()
            },
            onResetTap = if (activity.state.textZoom != 100) {
                {
                    activity.state.setDefaultTextZoom(100)
                    activity.saveState()
                    activity.applyTextZoom()
                    refreshDetailedSettings()
                }
            } else null
        ))

        val customZoomCount = activity.state.domainTextZooms.size
        val domainZoomsRow = navRow(
            title = "サイト別の画面倍率",
            valueText = if (customZoomCount == 0) "なし" else "${customZoomCount}件"
        ) {
            showDomainZoomManager()
        }

        detailBody.addView(cardGroup(
            defaultZoomRow,
            domainZoomsRow,
            toggleRow("ダークモード", "ページを自動で暗色化", activity.state.darkMode) { on ->
                activity.state.darkMode = on
                activity.saveState()
                activity.applyDarkMode()
                if (activity.isWebViewInitialized()) activity.webView.reload()
            }
        ))

        // 2. Privacy & Media
        detailBody.addView(sectionLabel("プライバシーとメディア"))
        detailBody.addView(cardGroup(
            toggleRow("広告ブロック", "広告・トラッカーを遮断（YouTube対応）", activity.state.adBlock) { on ->
                activity.state.adBlock = on
                activity.saveState()
                if (activity.isWebViewInitialized()) activity.webView.reload()
            },
            toggleRow("バックグラウンド再生", "画面外でも動画・音楽の再生と通知プレイヤーを維持", activity.state.backgroundPlayback) { on ->
                activity.state.backgroundPlayback = on
                activity.saveState()
                if (!on) activity.stopBackgroundMedia()
                if (activity.isWebViewInitialized()) activity.webView.reload()
            }
        ))

        // 3. Tabs & Startup
        detailBody.addView(sectionLabel("タブと起動"))
        val startupNewTabRow = segmentedOptionRow(
            title = "起動時の新しいタブ",
            subtitle = "超過後またはアプリ終了後の再起動で検索画面を開く",
            options = listOf(0 to "毎回", 15 to "15分", 60 to "1時間", -1 to "オフ"),
            selectedValue = activity.state.startupNewTabMinutes
        ) { minutes ->
            activity.state.startupNewTabMinutes = minutes
            activity.saveState()
            refreshDetailedSettings()
        }
        val autoCloseRow = segmentedOptionRow(
            title = "タブの自動削除",
            subtitle = "未使用のフロータブを自動で削除（アーカイブには残さない）",
            options = listOf(12 to "12時間", 24 to "24時間", 168 to "7日", 0 to "オフ"),
            selectedValue = activity.state.autoCloseHours
        ) { hours ->
            activity.state.autoCloseHours = hours
            activity.saveState()
            refreshDetailedSettings()
        }
        detailBody.addView(cardGroup(startupNewTabRow, autoCloseRow))

        // 4. General
        detailBody.addView(sectionLabel("一般"))
        detailBody.addView(cardGroup(
            navRow("検索エンジン", CommandSearch.searchEngineLabel(activity.state.searchEngine)) {
                val ids = listOf("google", "duckduckgo", "kagi", "perplexity")
                val labels = ids.map { id ->
                    val name = CommandSearch.searchEngineLabel(id)
                    if (id == activity.state.searchEngine) "● $name" else name
                }
                activity.showDarkMenuDialog("検索エンジン", labels) { which ->
                    activity.state.searchEngine = ids[which]
                    activity.saveState()
                    refreshDetailedSettings()
                }
            },
            navRow("デフォルトブラウザに設定") {
                try {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                } catch (_: Exception) {
                    Toast.makeText(activity, "システム設定から変更できます", Toast.LENGTH_SHORT).show()
                }
            }
        ))

        // 5. Data
        detailBody.addView(sectionLabel("データ"))
        detailBody.addView(cardGroup(
            navRow("閲覧データ・Cookie を消去", danger = true) {
                val msg = TextView(activity).apply {
                    text = "Cookie・キャッシュ・履歴をすべて消去しますか？"
                    textSize = 14.5f
                    setTextColor(activity.muted)
                }
                activity.showDarkDialog("閲覧データを消去", msg, positiveLabel = "消去", danger = true) {
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    WebStorage.getInstance().deleteAllData()
                    for (wv in activity.webViewPool.values) wv.clearCache(true)
                    activity.state.history.clear()
                    activity.saveState()
                    Toast.makeText(activity, "閲覧データを消去しました", Toast.LENGTH_SHORT).show()
                }
            }
        ))
    }

    private fun showDomainZoomManager() {
        val entries = activity.state.domainTextZooms.entries.sortedBy { it.key }
        if (entries.isEmpty()) {
            Toast.makeText(activity, "サイト別の倍率設定はありません", Toast.LENGTH_SHORT).show()
            return
        }
        val items = entries.map { (domain, zoom) -> "$domain（$zoom%）— 標準に戻す" } +
            listOf("すべて消去（標準 ${activity.state.textZoom}% に戻す）")
        activity.showDarkMenuDialog("サイト別の画面倍率", items) { which ->
            if (which == entries.size) {
                activity.state.clearAllDomainTextZooms()
                activity.saveState()
                activity.applyTextZoom()
                Toast.makeText(activity, "サイト別の倍率をすべてリセットしました", Toast.LENGTH_SHORT).show()
            } else {
                val domain = entries[which].key
                activity.state.domainTextZooms.remove(domain)
                activity.saveState()
                activity.applyTextZoom()
                Toast.makeText(activity, "$domain を標準倍率に戻しました", Toast.LENGTH_SHORT).show()
            }
            refreshDetailedSettings()
        }
    }
}

// ---- MainActivity compatibility entry points -------------------------------

internal fun MainActivity.showSettingsPage() {
    if (isSettingsControllerInitialized()) settingsController.showQuickSheet()
}

internal fun MainActivity.hideSettingsPage() {
    if (isSettingsControllerInitialized()) settingsController.dismissActive()
}

internal fun MainActivity.isSettingsPageShown(): Boolean =
    isSettingsControllerInitialized() && settingsController.isShown()

internal fun MainActivity.syncSettingsSwitches() {
    if (isSettingsControllerInitialized()) settingsController.syncIfVisible()
}

internal fun MainActivity.applyTextZoomForWebView(wv: WebView, url: String?) {
    val target = state.effectiveTextZoomForUrl(url)
    if (wv.settings.textZoom != target) {
        wv.settings.textZoom = target
    }
}

internal fun MainActivity.applyTextZoom() {
    for ((tabId, wv) in webViewPool) {
        val url = wv.url?.takeIf { it.isNotBlank() } ?: findTabById(tabId)?.url
        applyTextZoomForWebView(wv, url)
    }
}

internal fun MainActivity.applyDesktopMode() {
    for (wv in webViewPool.values) {
        wv.settings.userAgentString = if (state.desktopMode) DESKTOP_USER_AGENT else null
        wv.settings.useWideViewPort = true
    }
}
