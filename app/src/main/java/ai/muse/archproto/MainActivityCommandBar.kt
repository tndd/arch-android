package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

// ---- Arc-style Command Bar (New Tab page) ----------------------------------

internal sealed class CommandBarOrigin {
    data class SpaceTab(val space: SpaceData, val tab: TabData) : CommandBarOrigin()
    data class FavoriteTab(val favorite: FavoriteData) : CommandBarOrigin()

    val tabId: Long
        get() = when (this) {
            is SpaceTab -> tab.id
            is FavoriteTab -> favorite.tabId
        }
}

internal fun MainActivity.findCommandBarOriginTab(): CommandBarOrigin? {
    if (commandBarOriginFavoriteTabId > 0L) {
        state.findFavoriteByTabId(commandBarOriginFavoriteTabId)?.let {
            return CommandBarOrigin.FavoriteTab(it)
        }
    }
    val activeId = space.activeTab()?.id
    if (commandBarOriginSpaceId != -1L && commandBarOriginTabId != -1L) {
        val sp = state.spaces.firstOrNull { it.id == commandBarOriginSpaceId }
        val tb = sp?.tabs?.firstOrNull {
            it.id == commandBarOriginTabId && it.id != activeId && !isNewTabUrl(it.url)
        }
        if (sp != null && tb != null) return CommandBarOrigin.SpaceTab(sp, tb)
    }
    // Fallback: most recently active non-new-tab in current space, then any space.
    val sameSpaceTab = space.tabs
        .filter { it.id != activeId && it.url.isNotBlank() && !isNewTabUrl(it.url) }
        .maxByOrNull { it.lastActiveTime }
    if (sameSpaceTab != null) return CommandBarOrigin.SpaceTab(space, sameSpaceTab)
    for (sp in state.spaces) {
        val tb = sp.tabs
            .filter { it.id != activeId && it.url.isNotBlank() && !isNewTabUrl(it.url) }
            .maxByOrNull { it.lastActiveTime }
        if (tb != null) return CommandBarOrigin.SpaceTab(sp, tb)
    }
    return null
}

internal fun MainActivity.prepareOriginWebViewUnderCommandBar(origin: CommandBarOrigin) {
    val wv = webViewPool[origin.tabId] ?: return
    if (isWebViewInitialized() && webView !== wv) {
        webView.visibility = View.GONE
        if (!webViewManager.shouldKeepPlaying(webView)) {
            webView.onPause()
        }
    }
    webView = wv
    wv.animate().cancel()
    wv.visibility = View.VISIBLE
    wv.onResume()
    wv.translationX = -pageWidth().toFloat()
    wv.alpha = 1f
}

internal fun MainActivity.commitDismissCommandBarToOrigin(origin: CommandBarOrigin) {
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    hideKeyboard()
    webViewPool[origin.tabId]?.animate()?.translationX(0f)?.setDuration(160)?.start()
    commandBarOverlay.animate().translationX(w).setDuration(160)
        .withEndAction {
            val emptyNewTab = space.activeTab()?.takeIf { isNewTabUrl(it.url) && it.id != origin.tabId }
            val currentSpace = space
            if (emptyNewTab != null) {
                currentSpace.tabs.remove(emptyNewTab)
                destroyTabWebView(emptyNewTab.id)
                if (swipeGuardId == emptyNewTab.id) {
                    swipeGuardId = -1L
                    swipeGuardUrl = null
                }
            }
            commandBarOriginSpaceId = -1L
            commandBarOriginTabId = -1L
            commandBarOriginFavoriteTabId = -1L
            hideCommandBar()
            when (origin) {
                is CommandBarOrigin.SpaceTab -> {
                    state.activeFavoriteTabId = -1L
                    state.currentSpaceId = origin.space.id
                    origin.space.activeTabId = origin.tab.id
                    showTabWebView(origin.tab, quietInitialLoad = true)
                }
                is CommandBarOrigin.FavoriteTab -> {
                    state.activeFavoriteTabId = origin.favorite.tabId
                    showFavoriteWebView(origin.favorite, quietInitialLoad = true)
                }
            }
            saveState()
            refreshSidebarDynamic()
            pageAnimBusy = false
        }
        .start()
}

