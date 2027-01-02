package ai.muse.archproto

import android.view.View
import android.widget.SeekBar
import android.content.res.ColorStateList
import android.content.Intent
import android.provider.Settings
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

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
        textSize = TextSize.ITEM
        setTextColor(activity.textMain)
    })
    defaultZoomTexts.addView(TextView(activity).apply {
        text = "サイト別設定がないページに適用"
        textSize = TextSize.SMALL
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

    val siteToneCount = activity.state.domainPageTones.size
    val siteToneRow = navRow(
        title = "サイト別のページの明暗",
        valueText = if (siteToneCount == 0) "なし" else "${siteToneCount}件"
    ) {
        showSitePageToneManager()
    }

    val themeModeValue = when (activity.state.appThemeMode) {
        THEME_MODE_LIGHT -> 1
        THEME_MODE_DARK -> 2
        else -> 0
    }
    val appThemeRow = segmentedOptionRow(
        title = "外観テーマ",
        subtitle = "アプリUIとシステムダーク設定の連動を選択",
        options = listOf(0 to "システム", 1 to "ライト", 2 to "ダーク"),
        selectedValue = themeModeValue
    ) { modeIdx ->
        activity.state.appThemeMode = when (modeIdx) {
            1 -> THEME_MODE_LIGHT
            2 -> THEME_MODE_DARK
            else -> THEME_MODE_SYSTEM
        }
        activity.saveState()
        activity.applyPageTone()
        activity.refreshSidebarDynamic()
    }

    detailBody.addView(cardGroup(
        appThemeRow,
        defaultZoomRow,
        domainZoomsRow,
        domainDesktopRow,
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(activity).apply {
                text = "ページの明暗"
                textSize = TextSize.ITEM
                setTextColor(activity.textMain)
                setPadding(activity.dp(14), activity.dp(12), activity.dp(14), 0)
            })
            addView(PageToneRow(activity, url = null, cardSurfaceColor(0x6E)))
        },
        percentSliderRow(
            "ライトの減光", activity.state.dimPercent,
            PageLook.MIN_DIM_PERCENT, PageLook.MAX_DIM_PERCENT
        ) { activity.state.dimPercent = it },
        percentSliderRow(
            "ライトのセピア", activity.state.sepiaPercent, 0, PageLook.MAX_SEPIA_PERCENT
        ) { activity.state.sepiaPercent = it },
        siteToneRow
    ))

    // 2. Privacy & Media
    detailBody.addView(sectionLabel("プライバシーとメディア"))
    val sitePermCount = activity.state.sitePermissions.values.sumOf { it.size }
    detailBody.addView(cardGroup(
        toggleRow("広告ブロック", "広告・トラッカーを遮断（YouTube対応）", activity.state.adBlock, ::setAdBlock),
        toggleRow("バックグラウンド再生", "画面外でも動画・音楽の再生と通知プレイヤー・小窓(PiP)を維持", activity.state.backgroundPlayback) { on ->
            activity.state.backgroundPlayback = on
            activity.saveState()
            activity.applyBackgroundPlaybackSetting(on)
            if (activity.isWebViewInitialized()) activity.webView.reload()
        },
        navRow(
            title = "サイトの権限管理",
            valueText = if (sitePermCount == 0) "なし" else "${sitePermCount}件"
        ) {
            showSitePermissionsManager()
        }
    ))

    // 3. Tabs & Startup
    detailBody.addView(sectionLabel("タブと起動"))
    val startupNewTabRow = segmentedOptionRow(
        title = "起動時の新しいタブ",
        subtitle = "前回の利用からこの時間を超えたら検索画面を開く",
        options = listOf(0 to "毎回", 60 to "1時間", BrowserState.DEFAULT_STARTUP_NEW_TAB_MINUTES to "15時間", -1 to "オフ"),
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
    val edgeNavRow = toggleRow(
        "右端スワイプで進む",
        "右端からスワイプすると次のページを覗き見ながら進む（オフ時は戻る動作）",
        activity.state.rightEdgeForwardGesture
    ) { on ->
        activity.state.rightEdgeForwardGesture = on
        activity.saveState()
    }
    detailBody.addView(cardGroup(startupNewTabRow, autoCloseRow, edgeNavRow))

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
                activity.showInfoSnackbar("システム設定から変更できます")
            }
        }
    ))

    // 5. Data
    detailBody.addView(sectionLabel("データ"))
    detailBody.addView(cardGroup(
        navRow("設定・スペースを書き出す (JSON)") {
            val histCount = activity.state.history.size
            val archCount = activity.state.archive.size
            activity.showDarkMenuDialog(
                "書き出す内容を選択",
                listOf(
                    "すべて書き出す（履歴 ${histCount}件・アーカイブ ${archCount}件を含む）",
                    "設定・スペース・お気に入りのみ（履歴なし・軽量）"
                )
            ) { which ->
                activity.launchExportStateBackup(includeHistory = which == 0)
            }
        },
        navRow("設定・スペースを読み込む (JSON)") {
            activity.launchImportStateBackup()
        },
        navRow("閲覧データ・Cookie を消去", danger = true) {
            val msg = activity.dialogMessage("Cookie・キャッシュ・履歴・タブの復元データをすべて消去しますか？")
            activity.showDarkDialog("閲覧データを消去", msg, positiveLabel = "消去", danger = true) {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                for (wv in activity.webViewPool.values) {
                    wv.clearCache(true)
                    wv.clearHistory()
                    wv.clearFormData()
                }
                activity.webViewManager.clearAllTabStates()
                activity.webViewManager.clearSecuritySessionAllows()
                if (activity.uiReady) activity.faviconCache.clearAll()
                activity.state.clearHistory()
                activity.saveState(immediate = true)
                activity.refreshHistoryPage()
                if (activity.commandBarVisible) activity.refreshCommandBarResults()
                activity.showInfoSnackbar("閲覧データを消去しました")
            }
        }
    ))

    // Display the installed APK's actual manifest version (works with
    // both Gradle and the manual pipeline) and the device's update time.
    val installedPackage = activity.packageManager.getPackageInfo(activity.packageName, 0)
    val updatedAt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(installedPackage.lastUpdateTime))
    detailBody.addView(TextView(activity).apply {
        text = "arch ${installedPackage.versionName ?: "不明"}\n端末での更新: $updatedAt"
        textSize = TextSize.SMALL
        setTextColor(activity.muted)
        gravity = Gravity.CENTER
        setTextIsSelectable(true)
        setPadding(0, activity.dp(20), 0, 0)
    })
}

