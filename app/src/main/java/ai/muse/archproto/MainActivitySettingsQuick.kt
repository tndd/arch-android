package ai.muse.archproto

import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

// ---- Stage 1: Compact Quick Sheet (Site Control Center) --------------------

private fun SettingsController.quickControlColor(): Int = cardSurfaceColor(0x6E)

private fun SettingsController.quickActionTile(
    icon: View,
    label: String,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
): View {
    val palette = activity.themePalette
    val tileBox = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = if (highlighted) {
            activity.rippleRounded(
                ThemePaletteFactory.withAlpha(palette.accentColor, 0x3D),
                12,
                palette.accentColor,
                1
            )
        } else {
            activity.rippleRounded(if (enabled) quickControlColor() else cardSurfaceColor(0x3A), 12)
        }
        alpha = if (enabled) 1f else 0.45f
        isEnabled = enabled
        setPadding(activity.dp(4), activity.dp(11), activity.dp(4), activity.dp(9))
        if (enabled) setOnClickListener { onClick() }
    }
    tileBox.addView(icon, LinearLayout.LayoutParams(activity.dp(20), activity.dp(20)).apply {
        bottomMargin = activity.dp(4)
    })
    tileBox.addView(TextView(activity).apply {
        text = label
        textSize = TextSize.CAPTION
        setTextColor(if (highlighted) activity.textMain else activity.muted)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(0, activity.dp(3), 0, 0)
    })
    return tileBox
}

/** アイコン・名前・右端の印を横に並べた、1行の操作ボタン。 */
private fun SettingsController.quickActionRow(
    icon: View,
    label: String,
    trailing: String = "›",
    highlighted: Boolean = false,
    topMarginDp: Int,
    onClick: () -> Unit
): View {
    val accent = activity.themePalette.accentColor
    val row = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = activity.dp(TOUCH_TARGET_DP)
        background = if (highlighted) {
            activity.rippleRounded(
                ThemePaletteFactory.withAlpha(accent, 0x33), 12,
                ThemePaletteFactory.withAlpha(accent, 0xA8), 1
            )
        } else {
            activity.rippleRounded(quickControlColor(), 12)
        }
        setPadding(activity.dp(12), 0, activity.dp(12), 0)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(topMarginDp) }
        setOnClickListener { onClick() }
    }
    row.addView(icon, LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply {
        rightMargin = activity.dp(10)
    })
    row.addView(TextView(activity).apply {
        text = label
        textSize = TextSize.LABEL
        typeface = if (highlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setTextColor(activity.textMain)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    row.addView(TextView(activity).apply {
        text = trailing
        textSize = if (highlighted) TextSize.CAPTION else TextSize.TITLE
        typeface = if (highlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setTextColor(if (highlighted) accent else activity.muted)
    })
    return row
}

/** サイト設定に表示するページの情報。Web ページを開いていないときは作らない。 */
private class SiteContext(val url: String, val title: String?, val host: String, val domain: String)

private fun SettingsController.currentSite(): SiteContext? {
    val url = activity.state.activeDisplayUrl() ?: return null
    val domain = normalizeZoomDomain(url) ?: return null
    val host = Uri.parse(url).host?.ifBlank { null } ?: url
    return SiteContext(url, activity.state.activeDisplayTitle(), host, domain)
}

/** 「このサイト」はサイト別に保存される設定と操作だけ、「全体」は全サイトに効く設定だけを置く。 */
internal fun SettingsController.refreshQuickSheet() {
    quickBody.removeAllViews()
    currentSite()?.let { site ->
        quickBody.addView(sectionLabel("このサイト"))
        quickBody.addView(siteActionsCard(site))
        quickBody.addView(cardGroup(siteZoomRow(site), siteDarkRow(site)).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(10) }
        })
    }
    quickBody.addView(sectionLabel("全体"))
    quickBody.addView(cardGroup(
        toggleRow("広告ブロック", "すべてのサイトに適用", activity.state.adBlock, ::setAdBlock),
        navRow(
            title = "すべての設定",
            leadingIcon = SettingsGearIconView(activity, quickIconTint())
        ) {
            showDetailedSettings()
        }.apply { contentDescription = "すべての設定" }
    ))
}

private fun SettingsController.quickIconTint(): Int =
    ThemePaletteFactory.withAlpha(activity.textMain, 0xDC)

internal fun SettingsController.setAdBlock(enabled: Boolean) {
    activity.state.adBlock = enabled
    activity.saveState()
    if (activity.isWebViewManagerInitialized()) activity.webViewManager.applyAdBlockSetting()
    if (activity.isWebViewInitialized()) activity.webView.reload()
}

private fun SettingsController.siteActionsCard(site: SiteContext): View {
    val card = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = activity.rounded(cardSurfaceColor(0x5A), 16)
        setPadding(activity.dp(14), activity.dp(8), activity.dp(14), activity.dp(12))
    }
    card.addView(siteHeader(site))
    card.addView(siteTiles(site))
    card.addView(quickActionRow(SearchIconView(activity, quickIconTint()), "ページ内を検索", topMarginDp = 10) {
        hideQuickSheet()
        activity.showFindInPage()
    })
    val readerActive = activity.readerMode.isReaderModeShown()
    card.addView(quickActionRow(
        ReaderIconView(activity, if (readerActive) activity.themePalette.accentColor else quickIconTint()),
        if (readerActive) "リーダー表示を終了" else "リーダー表示",
        trailing = if (readerActive) "ON" else "›",
        highlighted = readerActive,
        topMarginDp = 8
    ) {
        hideQuickSheet()
        activity.closeSidebar()
        activity.readerMode.toggleReaderMode()
    })
    card.addView(siteExportRow())
    return card
}

