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
            activity.rippleRounded(cardSurfaceColor(if (enabled) 0x6E else 0x3A), 12)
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
        textSize = 11f
        setTextColor(if (highlighted) activity.textMain else activity.muted)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(0, activity.dp(3), 0, 0)
    })
    return tileBox
}

private fun SettingsController.quickToggleChip(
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
            activity.rippleRounded(
                ThemePaletteFactory.withAlpha(palette.accentColor, 0x33),
                13,
                ThemePaletteFactory.withAlpha(palette.accentColor, 0xA8),
                1
            )
        } else {
            activity.rippleRounded(cardSurfaceColor(0x5A), 13)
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

internal fun SettingsController.refreshQuickSheet() {
    quickBody.removeAllViews()
    val palette = activity.themePalette
    val curUrl = activity.state.activeDisplayUrl() ?: ""
    val curTitle = activity.state.activeDisplayTitle()
    val isRealWebPage = curUrl.startsWith("http://", ignoreCase = true) ||
        curUrl.startsWith("https://", ignoreCase = true)
    val curHost = if (isRealWebPage) (Uri.parse(curUrl).host?.ifBlank { null } ?: curUrl) else "新しいタブ"
    val isHttps = curUrl.startsWith("https://", ignoreCase = true)
    val iconTint = ThemePaletteFactory.withAlpha(activity.textMain, 0xDC)

    // 1. Site hero card + 4 quick tiles + Find in Page + Reader Mode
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
        text = curTitle?.ifBlank { curHost } ?: "サイト設定"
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
        hostRow.addView(
            LockIconView(activity, activity.muted),
            LinearLayout.LayoutParams(activity.dp(12), activity.dp(12)).apply {
                rightMargin = activity.dp(4)
            }
        )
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

    // Compact Back / Forward + Gear buttons in hero header
    val canBack = activity.isWebViewInitialized() && !activity.commandBarVisible && activity.webView.canGoBack()
    val canForward = activity.isWebViewInitialized() && !activity.commandBarVisible && activity.webView.canGoForward()
    fun navIconBtn(symbol: String, desc: String, enabled: Boolean, onClick: () -> Unit): TextView =
        TextView(activity).apply {
            text = symbol
            contentDescription = desc
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (enabled) iconTint else ThemePaletteFactory.withAlpha(activity.muted, 0x55))
            gravity = Gravity.CENTER
            background = activity.rounded(cardSurfaceColor(if (enabled) 0x70 else 0x38), 11)
            layoutParams = LinearLayout.LayoutParams(activity.dp(34), activity.dp(36)).apply {
                rightMargin = activity.dp(6)
            }
            isEnabled = enabled
            if (enabled) setOnClickListener { onClick() }
        }
    siteRow.addView(navIconBtn("‹", "前のページへ戻る", canBack) {
        hideQuickSheet(immediate = true)
        activity.closeSidebar()
        activity.goBackAnimated()
    })
    siteRow.addView(navIconBtn("›", "次のページへ進む", canForward) {
        hideQuickSheet(immediate = true)
        activity.closeSidebar()
        activity.goForwardAnimated()
    })

    val gearBtn = FrameLayout(activity).apply {
        contentDescription = "すべての設定"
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
    quickRow.addView(quickActionTile(ReloadIconView(activity, iconTint), "再読込", enabled = isRealWebPage) {
        if (activity.isWebViewInitialized()) activity.webView.reload()
        hideQuickSheet()
    }, quickLp(false))
    quickRow.addView(quickActionTile(CopyIconView(activity, iconTint), "コピー", enabled = isRealWebPage) {
        if (isRealWebPage) activity.copyTextToClipboard("URL", curUrl)
        hideQuickSheet()
    }, quickLp(false))
    quickRow.addView(quickActionTile(ShareIconView(activity, iconTint), "共有", enabled = isRealWebPage) {
        if (isRealWebPage) activity.shareUrl(curUrl, curTitle)
        hideQuickSheet()
    }, quickLp(false))
    val domainKey = normalizeZoomDomain(curUrl)
    val effectiveDesktop = activity.state.isDesktopModeForUrl(curUrl)
    quickRow.addView(quickActionTile(
        DesktopIconView(activity, if (effectiveDesktop) activity.textMain else iconTint),
        "PC版",
        highlighted = effectiveDesktop,
        enabled = isRealWebPage
    ) {
        if (domainKey != null) {
            val nowDesktop = activity.state.toggleDomainDesktopMode(curUrl) ?: false
            activity.showInfoSnackbar(
                if (nowDesktop) "$domainKey を PC版表示にしました" else "$domainKey をモバイル表示に戻しました"
            )
        } else {
            activity.state.setDefaultDesktopMode(!activity.state.desktopMode)
        }
        activity.saveState()
        activity.applyDesktopMode()
        if (activity.isWebViewInitialized()) activity.webView.reload()
        refreshQuickSheet()
    }, quickLp(true))
    heroCard.addView(quickRow)

    if (isRealWebPage) {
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

        val readerActive = activity.readerMode.isReaderModeShown()
        val readerBtn = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (readerActive) {
                activity.rounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x33),
                    12,
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0xA8),
                    1
                )
            } else {
                activity.rounded(cardSurfaceColor(0x6E), 12)
            }
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(8) }
            setOnClickListener {
                hideQuickSheet()
                activity.closeSidebar()
                activity.readerMode.toggleReaderMode()
            }
        }
        readerBtn.addView(
            ReaderIconView(activity, if (readerActive) palette.accentColor else iconTint),
            LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply {
                rightMargin = activity.dp(10)
            }
        )
        readerBtn.addView(TextView(activity).apply {
            text = if (readerActive) "リーダー表示を終了" else "リーダー表示"
            textSize = 13.5f
            typeface = if (readerActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        readerBtn.addView(TextView(activity).apply {
            text = if (readerActive) "ON" else "›"
            textSize = if (readerActive) 11f else 16f
            typeface = if (readerActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (readerActive) palette.accentColor else activity.muted)
        })
        heroCard.addView(readerBtn)

        val osActionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(8) }
        }
        fun compactBtn(label: String, onClick: () -> Unit): TextView = TextView(activity).apply {
            text = label
            textSize = 12.5f
            setTextColor(activity.textMain)
            gravity = Gravity.CENTER
            background = activity.rippleRounded(cardSurfaceColor(0x6E), 11)
            setPadding(activity.dp(8), activity.dp(9), activity.dp(8), activity.dp(9))
            setOnClickListener {
                activity.hapticTick(this)
                onClick()
            }
        }
        osActionRow.addView(
            compactBtn("ホームに追加") {
                hideQuickSheet()
                activity.pinShortcutToHomeScreen()
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(8) }
        )
        osActionRow.addView(
            compactBtn("印刷 / PDF") {
                hideQuickSheet()
                activity.closeSidebar()
                activity.printCurrentPage()
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        heroCard.addView(osActionRow)
    }
    quickBody.addView(heroCard)

    // 2. Per-domain zoom card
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
                activity.showInfoSnackbar(
                    "$domainKey の倍率を標準 (${activity.state.textZoom}%) に戻しました"
                )
                refreshQuickSheet()
            }
        } else null
    ))
    val siteCardRows = mutableListOf<View>(zoomRow)
    if (domainKey != null) {
        val siteDarkEffective = activity.state.isDarkModeForUrl(curUrl)
        val siteDarkCustom = activity.state.domainDarkModeForUrl(curUrl) != null
        val siteDarkRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activity.rippleBorderless(10)
            setPadding(activity.dp(14), activity.dp(11), activity.dp(14), activity.dp(11))
            setOnClickListener {
                activity.hapticTick(this)
                val nowDark = activity.state.toggleDomainDarkMode(curUrl) ?: return@setOnClickListener
                activity.saveState()
                activity.applyDarkMode()
                activity.showInfoSnackbar(
                    if (nowDark) "$domainKey でダークモードを有効にしました"
                    else "$domainKey をダークモード対象外にしました"
                )
                refreshQuickSheet()
            }
        }
        val siteDarkTexts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(8) }
        }
        siteDarkTexts.addView(TextView(activity).apply {
            text = "このサイトのダークモード"
            textSize = 14.5f
            setTextColor(activity.textMain)
        })
        siteDarkTexts.addView(TextView(activity).apply {
            text = when {
                siteDarkCustom && siteDarkEffective -> "カスタム ON · 全体設定に関わらず暗色化"
                siteDarkCustom -> "カスタム OFF · このサイトを除外中"
                siteDarkEffective -> "全体設定に連動（ON） · タップでこのサイトを除外"
                else -> "全体設定に連動（OFF） · タップでこのサイトだけ暗色化"
            }
            textSize = 11.5f
            setTextColor(if (siteDarkCustom) palette.accentColor else activity.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, activity.dp(2), 0, 0)
        })
        siteDarkRow.addView(siteDarkTexts)
        siteDarkRow.addView(TextView(activity).apply {
            text = if (siteDarkEffective) "ON" else "OFF"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (siteDarkEffective) palette.accentColor else activity.muted)
            background = activity.rounded(
                if (siteDarkEffective) ThemePaletteFactory.withAlpha(palette.accentColor, 0x2A)
                else cardSurfaceColor(0x55),
                8
            )
            setPadding(activity.dp(10), activity.dp(5), activity.dp(10), activity.dp(5))
        })
        siteCardRows += siteDarkRow
    }
    val zoomCard = cardGroup(*siteCardRows.toTypedArray()).apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(10) }
    }
    quickBody.addView(zoomCard)

    // 3. Compact 2-column quick toggles (Ad Block + Global Dark Mode)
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
            if (activity.isWebViewManagerInitialized()) activity.webViewManager.applyAdBlockSetting()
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
            activity.state.setDefaultDarkMode(!activity.state.darkMode)
            activity.saveState()
            activity.applyDarkMode()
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