internal fun SettingsController.showDomainZoomManager() {
    val entries = activity.state.domainTextZooms.entries.sortedBy { it.key }
    if (entries.isEmpty()) {
        activity.showInfoSnackbar("サイト別の倍率設定はありません")
        return
    }
    val items = entries.map { (domain, zoom) -> "$domain（$zoom%）— 標準に戻す" } +
        listOf("すべて消去（標準 ${activity.state.textZoom}% に戻す）")
    activity.showDarkMenuDialog("サイト別の画面倍率", items) { which ->
        if (which == entries.size) {
            activity.state.clearAllDomainTextZooms()
            activity.saveState()
            activity.applyTextZoom()
            activity.showInfoSnackbar("サイト別の倍率をすべてリセットしました")
        } else {
            val domain = entries[which].key
            activity.state.domainTextZooms.remove(domain)
            activity.saveState()
            activity.applyTextZoom()
            activity.showInfoSnackbar("$domain を標準倍率に戻しました")
        }
        refreshDetailedSettings()
    }
}

internal fun SettingsController.showDomainDesktopManager() {
    val entries = activity.state.domainDesktopModes.entries.sortedBy { it.key }
    if (entries.isEmpty()) {
        activity.showInfoSnackbar("サイト別の PC版設定はありません")
        return
    }
    val items = entries.map { (domain, desktop) ->
        "$domain（${if (desktop) "PC版" else "モバイル版"}）— 標準に戻す"
    } + listOf("すべて消去")
    activity.showDarkMenuDialog("サイト別の PC版表示", items) { which ->
        if (which == entries.size) {
            activity.state.domainDesktopModes.clear()
            activity.showInfoSnackbar("サイト別の PC版設定をリセットしました")
        } else {
            val d = entries[which].key
            activity.state.domainDesktopModes.remove(d)
            activity.showInfoSnackbar("$d を標準表示に戻しました")
        }
        activity.saveState()
        activity.applyDesktopMode()
        if (activity.isWebViewInitialized()) activity.webView.reload()
        refreshDetailedSettings()
    }
}

