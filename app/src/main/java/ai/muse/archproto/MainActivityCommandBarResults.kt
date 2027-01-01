package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

// ---- Command Bar suggestions, result list rendering & action execution -----

internal fun MainActivity.scheduleCommandBarSuggestions(raw: String) {
    val seq = ++commandBarSuggestSeq
    commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
    val q = raw.trim()
    if (commandBarMode != CommandSearchMode.NORMAL || q.isEmpty() || CommandSearch.looksLikeUrl(q)) {
        commandBarSuggestions = emptyList()
        return
    }
    val engineId = state.searchEngine
    val r = Runnable {
        if (commandBarSuggestExecutor.isShutdown) return@Runnable
        try {
            commandBarSuggestExecutor.execute {
                if (seq != commandBarSuggestSeq) return@execute
                val list = CommandSearch.fetchSuggestions(q, engineId, maxCount = 5)
                runOnUiThread {
                    if (!isDestroyed && seq == commandBarSuggestSeq && commandBarVisible) {
                        commandBarSuggestions = list
                        refreshCommandBarResults()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
    commandBarSuggestRunnable = r
    commandBarSuggestHandler.postDelayed(r, 150L)
}

internal fun MainActivity.refreshCommandBarResults(excludeActiveTab: Boolean = true) {
    if (!uiReady) return
    val query = commandBarInput.text?.toString() ?: ""
    val mode = commandBarMode
    updateCommandBarModeChrome()
    val activeId = if (excludeActiveTab) space.activeTab()?.id else null
    val items = CommandSearch.query(
        state,
        query,
        excludeTabId = activeId,
        suggestions = if (mode != CommandSearchMode.NORMAL || query.isBlank()) emptyList() else commandBarSuggestions,
        limit = if (mode == CommandSearchMode.NORMAL) 14 else 30,
        mode = mode
    )
    commandBarResults = items
    commandBarResultsBox.removeAllViews()
    commandBarScroll.scrollTo(0, 0)

    if (items.isEmpty()) {
        commandBarResultsBox.addView(TextView(this).apply {
            text = if (mode == CommandSearchMode.NORMAL) "候補がありません" else "一致する${mode.label}がありません"
            textSize = TextSize.BODY
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(22), dp(12), dp(22))
        })
        return
    }

    val highlightFirst = query.isNotBlank()
    var lastSpaceSectionId: Long? = null
    var historyHeaderShown = false
    val curActiveUrl = state.activeDisplayUrl()?.takeIf { !isNewTabUrl(it) && it.isNotBlank() }
    if (mode == CommandSearchMode.NORMAL && curActiveUrl != null && query.trim() == curActiveUrl) {
        val quickUrlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(8))
        }
        fun pillBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = TextSize.SMALL
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            gravity = Gravity.CENTER
            background = rippleRounded(ThemePaletteFactory.withAlpha(themePalette.tileBg, 0x85), 10)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                hapticTick(this)
                onClick()
            }
        }
        quickUrlBar.addView(
            pillBtn("URL をコピー") {
                copyTextToClipboard("URL", curActiveUrl)
                hideCommandBar()
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
        )
        quickUrlBar.addView(
            pillBtn("共有") {
                val curTitle = state.activeDisplayTitle()
                hideCommandBar()
                shareUrl(curActiveUrl, curTitle)
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        commandBarResultsBox.addView(quickUrlBar)
    }
    if (mode != CommandSearchMode.NORMAL && mode != CommandSearchMode.PICKER) {
        commandBarResultsBox.addView(TextView(this).apply {
            text = "${mode.label}（${items.size}件）"
            textSize = TextSize.SMALL
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(commandBarSectionColor(mode))
            setPadding(dp(12), dp(4), dp(12), dp(6))
        })
    }
    for ((index, item) in items.withIndex()) {
        if (mode == CommandSearchMode.NORMAL && query.isBlank()) {
            when (item.kind) {
                CommandItemKind.TAB, CommandItemKind.PINNED -> {
                    if (item.spaceId != lastSpaceSectionId) {
                        lastSpaceSectionId = item.spaceId
                        val header = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(12), if (index == 0) dp(4) else dp(12), dp(12), dp(4))
                        }
                        header.addView(View(this).apply {
                            background = rounded(item.spaceColor ?: themePalette.accentColor, 4)
                            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                                rightMargin = dp(7)
                            }
                        })
                        header.addView(TextView(this).apply {
                            text = item.spaceName ?: "スペース"
                            textSize = TextSize.SMALL
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(muted)
                        })
                        commandBarResultsBox.addView(header)
                    }
                }
                CommandItemKind.HISTORY -> {
                    if (!historyHeaderShown) {
                        historyHeaderShown = true
                        commandBarResultsBox.addView(TextView(this).apply {
                            text = "履歴"
                            textSize = TextSize.SMALL
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(muted)
                            setPadding(dp(12), if (index == 0) dp(4) else dp(12), dp(12), dp(4))
                        })
                    }
                }
                else -> Unit
            }
        }
        commandBarResultsBox.addView(commandBarRow(item, isHighlighted = highlightFirst && index == 0))
    }
}