private fun SettingsController.siteHeader(site: SiteContext): View {
    val header = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, activity.dp(8))
    }
    header.addView(activity.faviconDot(site.url, sizeDp = 30))
    val texts = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(activity.dp(12), 0, activity.dp(8), 0)
    }
    texts.addView(TextView(activity).apply {
        text = site.title?.ifBlank { null } ?: site.host
        textSize = TextSize.ITEM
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
    if (site.url.startsWith("https://", ignoreCase = true)) {
        hostRow.addView(
            LockIconView(activity, activity.muted),
            LinearLayout.LayoutParams(activity.dp(12), activity.dp(12)).apply { rightMargin = activity.dp(4) }
        )
    }
    hostRow.addView(TextView(activity).apply {
        text = site.host
        textSize = TextSize.SMALL
        setTextColor(activity.muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    texts.addView(hostRow)
    header.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

    val pageVisible = activity.isWebViewInitialized() && !activity.commandBarVisible
    header.addView(historyStepButton("‹", "前のページへ戻る", pageVisible && activity.webView.canGoBack()) {
        activity.goBackAnimated()
    })
    header.addView(historyStepButton("›", "次のページへ進む", pageVisible && activity.webView.canGoForward()) {
        activity.goForwardAnimated()
    }, LinearLayout.LayoutParams(activity.dp(TOUCH_TARGET_DP), activity.dp(TOUCH_TARGET_DP)).apply {
        leftMargin = activity.dp(6)
    })
    return header
}

private fun SettingsController.historyStepButton(
    symbol: String,
    description: String,
    enabled: Boolean,
    navigate: () -> Unit
): View = TextView(activity).apply {
    text = symbol
    contentDescription = description
    textSize = TextSize.TITLE
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(if (enabled) quickIconTint() else ThemePaletteFactory.withAlpha(activity.muted, 0x55))
    gravity = Gravity.CENTER
    background = activity.rippleRounded(cardSurfaceColor(if (enabled) 0x70 else 0x38), 11)
    layoutParams = LinearLayout.LayoutParams(activity.dp(TOUCH_TARGET_DP), activity.dp(TOUCH_TARGET_DP))
    isEnabled = enabled
    if (enabled) setOnClickListener {
        hideQuickSheet(immediate = true)
        activity.closeSidebar()
        navigate()
    }
}

private fun SettingsController.siteTiles(site: SiteContext): View {
    val tint = quickIconTint()
    val desktop = activity.state.isDesktopModeForUrl(site.url)
    val tiles = listOf(
        quickActionTile(ReloadIconView(activity, tint), "再読込") {
            if (activity.isWebViewInitialized()) activity.webView.reload()
            hideQuickSheet()
        },
        quickActionTile(CopyIconView(activity, tint), "コピー") {
            activity.copyTextToClipboard("URL", site.url)
            hideQuickSheet()
        },
        quickActionTile(ShareIconView(activity, tint), "共有") {
            activity.shareUrl(site.url, site.title)
            hideQuickSheet()
        },
        quickActionTile(
            DesktopIconView(activity, if (desktop) activity.textMain else tint),
            "PC版",
            highlighted = desktop
        ) { toggleSiteDesktop(site) }
    )
    return LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        tiles.forEachIndexed { index, tile ->
            addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) leftMargin = activity.dp(8)
            })
        }
    }
}

private fun SettingsController.toggleSiteDesktop(site: SiteContext) {
    val nowDesktop = activity.state.toggleDomainDesktopMode(site.url) ?: return
    activity.showInfoSnackbar(
        if (nowDesktop) "${site.domain} を PC版表示にしました" else "${site.domain} をモバイル表示に戻しました"
    )
    activity.saveState()
    activity.applyDesktopMode()
    if (activity.isWebViewInitialized()) activity.webView.reload()
    refreshQuickSheet()
}

private fun SettingsController.siteExportRow(): View {
    fun button(label: String, onClick: () -> Unit): TextView = TextView(activity).apply {
        text = label
        textSize = TextSize.LABEL
        setTextColor(activity.textMain)
        gravity = Gravity.CENTER
        minHeight = activity.dp(TOUCH_TARGET_DP)
        background = activity.rippleRounded(quickControlColor(), 11)
        setOnClickListener {
            activity.hapticTick(this)
            onClick()
        }
    }
    return LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(8) }
        addView(button("ホームに追加") {
            hideQuickSheet()
            activity.pinShortcutToHomeScreen()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(8) })
        addView(button("印刷 / PDF") {
            hideQuickSheet()
            activity.closeSidebar()
            activity.printCurrentPage()
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }
}