internal fun MainActivity.cancelDismissCommandBarToOrigin(origin: CommandBarOrigin?) {
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    val originWv = origin?.let { webViewPool[it.tabId] }
    originWv?.animate()?.translationX(-w)?.setDuration(160)?.start()
    commandBarOverlay.animate().translationX(0f).setDuration(160)
        .withEndAction {
            originWv?.let {
                it.translationX = 0f
                it.visibility = View.GONE
                if (!webViewManager.shouldKeepPlaying(it)) {
                    it.onPause()
                }
            }
            pageAnimBusy = false
        }
        .start()
}

internal fun MainActivity.buildCommandBarOverlay(): FrameLayout {
    // On the command bar (search screen), swiping left-to-right anywhere
    // returns to the previous tab instead of opening the sidebar.
    // If there is no previous tab to return to, it falls back to opening the sidebar.
    val overlay = object : FrameLayout(this) {
        private var downX = 0f
        private var downY = 0f
        private var gestureMode = CommandBarGestureMode.UNDECIDED
        private var originTarget: CommandBarOrigin? = null
        private var sidebarFired = false

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (sidebarOpen || pageAnimBusy || newPagePreview != null || activeSheetOverlay != null) {
                return super.dispatchTouchEvent(ev)
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    gestureMode = CommandBarGestureMode.UNDECIDED
                    originTarget = findCommandBarOriginTab()
                    sidebarFired = false
                    return super.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (gestureMode == CommandBarGestureMode.DISMISS_DRAG) {
                        cancelDismissCommandBarToOrigin(originTarget)
                        gestureMode = CommandBarGestureMode.IGNORED
                        originTarget = null
                        return true
                    }
                    gestureMode = CommandBarGestureMode.IGNORED
                    return super.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    when (gestureMode) {
                        CommandBarGestureMode.UNDECIDED -> {
                            if (dx > dpF(GestureThresholds.COMMAND_BAR_SWIPE_SLOP_DP) &&
                                dx > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                            ) {
                                val target = originTarget
                                if (target != null) {
                                    gestureMode = CommandBarGestureMode.DISMISS_DRAG
                                    hideKeyboard()
                                    prepareOriginWebViewUnderCommandBar(target)
                                    val cancel = MotionEvent.obtain(ev)
                                    cancel.action = MotionEvent.ACTION_CANCEL
                                    super.dispatchTouchEvent(cancel)
                                    cancel.recycle()
                                    val w = pageWidth().toFloat()
                                    val m = dx.coerceIn(0f, w)
                                    translationX = m
                                    webViewPool[target.tabId]?.translationX = m - w
                                    return true
                                } else {
                                    gestureMode = CommandBarGestureMode.SIDEBAR_FALLBACK
                                }
                            } else if (dx < -dpF(GestureThresholds.COMMAND_BAR_SWIPE_SLOP_DP) &&
                                abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                            ) {
                                // Swallow left swipes on the command bar so lifting
                                // the finger never clicks a suggestion row underneath
                                // (nor stacks another empty new tab).
                                gestureMode = CommandBarGestureMode.SWALLOW_LEFT_SWIPE
                                val cancel = MotionEvent.obtain(ev)
                                cancel.action = MotionEvent.ACTION_CANCEL
                                super.dispatchTouchEvent(cancel)
                                cancel.recycle()
                                return true
                            } else if (abs(dy) > dpF(GestureThresholds.SWIPE_SLOP_DP)) {
                                gestureMode = CommandBarGestureMode.IGNORED
                            }
                        }
                        CommandBarGestureMode.DISMISS_DRAG -> {
                            val w = pageWidth().toFloat()
                            val m = dx.coerceIn(0f, w)
                            translationX = m
                            originTarget?.tabId?.let { webViewPool[it]?.translationX = m - w }
                            return true
                        }
                        CommandBarGestureMode.SIDEBAR_FALLBACK -> {
                            if (!sidebarFired &&
                                dx > dpF(GestureThresholds.COMMAND_BAR_SIDEBAR_TRIGGER_DP) &&
                                dx > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                            ) {
                                sidebarFired = true
                                hideKeyboard()
                                openSidebar()
                                return true
                            }
                        }
                        CommandBarGestureMode.SWALLOW_LEFT_SWIPE -> return true
                        CommandBarGestureMode.IGNORED -> Unit
                    }
                    return super.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode == CommandBarGestureMode.SWALLOW_LEFT_SWIPE) {
                        gestureMode = CommandBarGestureMode.UNDECIDED
                        originTarget = null
                        return true
                    }
                    if (gestureMode == CommandBarGestureMode.DISMISS_DRAG) {
                        val dx = ev.rawX - downX
                        val target = originTarget
                        val threshold = minOf(pageWidth() * 0.30f, dpF(200))
                        gestureMode = CommandBarGestureMode.UNDECIDED
                        originTarget = null
                        if (target != null && ev.actionMasked == MotionEvent.ACTION_UP && dx >= threshold) {
                            commitDismissCommandBarToOrigin(target)
                        } else {
                            cancelDismissCommandBarToOrigin(target)
                        }
                        return true
                    }
                    gestureMode = CommandBarGestureMode.UNDECIDED
                    originTarget = null
                    return super.dispatchTouchEvent(ev)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setPadding(dp(16), dp(20) + lastTopInset, dp(16), maxOf(lastBottomInset, lastImeInset) + dp(16))
    }

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        elevation = dpF(18)
        clipToOutline = true
    }
    commandBarCard = card

    // Top input row (transparent inside the darker command bar card)
    val inputRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(12), dp(12))
    }
    commandBarInputRow = inputRow
    inputRow.addView(SearchIconView(this, accent), LinearLayout.LayoutParams(dp(22), dp(22)).apply {
        rightMargin = dp(12)
    })
    val input = EditText(this).apply {
        hint = "Search or enter URL..."
        textSize = 17f
        setTextColor(textMain)
        setHintTextColor(muted)
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setPadding(0, dp(4), dp(4), dp(4))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        setOnEditorActionListener { _, actionId, ev ->
            val go = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
            if (go) {
                val first = commandBarResults.firstOrNull()
                if (first != null) {
                    executeCommandResult(first)
                } else {
                    val raw = text.toString().trim()
                    if (raw.isNotEmpty()) {
                        val target = CommandSearch.resolveNavigationUrl(raw, state.searchEngine)
                        hideKeyboard()
                        openInActiveTab(target)
                    }
                }
                true
            } else false
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString() ?: ""
                commandBarClearBtn.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                scheduleCommandBarSuggestions(text)
                refreshCommandBarResults()
            }
        })
    }
    commandBarInput = input
    inputRow.addView(input)

    val clearBtn = TextView(this).apply {
        text = "✕"
        textSize = 14f
        setTextColor(muted)
        gravity = Gravity.CENTER
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        setOnClickListener { input.setText("") }
    }
    commandBarClearBtn = clearBtn
    inputRow.addView(clearBtn)
    card.addView(inputRow, LinearLayout.LayoutParams(-1, -2))

    // Subtle divider between input and results
    card.addView(View(this).apply {
        setBackgroundColor(Color.argb(65, 0xA3, 0xA8, 0xC2))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    })

    // Scrollable suggestion list
    val resultsBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    commandBarResultsBox = resultsBox

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(resultsBox, FrameLayout.LayoutParams(-1, -2))
    }
    commandBarScroll = scroll
    card.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

    val cardMaxW = dp(560)
    val screenW = resources.displayMetrics.widthPixels
    val lpW = if (screenW - dp(32) > cardMaxW) cardMaxW else -1
    overlay.addView(card, FrameLayout.LayoutParams(lpW, -2).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        topMargin = if (lastImeInset > 0) dp(4) else dp(28)
    })

    return overlay
}

