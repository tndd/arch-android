package ai.muse.archproto

import android.content.Intent
import android.provider.Settings
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// ---- Stage 2: Full-Screen Detailed Settings --------------------------------

internal fun SettingsController.refreshDetailedSettings() {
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

    val customDesktopCount = activity.state.domainDesktopModes.size
    val domainDesktopRow = navRow(
        title = "サイト別の PC版表示",
        valueText = if (customDesktopCount == 0) "なし" else "${customDesktopCount}件"
    ) {
        showDomainDesktopManager()
    }

    detailBody.addView(cardGroup(
        defaultZoomRow,
        domainZoomsRow,
        domainDesktopRow,
        toggleRow("ダークモード", "ページを自動で暗色化", activity.state.darkMode) { on ->
            activity.state.darkMode = on
            activity.saveState()
            activity.applyDarkMode()
            if (activity.isWebViewInitialized()) activity.webView.reload()
        }
    ))

    // 2. Privacy & Media
    detailBody.addView(sectionLabel("プライバシーとメディア"))
    val adExceptionCount = activity.state.adBlockDisabledDomains.size
    detailBody.addView(cardGroup(
        toggleRow("広告ブロック", "広告・トラッカーを遮断（YouTube対応）", activity.state.adBlock) { on ->
            activity.state.adBlock = on
            activity.saveState()
            if (activity.isWebViewInitialized()) activity.webView.reload()
        },
        navRow(
            title = "広告ブロックの例外サイト",
            valueText = if (adExceptionCount == 0) "なし" else "${adExceptionCount}件"
        ) {
            showAdBlockExceptionsManager()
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
    val atcCount = activity.state.airTrafficRules.size
    val airTrafficRow = navRow(
        title = "Air Traffic Control",
        valueText = if (atcCount == 0) "なし" else "${atcCount}件"
    ) {
        showAirTrafficRulesManager()
    }
    detailBody.addView(cardGroup(startupNewTabRow, autoCloseRow, airTrafficRow))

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
        navRow("設定・スペースを書き出す (JSON)") {
            activity.launchExportStateBackup()
        },
        navRow("設定・スペースを読み込む (JSON)") {
            val msg = TextView(activity).apply {
                text = "現在のスペース・お気に入り・設定をバックアップファイルの内容で上書きしますか？"
                textSize = 14.5f
                setTextColor(activity.muted)
            }
            activity.showDarkDialog("バックアップを読み込む", msg, positiveLabel = "ファイルを選択") {
                activity.launchImportStateBackup()
            }
        },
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
                if (activity.isFaviconCacheInitialized()) activity.faviconCache.clearAll()
                activity.state.history.clear()
                activity.saveState()
                Toast.makeText(activity, "閲覧データを消去しました", Toast.LENGTH_SHORT).show()
            }
        }
    ))
}

