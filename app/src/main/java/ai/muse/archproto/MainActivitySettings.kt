package ai.muse.archproto

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// ---- Site Control Center (Bottom Sheet) ------------------------------------

internal const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

internal fun MainActivity.buildSettingsPage(): FrameLayout {
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.argb(0x99, 8, 9, 22))
        elevation = dpF(20)
        visibility = View.GONE
        alpha = 0f
        setOnClickListener { hideSettingsPage() }
    }
    settingsSheetCard = BottomSheetCardLayout(this).apply {
        background = sheetCardBackground()
        setPadding(dp(18), dp(4), dp(18), dp(18) + lastBottomInset)
        onDismiss = { hideSettingsPage() }
    }
    val handle = sheetHandleView()
    (settingsSheetCard as BottomSheetCardLayout).handleArea = handle
    settingsSheetCard.addView(handle)

    settingsSheetBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val scroll = ScrollView(this).apply {
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(settingsSheetBody)
    }
    (settingsSheetCard as BottomSheetCardLayout).nestedScrollView = scroll
    settingsSheetCard.addView(scroll, LinearLayout.LayoutParams(-1, -2))
    overlay.addView(settingsSheetCard, FrameLayout.LayoutParams(-1, -2).apply {
        gravity = Gravity.BOTTOM
        topMargin = dp(64)
    })
    return overlay
}

private fun MainActivity.sheetSectionLabel(text: String): TextView = TextView(this).apply {
    this.text = text
    textSize = 12f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(Color.argb(0xB3, 0xA3, 0xA8, 0xC2))
    setPadding(dp(6), dp(16), dp(6), dp(7))
}

private fun MainActivity.sheetCardGroup(vararg rows: View): LinearLayout {
    val group = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.argb(0x48, 0x36, 0x3C, 0x5F), 15)
    }
    rows.forEachIndexed { idx, row ->
        if (idx > 0) {
            group.addView(View(this).apply {
                setBackgroundColor(Color.argb(0x2E, 0xA3, 0xA8, 0xC2))
                layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
                    leftMargin = dp(14)
                    rightMargin = dp(14)
                }
            })
        }
        group.addView(row)
    }
    return group
}

private fun MainActivity.sheetToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) }
    }
    texts.addView(TextView(this).apply {
        text = title
        textSize = 15f
        setTextColor(textMain)
    })
    texts.addView(TextView(this).apply {
        text = subtitle
        textSize = 12f
        setTextColor(muted)
        setPadding(0, dp(2), 0, 0)
    })
    row.addView(texts)
    row.addView(ArcToggleView(this, accent, checked, ::hapticTick, onChange))
    return row
}

private fun MainActivity.sheetNavRow(
    title: String,
    valueText: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit
): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(13), dp(14), dp(13))
        setOnClickListener { onClick() }
    }
    row.addView(TextView(this).apply {
        text = title
        textSize = 15f
        setTextColor(if (danger) Color.rgb(0xFF, 0x6B, 0x73) else textMain)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    if (valueText != null) {
        row.addView(TextView(this).apply {
            text = valueText
            textSize = 13.5f
            setTextColor(muted)
            setPadding(dp(6), 0, dp(6), 0)
        })
    }
    row.addView(TextView(this).apply {
        text = "›"
        textSize = 18f
        setTextColor(muted)
    })
    return row
}

private fun MainActivity.quickActionTile(
    icon: View,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
): View {
    val tileBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = if (highlighted) {
            rounded(Color.argb(0x45, 0x5B, 0x8C, 0xFF), 12, accent, 1)
        } else {
            rounded(Color.argb(0x52, 0x36, 0x3C, 0x5F), 12)
        }
        setPadding(dp(4), dp(11), dp(4), dp(9))
        setOnClickListener { onClick() }
    }
    tileBox.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
        bottomMargin = dp(4)
    })
    tileBox.addView(TextView(this).apply {
        text = label
        textSize = 11f
        setTextColor(if (highlighted) textMain else muted)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(0, dp(3), 0, 0)
    })
    return tileBox
}

private fun MainActivity.segmentedOptionRow(
    title: String,
    subtitle: String,
    options: List<Pair<Int, String>>,
    selectedValue: Int,
    onSelect: (Int) -> Unit
): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    row.addView(TextView(this).apply {
        text = title
        textSize = 15f
        setTextColor(textMain)
    })
    row.addView(TextView(this).apply {
        text = subtitle
        textSize = 12f
        setTextColor(muted)
        setPadding(0, dp(2), 0, dp(10))
    })
    val segContainer = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 10)
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    for ((value, label) in options) {
        val selected = selectedValue == value
        segContainer.addView(TextView(this).apply {
            text = label
            textSize = 12.5f
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (selected) textMain else muted)
            gravity = Gravity.CENTER
            background = if (selected) rounded(tileSel, 8) else null
            setPadding(0, dp(7), 0, dp(7))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener {
                onSelect(value)
                hapticTick(this)
            }
        })
    }
    row.addView(segContainer)
    return row
}