internal fun MainActivity.updateCommandBarCardWidth() {
    if (!isCommandBarOverlayInitialized()) return
    val cardMaxW = dp(560)
    val availW = resources.displayMetrics.widthPixels - if (isTwoPaneActive) sidebarWidth else 0
    val desiredW = if (availW - dp(32) > cardMaxW) cardMaxW else FrameLayout.LayoutParams.MATCH_PARENT
    (commandBarCard.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
        if (lp.width != desiredW) {
            lp.width = desiredW
            commandBarCard.layoutParams = lp
        }
    }
}

internal fun MainActivity.updateCommandBarInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
    if (!isCommandBarOverlayInitialized()) return
    val imeOpen = imeInset > 0
    commandBarOverlay.setPadding(
        dp(16),
        (if (imeOpen) dp(8) else dp(20)) + topInset,
        dp(16),
        maxOf(bottomInset, imeInset) + dp(12)
    )
    (commandBarCard.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
        val desiredTop = if (imeOpen) dp(4) else dp(28)
        if (lp.topMargin != desiredTop) {
            lp.topMargin = desiredTop
            commandBarCard.layoutParams = lp
        }
    }
}

internal fun MainActivity.applyCommandBarTheme() {
    if (!isCommandBarOverlayInitialized()) return
    val palette = themePalette
    commandBarOverlay.background = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.commandBarTop, palette.commandBarBottom)
    )
    commandBarCard.background = rounded(palette.commandBarCard, 20, palette.commandBarBorder, strokeDp = 1)
    if (isCommandBarInputRowInitialized()) {
        commandBarInputRow.background = null
    }
}