internal fun SettingsController.showDomainZoomManager() {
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

internal fun SettingsController.showAdBlockExceptionsManager() {
    val domains = activity.state.adBlockDisabledDomains.sorted()
    if (domains.isEmpty()) {
        Toast.makeText(activity, "広告ブロックの例外サイトはありません", Toast.LENGTH_SHORT).show()
        return
    }
    val items = domains.map { "$it — ブロックを再有効化" } + listOf("例外をすべて消去")
    activity.showDarkMenuDialog("広告ブロックの例外サイト", items) { which ->
        if (which == domains.size) {
            activity.state.adBlockDisabledDomains.clear()
            Toast.makeText(activity, "例外サイトをすべて消去しました", Toast.LENGTH_SHORT).show()
        } else {
            val d = domains[which]
            activity.state.adBlockDisabledDomains.remove(d)
            Toast.makeText(activity, "$d の広告ブロックを再有効化しました", Toast.LENGTH_SHORT).show()
        }
        activity.saveState()
        if (activity.isWebViewInitialized()) activity.webView.reload()
        refreshDetailedSettings()
    }
}

internal fun SettingsController.showDomainDesktopManager() {
    val entries = activity.state.domainDesktopModes.entries.sortedBy { it.key }
    if (entries.isEmpty()) {
        Toast.makeText(activity, "サイト別の PC版設定はありません", Toast.LENGTH_SHORT).show()
        return
    }
    val items = entries.map { (domain, desktop) ->
        "$domain（${if (desktop) "PC版" else "モバイル版"}）— 標準に戻す"
    } + listOf("すべて消去")
    activity.showDarkMenuDialog("サイト別の PC版表示", items) { which ->
        if (which == entries.size) {
            activity.state.domainDesktopModes.clear()
            Toast.makeText(activity, "サイト別の PC版設定をリセットしました", Toast.LENGTH_SHORT).show()
        } else {
            val d = entries[which].key
            activity.state.domainDesktopModes.remove(d)
            Toast.makeText(activity, "$d を標準表示に戻しました", Toast.LENGTH_SHORT).show()
        }
        activity.saveState()
        activity.applyDesktopMode()
        if (activity.isWebViewInitialized()) activity.webView.reload()
        refreshDetailedSettings()
    }
}

internal fun SettingsController.showAirTrafficRulesManager() {
    val rules = activity.state.airTrafficRules.sortedBy { it.domainPattern }
    val spaceNames = activity.state.spaces.associate { it.id to it.name }
    val items = mutableListOf("＋ ルールを追加")
    for (r in rules) {
        val targetName = spaceNames[r.spaceId] ?: "不明なスペース"
        items += "${r.domainPattern} → $targetName（削除）"
    }
    activity.showDarkMenuDialog("Air Traffic Control", items) { which ->
        if (which == 0) {
            promptAddAirTrafficRule()
        } else {
            val target = rules[which - 1]
            activity.state.removeAirTrafficRule(target.domainPattern)
            activity.saveState()
            Toast.makeText(activity, "${target.domainPattern} のルールを削除しました", Toast.LENGTH_SHORT).show()
            refreshDetailedSettings()
        }
    }
}

private fun SettingsController.promptAddAirTrafficRule() {
    val curDomain = normalizeZoomDomain(activity.state.activeDisplayUrl()) ?: ""
    val domainInput = activity.darkDialogInput("ドメイン（例: github.com）", curDomain)
    val spaces = activity.state.spaces
    if (spaces.isEmpty()) return
    var selectedSpaceId = spaces.firstOrNull { it.id == activity.state.currentSpaceId }?.id ?: spaces.first().id
    val spaceChips = mutableListOf<Pair<Long, TextView>>()
    val palette = activity.themePalette

    fun refreshChips() {
        for ((sid, chip) in spaceChips) {
            val selected = sid == selectedSpaceId
            chip.background = if (selected) {
                activity.rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x44), 10, palette.accentColor, 1)
            } else {
                activity.rounded(ThemePaletteFactory.withAlpha(palette.tileBg, 0x62), 10)
            }
            chip.setTextColor(if (selected) activity.textMain else activity.muted)
        }
    }

    val chipRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, activity.dp(12), 0, 0)
    }
    spaces.forEachIndexed { idx, sp ->
        val chip = TextView(activity).apply {
            text = sp.name
            textSize = 13.5f
            setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                if (idx > 0) leftMargin = activity.dp(8)
            }
            setOnClickListener {
                selectedSpaceId = sp.id
                refreshChips()
            }
        }
        spaceChips += sp.id to chip
        chipRow.addView(chip)
    }
    refreshChips()

    val chipScroll = android.widget.HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(chipRow)
    }

    val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(activity).apply {
            text = "外部リンクのドメインが一致したときに自動で開くスペースを選択します。"
            textSize = 12.5f
            setTextColor(activity.muted)
            setPadding(0, 0, 0, activity.dp(10))
        })
        addView(domainInput)
        addView(TextView(activity).apply {
            text = "振り分け先スペース"
            textSize = 12f
            setTextColor(activity.muted)
            setPadding(0, activity.dp(12), 0, 0)
        })
        addView(chipScroll)
    }
    activity.showDarkDialog("振り分けルールを追加", body, positiveLabel = "保存") {
        val raw = domainInput.text.toString()
        if (activity.state.setAirTrafficRule(raw, selectedSpaceId)) {
            activity.saveState()
            val spaceName = spaces.firstOrNull { it.id == selectedSpaceId }?.name ?: ""
            Toast.makeText(
                activity,
                "${normalizeAirTrafficPattern(raw)} → $spaceName を追加しました",
                Toast.LENGTH_SHORT
            ).show()
            refreshDetailedSettings()
        } else {
            Toast.makeText(activity, "有効なドメインを入力してください（例: github.com）", Toast.LENGTH_SHORT).show()
        }
    }
    activity.showKeyboard(domainInput)
}