internal fun MainActivity.refreshSettingsSheet() {
    if (!isSettingsSheetBodyInitialized()) return
    settingsSheetBody.removeAllViews()

    // 1. Current site hero card + 4 quick actions
    val cur = space.activeTab()
    val curUrl = cur?.url ?: ""
    val curHost = Uri.parse(curUrl).host?.ifBlank { null } ?: curUrl
    val isHttps = curUrl.startsWith("https://")
    val heroCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.argb(0x48, 0x36, 0x3C, 0x5F), 16)
        setPadding(dp(14), dp(14), dp(14), dp(12))
    }
    val siteRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, dp(12))
    }
    siteRow.addView(faviconDot(curUrl, sizeDp = 30))
    val siteTexts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    siteTexts.addView(TextView(this).apply {
        text = cur?.title?.ifBlank { curHost } ?: "Site Control Center"
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    val hostRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(2), 0, 0)
    }
    if (isHttps) {
        hostRow.addView(LockIconView(this, muted), LinearLayout.LayoutParams(dp(12), dp(12)).apply {
            rightMargin = dp(4)
        })
    }
    hostRow.addView(TextView(this).apply {
        text = curHost
        textSize = 12f
        setTextColor(muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    siteTexts.addView(hostRow)
    siteRow.addView(siteTexts)
    heroCard.addView(siteRow)

    val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val quickLp = { isLast: Boolean ->
        LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (!isLast) rightMargin = dp(8)
        }
    }
    val iconTint = Color.argb(0xDC, 0xEC, 0xEE, 0xF6)
    quickRow.addView(quickActionTile(ReloadIconView(this, iconTint), "再読込") {
        webView.reload()
        hideSettingsPage()
    }, quickLp(false))
    quickRow.addView(quickActionTile(CopyIconView(this, iconTint), "コピー") {
        if (curUrl.isNotBlank()) copyTextToClipboard("URL", curUrl)
        hideSettingsPage()
    }, quickLp(false))
    quickRow.addView(quickActionTile(ShareIconView(this, iconTint), "共有") {
        if (curUrl.isNotBlank()) shareUrl(curUrl, cur?.title)
        hideSettingsPage()
    }, quickLp(false))
    quickRow.addView(quickActionTile(
        DesktopIconView(this, if (state.desktopMode) textMain else iconTint),
        "PC版",
        highlighted = state.desktopMode
    ) {
        state.desktopMode = !state.desktopMode
        saveState()
        applyDesktopMode()
        webView.reload()
        refreshSettingsSheet()
    }, quickLp(true))
    heroCard.addView(quickRow)

    // Full-width "Find in Page" action bar inside the site hero card
    val findBtn = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(Color.argb(0x52, 0x36, 0x3C, 0x5F), 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        setOnClickListener {
            hideSettingsPage()
            showFindInPage()
        }
    }
    findBtn.addView(SearchIconView(this, iconTint), LinearLayout.LayoutParams(dp(16), dp(16)).apply {
        rightMargin = dp(10)
    })
    findBtn.addView(TextView(this).apply {
        text = "ページ内を検索"
        textSize = 13.5f
        setTextColor(textMain)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    findBtn.addView(TextView(this).apply {
        text = "›"
        textSize = 16f
        setTextColor(muted)
    })
    heroCard.addView(findBtn)
    settingsSheetBody.addView(heroCard)

    // 2. Display & Privacy card
    settingsSheetBody.addView(sheetSectionLabel("表示とプライバシー"))
    val zoomRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(11), dp(14), dp(11))
    }
    val zoomTexts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    zoomTexts.addView(TextView(this).apply {
        text = "テキストサイズ"
        textSize = 15f
        setTextColor(textMain)
    })
    zoomTexts.addView(TextView(this).apply {
        text = "ページの文字拡大率"
        textSize = 12f
        setTextColor(muted)
        setPadding(0, dp(2), 0, 0)
    })
    zoomRow.addView(zoomTexts)
    val zoomPill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 10)
        setPadding(dp(4), dp(3), dp(4), dp(3))
    }
    val zoomValueTv = TextView(this).apply {
        text = "${state.textZoom}%"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(46), -2)
    }
    zoomPill.addView(TextView(this).apply {
        text = "−"
        textSize = 16f
        setTextColor(textMain)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(28))
        setOnClickListener {
            state.textZoom = (state.textZoom - 10).coerceAtLeast(80)
            zoomValueTv.text = "${state.textZoom}%"
            saveState()
            applyTextZoom()
            hapticTick(this)
        }
    })
    zoomPill.addView(zoomValueTv)
    zoomPill.addView(TextView(this).apply {
        text = "+"
        textSize = 16f
        setTextColor(textMain)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(28))
        setOnClickListener {
            state.textZoom = (state.textZoom + 10).coerceAtMost(150)
            zoomValueTv.text = "${state.textZoom}%"
            saveState()
            applyTextZoom()
            hapticTick(this)
        }
    })
    zoomRow.addView(zoomPill)

    settingsSheetBody.addView(sheetCardGroup(
        sheetToggleRow("広告ブロック", "広告・トラッカーを遮断（YouTube対応）", state.adBlock) { on ->
            state.adBlock = on
            saveState()
            webView.reload()
        },
        sheetToggleRow("バックグラウンド再生", "画面外でも動画・音楽の再生と通知プレイヤーを維持", state.backgroundPlayback) { on ->
            state.backgroundPlayback = on
            saveState()
            if (!on) stopBackgroundMedia()
            webView.reload()
        },
        sheetToggleRow("ダークモード", "ページを自動で暗色化", state.darkMode) { on ->
            state.darkMode = on
            saveState()
            applyDarkMode()
            webView.reload()
        },
        zoomRow
    ))

    // 3. Browser settings card
    settingsSheetBody.addView(sheetSectionLabel("ブラウザ設定"))
    val autoCloseRow = segmentedOptionRow(
        title = "タブの自動削除",
        subtitle = "未使用のフロータブを自動で削除（アーカイブには残さない）",
        options = listOf(12 to "12時間", 24 to "24時間", 168 to "7日", 0 to "オフ"),
        selectedValue = state.autoCloseHours
    ) { hours ->
        state.autoCloseHours = hours
        saveState()
        refreshSettingsSheet()
    }
    val startupNewTabRow = segmentedOptionRow(
        title = "起動時の新しいタブ",
        subtitle = "超過後またはアプリ終了後の再起動で検索画面を開く",
        options = listOf(0 to "毎回", 15 to "15分", 60 to "1時間", -1 to "オフ"),
        selectedValue = state.startupNewTabMinutes
    ) { minutes ->
        state.startupNewTabMinutes = minutes
        saveState()
        refreshSettingsSheet()
    }

    settingsSheetBody.addView(sheetCardGroup(
        startupNewTabRow,
        autoCloseRow,
        sheetNavRow("検索エンジン", CommandSearch.searchEngineLabel(state.searchEngine)) {
            val ids = listOf("google", "duckduckgo", "kagi", "perplexity")
            val labels = ids.map { id ->
                val name = CommandSearch.searchEngineLabel(id)
                if (id == state.searchEngine) "● $name" else name
            }
            showDarkMenuDialog("検索エンジン", labels) { which ->
                state.searchEngine = ids[which]
                saveState()
                refreshSettingsSheet()
            }
        },
        sheetNavRow("デフォルトブラウザに設定") {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "システム設定から変更できます", Toast.LENGTH_SHORT).show()
            }
        },
        sheetNavRow("閲覧データ・Cookie を消去", danger = true) {
            val msg = TextView(this).apply {
                text = "Cookie・キャッシュ・履歴をすべて消去しますか？"
                textSize = 14.5f
                setTextColor(muted)
            }
            showDarkDialog("閲覧データを消去", msg, positiveLabel = "消去", danger = true) {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                for (wv in webViewPool.values) wv.clearCache(true)
                state.history.clear()
                saveState()
                Toast.makeText(this, "閲覧データを消去しました", Toast.LENGTH_SHORT).show()
            }
        }
    ))
}