internal fun MainActivity.showCommandBar(autoFocus: Boolean) {
    if (!isCommandBarOverlayInitialized()) return
    applyCommandBarTheme()
    commandBarVisible = true
    commandBarOverlay.visibility = View.VISIBLE
    commandBarOverlay.alpha = 1f
    if (autoFocus) {
        commandBarSuggestions = emptyList()
        commandBarInput.setText("")
        commandBarClearBtn.visibility = View.GONE
        refreshCommandBarResults()
        showKeyboard(commandBarInput)
    } else {
        refreshCommandBarResults()
    }
}

internal fun MainActivity.hideCommandBar() {
    if (!isCommandBarOverlayInitialized() || !commandBarVisible) return
    commandBarVisible = false
    commandBarSuggestSeq++
    commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
    commandBarOverlay.translationX = 0f
    commandBarOverlay.visibility = View.GONE
    hideKeyboard()
}

internal fun MainActivity.scheduleCommandBarSuggestions(raw: String) {
    val seq = ++commandBarSuggestSeq
    commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
    val q = raw.trim()
    if (q.isEmpty() || CommandSearch.looksLikeUrl(q)) {
        commandBarSuggestions = emptyList()
        return
    }
    val engineId = state.searchEngine
    val r = Runnable {
        commandBarSuggestExecutor.execute {
            val list = CommandSearch.fetchSuggestions(q, engineId, maxCount = 5)
            runOnUiThread {
                if (seq == commandBarSuggestSeq && commandBarVisible) {
                    commandBarSuggestions = list
                    refreshCommandBarResults()
                }
            }
        }
    }
    commandBarSuggestRunnable = r
    commandBarSuggestHandler.postDelayed(r, 150L)
}