private fun SettingsController.siteZoomRow(site: SiteContext): View {
    val state = activity.state
    val zoom = state.effectiveTextZoomForUrl(site.url)
    val custom = state.hasCustomDomainZoom(site.url)
    fun changed() {
        activity.saveState()
        activity.applyTextZoom()
        refreshQuickSheet()
    }
    fun setZoom(next: Int) {
        state.setDomainTextZoom(site.url, next)
        changed()
    }
    val row = siteSettingRow(
        "画面倍率",
        if (custom) "このサイト専用 · 数値タップで全体の${state.textZoom}%へ" else "全体の設定（${state.textZoom}%）に連動",
        custom
    )
    row.addView(zoomStepperPill(
        currentZoom = zoom,
        trackColor = quickControlColor(),
        highlighted = custom,
        onDecrease = { setZoom(zoom - TEXT_ZOOM_STEP) },
        onIncrease = { setZoom(zoom + TEXT_ZOOM_STEP) },
        onResetTap = if (custom) {
            {
                state.resetDomainTextZoom(site.url)
                activity.showInfoSnackbar("${site.domain} の倍率を標準 (${state.textZoom}%) に戻しました")
                changed()
            }
        } else null
    ))
    return row
}

private fun SettingsController.siteDarkRow(site: SiteContext): View {
    val palette = activity.themePalette
    val enabled = activity.state.isDarkModeForUrl(site.url)
    val custom = activity.state.domainDarkModeForUrl(site.url) != null
    val row = siteSettingRow(
        "ダークモード",
        if (custom) "このサイト専用" else "全体の設定（${if (enabled) "ON" else "OFF"}）に連動",
        custom
    )
    val toggle = ArcToggleView(
        activity, palette.accentColor, palette.switchOffTrack, enabled, activity::hapticTick
    ) {
        activity.state.toggleDomainDarkMode(site.url)
        activity.saveState()
        activity.applyDarkMode()
        refreshQuickSheet()
    }
    toggle.contentDescription = "このサイトのダークモード"
    row.addView(toggle)
    row.background = activity.rippleBorderless(10)
    row.setOnClickListener { toggle.performClick() }
    return row
}

/** サイト別の値を持つ設定の左側。全体と違う値のときは説明を強調色にする。 */
private fun SettingsController.siteSettingRow(title: String, description: String, custom: Boolean): LinearLayout {
    val texts = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(activity).apply {
            text = title
            textSize = TextSize.ITEM
            setTextColor(activity.textMain)
        })
        addView(TextView(activity).apply {
            text = description
            textSize = TextSize.SMALL
            setTextColor(if (custom) activity.themePalette.accentColor else activity.muted)
            maxLines = 2
            setPadding(0, activity.dp(2), 0, 0)
        })
    }
    return LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = activity.dp(TOUCH_TARGET_DP)
        setPadding(activity.dp(14), activity.dp(9), activity.dp(14), activity.dp(9))
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(8) })
    }
}

// ---- MainActivity compatibility entry points -------------------------------

internal fun MainActivity.showSettingsPage() {
    if (uiReady) settingsController.showQuickSheet()
}

internal fun MainActivity.hideSettingsPage() {
    if (uiReady) settingsController.dismissActive()
}

internal fun MainActivity.isSettingsPageShown(): Boolean =
    uiReady && settingsController.isShown()

internal fun MainActivity.syncSettingsSwitches() {
    if (uiReady) settingsController.syncIfVisible()
}

internal fun MainActivity.applyTextZoomForWebView(wv: WebView, url: String?) {
    val target = state.effectiveTextZoomForUrl(url)
    if (wv.settings.textZoom != target) {
        wv.settings.textZoom = target
    }
}

internal fun MainActivity.applyTextZoom() {
    for ((tabId, wv) in webViewPool) {
        val url = wv.url?.takeIf { it.isNotBlank() }
            ?: findTabById(tabId)?.url
            ?: state.findFavoriteByTabId(tabId)?.effectiveUrl
        applyTextZoomForWebView(wv, url)
    }
}

internal fun MainActivity.applyDesktopModeForWebView(wv: WebView, url: String?) {
    val wantDesktop = state.isDesktopModeForUrl(url)
    val targetUa = if (wantDesktop) DESKTOP_USER_AGENT else null
    val currentlyDesktop = wv.settings.userAgentString == DESKTOP_USER_AGENT
    if (wantDesktop != currentlyDesktop) {
        wv.settings.userAgentString = targetUa
    }
    wv.settings.useWideViewPort = true
}

internal fun MainActivity.applyDesktopMode() {
    for ((tabId, wv) in webViewPool) {
        val url = wv.url?.takeIf { it.isNotBlank() }
            ?: findTabById(tabId)?.url
            ?: state.findFavoriteByTabId(tabId)?.effectiveUrl
        applyDesktopModeForWebView(wv, url)
    }
}