/** ライトのページの見え方を割合で選ぶ行。指を離した時点でページに反映する。 */
private fun SettingsController.percentSliderRow(
    title: String,
    initial: Int,
    minPercent: Int,
    maxPercent: Int,
    store: (Int) -> Unit
): View {
    val step = PageLook.PERCENT_STEP
    val row = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(6))
    }
    val value = TextView(activity).apply {
        text = "$initial%"
        textSize = TextSize.LABEL
        setTextColor(activity.muted)
    }
    row.addView(LinearLayout(activity).apply {
        addView(TextView(activity).apply {
            text = title
            textSize = TextSize.ITEM
            setTextColor(activity.textMain)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(value)
    })
    val accent = ColorStateList.valueOf(activity.themePalette.accentColor)
    row.addView(SeekBar(activity).apply {
        contentDescription = title
        min = minPercent / step
        max = maxPercent / step
        progress = initial / step
        progressTintList = accent
        thumbTintList = accent
        var current = initial
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val percent = progress * step
                if (percent == current) return
                current = percent
                store(percent)
                value.text = "$percent%"
                activity.hapticTick(bar)
                // 指で引いている間は反映を待つ。読み上げ操作などはその場で反映する。
                if (!bar.isPressed) commit()
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = commit()
            private fun commit() {
                activity.saveState()
                activity.applyPageTone()
            }
        })
    }, LinearLayout.LayoutParams(-1, activity.dp(TOUCH_TARGET_DP)))
    return row
}

internal fun SettingsController.showSitePageToneManager() {
    val entries = activity.state.domainPageTones.entries.sortedBy { it.key }
    if (entries.isEmpty()) {
        activity.showInfoSnackbar("サイト別のページの明暗の設定はありません")
        return
    }
    val items = entries.map { (domain, tone) ->
        "$domain（${if (tone.enabled) tone.mode.label else "OFF"}）— 全体設定に戻す"
    } + listOf("すべて消去")
    activity.showDarkMenuDialog("サイト別のページの明暗", items) { which ->
        if (which == entries.size) {
            activity.state.domainPageTones.clear()
            activity.showInfoSnackbar("サイト別のページの明暗をリセットしました")
        } else {
            val d = entries[which].key
            activity.state.domainPageTones.remove(d)
            activity.showInfoSnackbar("$d を全体設定に戻しました")
        }
        activity.saveState()
        activity.applyPageTone()
        refreshDetailedSettings()
    }
}

/** 保存キーは `www.` とポートを除いたドメインなので、同じキーになる許可済みの origin をすべて消す。 */
internal fun clearGeolocationPermissions(domain: String) {
    val permissions = android.webkit.GeolocationPermissions.getInstance()
    permissions.getOrigins { origins ->
        origins?.filter { UrlPolicy.normalizeDomainKey(it) == domain }?.forEach(permissions::clear)
    }
}

internal fun SettingsController.showSitePermissionsManager() {
    val flat = mutableListOf<Triple<String, String, Boolean>>()
    for ((domain, perms) in activity.state.sitePermissions.entries.sortedBy { it.key }) {
        for ((key, granted) in perms.entries.sortedBy { it.key }) {
            flat += Triple(domain, key, granted)
        }
    }
    if (flat.isEmpty()) {
        activity.showInfoSnackbar("保存されたサイト権限はありません")
        return
    }
    fun permLabel(key: String): String = when (key) {
        SITE_PERM_LOCATION -> "位置情報"
        SITE_PERM_CAMERA -> "カメラ"
        SITE_PERM_MICROPHONE -> "マイク"
        else -> key
    }
    val items = flat.map { (domain, key, granted) ->
        "$domain · ${permLabel(key)}（${if (granted) "許可" else "拒否"}）— 取り消す"
    } + listOf("すべて取り消す")
    activity.showDarkMenuDialog("サイトの権限管理", items) { which ->
        if (which == flat.size) {
            activity.state.clearAllSitePermissions()
            android.webkit.GeolocationPermissions.getInstance().clearAll()
            activity.showInfoSnackbar("すべてのサイト権限を取り消しました")
        } else {
            val (domain, key, _) = flat[which]
            activity.state.removeSitePermission(domain, key)
            if (key == SITE_PERM_LOCATION) {
                clearGeolocationPermissions(domain)
            }
            activity.showInfoSnackbar("$domain の${permLabel(key)}権限を取り消しました")
        }
        activity.saveState()
        refreshDetailedSettings()
    }
}