internal fun MainActivity.refreshCommandBarResults(excludeActiveTab: Boolean = true) {
    if (!isCommandBarResultsBoxInitialized()) return
    val query = commandBarInput.text?.toString() ?: ""
    val activeId = if (excludeActiveTab) space.activeTab()?.id else null
    val items = CommandSearch.query(
        state,
        query,
        excludeTabId = activeId,
        suggestions = if (query.isBlank()) emptyList() else commandBarSuggestions,
        limit = 14
    )
    commandBarResults = items
    commandBarResultsBox.removeAllViews()
    commandBarScroll.scrollTo(0, 0)

    if (items.isEmpty()) {
        commandBarResultsBox.addView(TextView(this).apply {
            text = "候補がありません"
            textSize = 14f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(22), dp(12), dp(22))
        })
        return
    }

    val highlightFirst = query.isNotBlank()
    var lastSpaceSectionId: Long? = null
    var historyHeaderShown = false
    for ((index, item) in items.withIndex()) {
        if (query.isBlank()) {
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
                            background = rounded(item.spaceColor ?: accent, 4)
                            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                                rightMargin = dp(7)
                            }
                        })
                        header.addView(TextView(this).apply {
                            text = item.spaceName ?: "スペース"
                            textSize = 11.5f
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
                            textSize = 11.5f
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

private fun MainActivity.commandBarRow(item: CommandResult, isHighlighted: Boolean): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = if (isHighlighted) {
            rounded(blendColors(tileSel, space.color, 0.18f), 13)
        } else {
            rounded(Color.TRANSPARENT, 13)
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
                    blendColors(tile, accent, 0.25f)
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
        CommandItemKind.URL -> FrameLayout(this).apply {
            background = rounded(blendColors(tile, accent, 0.25f), 8)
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
        textSize = 15f
        typeface = if (isHighlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    if (item.subtitle.isNotBlank()) {
        textCol.addView(TextView(this).apply {
            text = item.subtitle
            textSize = 12f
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
            badgeText = if (item.isCurrentSpace) "Tab" else (item.spaceName ?: "別スペース")
            badgeColor = item.spaceColor ?: accent
        }
        CommandItemKind.PINNED -> {
            badgeText = if (item.isCurrentSpace) "Stock" else (item.spaceName ?: "Stock")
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
            badgeColor = accent
        }
        CommandItemKind.QUICK_SEARCH -> {
            badgeText = item.badgeLabel ?: "検索"
            badgeColor = accent
        }
        CommandItemKind.SUGGESTION -> {
            badgeText = "候補"
            badgeColor = muted
        }
        CommandItemKind.URL -> {
            badgeText = "開く"
            badgeColor = accent
        }
    }
    val isMutedBadge = item.kind == CommandItemKind.HISTORY || item.kind == CommandItemKind.SUGGESTION
    val badge = TextView(this).apply {
        text = badgeText
        textSize = 11f
        setTextColor(if (isMutedBadge) muted else Color.WHITE)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = rounded(
            if (isMutedBadge) {
                Color.argb(65, 0xA3, 0xA8, 0xC2)
            } else {
                blendColors(Color.rgb(0x1E, 0x22, 0x43), badgeColor, 0.45f)
            },
            8
        )
        maxLines = 1
    }
    row.addView(badge)

    return row
}

internal fun MainActivity.executeCommandResult(item: CommandResult) {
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
                val emptyNewTab = space.activeTab()?.takeIf { isNewTabUrl(it.url) && it.id != targetTab.id }
                val originSpace = space
                if (emptyNewTab != null) {
                    originSpace.tabs.remove(emptyNewTab)
                    destroyTabWebView(emptyNewTab.id)
                }
                state.activeFavoriteTabId = -1L
                state.currentSpaceId = targetSpace.id
                targetSpace.activeTabId = targetTab.id
                if (swipeGuardId == emptyNewTab?.id) {
                    swipeGuardId = -1L
                    swipeGuardUrl = null
                }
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
        CommandItemKind.URL,
        CommandItemKind.SEARCH,
        CommandItemKind.SUGGESTION,
        CommandItemKind.FAVORITE,
        CommandItemKind.HISTORY,
        CommandItemKind.ARCHIVE -> {
            openInActiveTab(item.url)
        }
    }
}