internal fun MainActivity.showSettingsPage() {
    refreshSettingsSheet()
    settingsOpen = true
    settingsPage.visibility = View.VISIBLE
    settingsPage.animate().cancel()
    settingsSheetCard.animate().cancel()
    settingsPage.alpha = 0f
    settingsPage.animate().alpha(1f).setDuration(180).start()
    settingsSheetCard.translationY = dpF(420)
    settingsSheetCard.post {
        settingsSheetCard.translationY = settingsSheetCard.height.toFloat().coerceAtLeast(dpF(300))
        settingsSheetCard.animate().translationY(0f).setDuration(230)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }
    hideKeyboard()
}

internal fun MainActivity.hideSettingsPage() {
    if (!isSettingsPageInitialized() || !settingsOpen) return
    settingsOpen = false
    settingsPage.animate().cancel()
    settingsSheetCard.animate().cancel()
    settingsPage.animate().alpha(0f).setDuration(170).start()
    val h = settingsSheetCard.height.toFloat().coerceAtLeast(dpF(300))
    settingsSheetCard.animate().translationY(h).setDuration(190)
        .withEndAction {
            settingsPage.visibility = View.GONE
            settingsSheetCard.translationY = 0f
        }
        .start()
}

internal fun MainActivity.isSettingsPageShown(): Boolean =
    isSettingsPageInitialized() && settingsOpen

internal fun MainActivity.syncSettingsSwitches() {
    if (settingsOpen) refreshSettingsSheet()
}

internal fun MainActivity.applyTextZoom() {
    for (wv in webViewPool.values) {
        wv.settings.textZoom = state.textZoom
    }
}

internal fun MainActivity.applyDesktopMode() {
    for (wv in webViewPool.values) {
        wv.settings.userAgentString = if (state.desktopMode) DESKTOP_USER_AGENT else null
        wv.settings.useWideViewPort = true
    }
}