/** カードの地にそのまま置く文字なので、明るい配色では読める濃さまで暗くする。 */
private fun MainActivity.commandBarSectionColor(mode: CommandSearchMode): Int {
    val color = commandBarModeColor(mode)
    val card = themePalette.commandBarCard
    return if (themePalette.isLight) ThemePaletteFactory.ensureMinContrastOnLight(color, card)
    else ThemePaletteFactory.ensureMinContrast(color, card)
}

private fun MainActivity.commandBarRow(item: CommandResult, isHighlighted: Boolean): View {
    val palette = themePalette
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = if (isHighlighted) {
            rippleRounded(palette.tileSelectedBg, 13)
        } else {
            rippleBorderless(13)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(2)
        }
        setOnClickListener { executeCommandResult(item) }
    }

    val iconView: View = when (item.kind) {
        CommandItemKind.SEARCH, CommandItemKind.QUICK_SEARCH, CommandItemKind.SUGGESTION -> FrameLayout(this).apply {
            background = rounded(
                if (item.kind == CommandItemKind.SEARCH || item.kind == CommandItemKind.QUICK_SEARCH) {
                    blendColors(palette.tileBg, palette.accentColor, 0.25f)
                } else {
                    Color.argb(45, 0xA3, 0xA8, 0xC2)
                },
                8
            )
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            addView(
                SearchIconView(
                    this@commandBarRow,
                    if (item.kind == CommandItemKind.SUGGESTION) muted else textMain
                ),
                FrameLayout.LayoutParams(dp(16), dp(16)).apply { gravity = Gravity.CENTER }
            )
        }
        CommandItemKind.MODE_OPTION -> {
            val targetMode = CommandSearchMode.fromId(item.url) ?: CommandSearchMode.HISTORY
            val col = commandBarModeColor(targetMode)
            FrameLayout(this).apply {
                background = rounded(ThemePaletteFactory.withAlpha(col, 0x33), 8)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                val glyph: View = when (targetMode) {
                    CommandSearchMode.ARCHIVE -> ArchiveBoxIconView(this@commandBarRow, col)
                    CommandSearchMode.STOCK -> StockStackIconView(this@commandBarRow, col, initialFilled = false)
                    CommandSearchMode.FAVORITES -> Grid2x2IconView(this@commandBarRow, col, initialFilled = true)
                    CommandSearchMode.ACTIONS -> SettingsGearIconView(this@commandBarRow, col)
                    else -> GlobeIconView(this@commandBarRow, col)
                }
                addView(glyph, FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER))
            }
        }
        CommandItemKind.ACTION -> FrameLayout(this).apply {
            background = rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x26), 8)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            addView(SettingsGearIconView(this@commandBarRow, palette.accentColor), FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
        }
        CommandItemKind.URL -> FrameLayout(this).apply {
            background = rounded(blendColors(palette.tileBg, palette.accentColor, 0.25f), 8)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            addView(GlobeIconView(this@commandBarRow, textMain), FrameLayout.LayoutParams(dp(18), dp(18)).apply {
                gravity = Gravity.CENTER
            })
        }
        else -> FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            addView(faviconDot(item.url, sizeDp = 24), FrameLayout.LayoutParams(dp(24), dp(24)).apply {
                gravity = Gravity.CENTER
            })
        }
    }
    row.addView(iconView)

    val textCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    textCol.addView(TextView(this).apply {
        text = item.title
        textSize = TextSize.ITEM
        typeface = if (isHighlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    if (item.subtitle.isNotBlank()) {
        textCol.addView(TextView(this).apply {
            text = item.subtitle
            textSize = TextSize.SMALL
            setTextColor(muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }
    row.addView(textCol)

    val badgeText: String
    val badgeColor: Int
    when (item.kind) {
        CommandItemKind.TAB -> {
            badgeText = if (item.isCurrentSpace) "タブ" else (item.spaceName ?: "別スペース")
            badgeColor = item.spaceColor ?: palette.accentColor
        }
        CommandItemKind.PINNED -> {
            badgeText = if (item.isCurrentSpace) "ストック" else (item.spaceName ?: "ストック")
            badgeColor = Color.rgb(0x2E, 0xC4, 0xB6)
        }
        CommandItemKind.FAVORITE -> {
            badgeText = "お気に入り"
            badgeColor = favGold
        }
        CommandItemKind.HISTORY -> {
            badgeText = "履歴"
            badgeColor = muted
        }
        CommandItemKind.ARCHIVE -> {
            badgeText = "アーカイブ"
            badgeColor = archiveRed
        }
        CommandItemKind.SEARCH -> {
            badgeText = item.badgeLabel ?: CommandSearch.searchEngineLabel(state.searchEngine)
            badgeColor = palette.accentColor
        }
        CommandItemKind.QUICK_SEARCH -> {
            badgeText = item.badgeLabel ?: "検索"
            badgeColor = palette.accentColor
        }
        CommandItemKind.SUGGESTION -> {
            badgeText = "候補"
            badgeColor = muted
        }
        CommandItemKind.URL -> {
            badgeText = "開く"
            badgeColor = palette.accentColor
        }
        CommandItemKind.MODE_OPTION -> {
            val targetMode = CommandSearchMode.fromId(item.url) ?: CommandSearchMode.HISTORY
            badgeText = "›"
            badgeColor = commandBarModeColor(targetMode)
        }
        CommandItemKind.ACTION -> {
            badgeText = item.badgeLabel ?: "操作"
            badgeColor = palette.accentColor
        }
    }
    val isMutedBadge = item.kind == CommandItemKind.HISTORY || item.kind == CommandItemKind.SUGGESTION
    val colors = commandBarBadgeColors(badgeColor)
    val badge = TextView(this).apply {
        text = badgeText
        textSize = TextSize.CAPTION
        setTextColor(if (isMutedBadge) muted else colors.text)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = rounded(
            if (isMutedBadge) {
                ThemePaletteFactory.withAlpha(palette.textMuted, 0x38)
            } else {
                colors.background
            },
            8
        )
        maxLines = 1
    }
    row.addView(badge)

    return row
}

internal fun MainActivity.executeCommandResult(item: CommandResult) {
    if (item.kind == CommandItemKind.MODE_OPTION) {
        val targetMode = CommandSearchMode.fromId(item.url) ?: CommandSearchMode.HISTORY
        commandBarUpdatingInput = true
        commandBarInput.setText("")
        commandBarUpdatingInput = false
        hapticTick(commandBarInput)
        setCommandBarMode(targetMode)
        showKeyboard(commandBarInput)
        return
    }
    if (item.kind == CommandItemKind.ACTION) {
        if (isCommandBarOverPage()) {
            hideCommandBar()
        } else {
            // 新規タブには背後のページがないため、検索画面を残したまま操作する。
            hideKeyboard()
            commandBarInput.setText("")
            setCommandBarMode(CommandSearchMode.NORMAL)
        }
        when (item.url) {
            "arch://action/reader" -> readerMode.toggleReaderMode()
            "arch://action/desktop" -> {
                val curUrl = state.activeDisplayUrl() ?: ""
                val domain = normalizeZoomDomain(curUrl)
                if (domain != null) {
                    state.toggleDomainDesktopMode(curUrl)
                } else {
                    state.setDefaultDesktopMode(!state.desktopMode)
                }
                saveState()
                applyDesktopMode()
                if (isWebViewInitialized()) webView.reload()
            }
            "arch://action/find" -> showFindInPage()
            "arch://action/history" -> if (uiReady) historyController.openAnimated()
            "arch://action/settings" -> showSettingsPage()
            "arch://action/new_space" -> promptNewSpace()
        }
        return
    }
    if (item.kind == CommandItemKind.QUICK_SEARCH) {
        val filled = "${item.url} "
        commandBarInput.setText(filled)
        commandBarInput.setSelection(filled.length)
        showKeyboard(commandBarInput)
        return
    }
    hideKeyboard()
    when (item.kind) {
        CommandItemKind.TAB, CommandItemKind.PINNED -> {
            val targetSpace = state.spaces.firstOrNull { it.id == item.spaceId }
            val targetTab = targetSpace?.tabs?.firstOrNull { it.id == item.tabId }
            if (targetSpace != null && targetTab != null) {
                discardCommandBlank(targetTab.id)
                state.selectTab(targetSpace, targetTab)
                showTabWebView(targetTab, quietInitialLoad = true)
                saveState()
                refreshSidebarDynamic()
                closeSidebar()
                animatePageFade()
            } else {
                openInActiveTab(item.url)
            }
        }
        CommandItemKind.QUICK_SEARCH -> Unit
        CommandItemKind.FAVORITE -> {
            val fav = item.tabId?.let { state.findFavoriteByTabId(it) }
            if (fav != null) {
                hideCommandBar()
                selectFavorite(fav)
            } else {
                openInActiveTab(item.url)
            }
        }
        CommandItemKind.URL,
        CommandItemKind.SEARCH,
        CommandItemKind.SUGGESTION,
        CommandItemKind.HISTORY,
        CommandItemKind.ARCHIVE -> {
            openInActiveTab(item.url)
        }
        CommandItemKind.MODE_OPTION,
        CommandItemKind.ACTION -> Unit
    }
}
