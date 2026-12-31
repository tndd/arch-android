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
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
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
    webViewManager.switchVisibleWebView(wv, resetTransform = false)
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
            val valid = when (origin) {
                is CommandBarOrigin.SpaceTab -> origin.space in state.spaces && origin.tab in origin.space.tabs
                is CommandBarOrigin.FavoriteTab -> origin.favorite in state.favorites
            }
            if (!valid) {
                cancelDismissCommandBarToOrigin(null)
                return@withEndAction
            }
            discardCommandBlank(origin.tabId)
            commandBarOriginSpaceId = -1L
            commandBarOriginTabId = -1L
            commandBarOriginFavoriteTabId = -1L
            hideCommandBar()
            when (origin) {
                is CommandBarOrigin.SpaceTab -> {
                    state.selectTab(origin.space, origin.tab)
                    showTabWebView(origin.tab, quietInitialLoad = true)
                }
                is CommandBarOrigin.FavoriteTab -> {
                    state.selectFavorite(origin.favorite)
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
        private val velocity = HorizontalSwipeTracker()

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if ((sidebarOpen && !isTwoPaneActive) || pageAnimBusy || newPagePreview != null || activeSheetOverlay != null) {
                velocity.release()
                return super.dispatchTouchEvent(ev)
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    gestureMode = CommandBarGestureMode.UNDECIDED
                    originTarget = findCommandBarOriginTab()
                    sidebarFired = false
                    velocity.begin(ev)
                    return super.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    velocity.release()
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
                    velocity.track(ev)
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
                    val vx = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        velocity.finishAndGetXVelocity(ev)
                    } else {
                        velocity.release()
                        0f
                    }
                    if (gestureMode == CommandBarGestureMode.SWALLOW_LEFT_SWIPE) {
                        gestureMode = CommandBarGestureMode.UNDECIDED
                        originTarget = null
                        return true
                    }
                    if (gestureMode == CommandBarGestureMode.DISMISS_DRAG) {
                        val dx = ev.rawX - downX
                        val target = originTarget
                        val threshold = minOf(pageWidth() * 0.30f, dpF(200))
                        val commit = ev.actionMasked == MotionEvent.ACTION_UP &&
                            HorizontalSwipeDecision.shouldCommit(
                                travelPx = dx,
                                velocityPxPerSec = vx,
                                distanceThresholdPx = threshold,
                                minFlingDistancePx = dpF(HorizontalSwipeDecision.DEFAULT_MIN_FLING_DISTANCE_DP.toInt()),
                                flingVelocityPxPerSec = dpF(HorizontalSwipeDecision.DEFAULT_FLING_VELOCITY_DP_PER_SEC.toInt())
                            )
                        gestureMode = CommandBarGestureMode.UNDECIDED
                        originTarget = null
                        if (target != null && commit) {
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
    commandBarSearchIcon = SearchIconView(this, themePalette.accentColor)
    inputRow.addView(commandBarSearchIcon, LinearLayout.LayoutParams(dp(22), dp(22)).apply {
        rightMargin = dp(10)
    })
    val modeChip = TextView(this).apply {
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(dp(9), dp(4), dp(9), dp(4))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            rightMargin = dp(8)
        }
        setOnClickListener {
            hapticTick(this)
            setCommandBarMode(CommandSearchMode.NORMAL)
        }
    }
    commandBarModeChip = modeChip
    inputRow.addView(modeChip)

    val input = object : EditText(this) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val base = super.onCreateInputConnection(outAttrs) ?: return null
            return object : InputConnectionWrapper(base, true) {
                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    if (beforeLength > 0 && text.isNullOrEmpty() && commandBarMode != CommandSearchMode.NORMAL) {
                        setCommandBarMode(CommandSearchMode.NORMAL)
                        return true
                    }
                    return super.deleteSurroundingText(beforeLength, afterLength)
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        event.keyCode == KeyEvent.KEYCODE_DEL &&
                        text.isNullOrEmpty() &&
                        commandBarMode != CommandSearchMode.NORMAL
                    ) {
                        setCommandBarMode(CommandSearchMode.NORMAL)
                        return true
                    }
                    return super.sendKeyEvent(event)
                }
            }
        }
    }.apply {
        hint = CommandSearchMode.NORMAL.hintText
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
        setOnKeyListener { _, keyCode, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN &&
                keyCode == KeyEvent.KEYCODE_DEL &&
                text.isNullOrEmpty() &&
                commandBarMode != CommandSearchMode.NORMAL
            ) {
                setCommandBarMode(CommandSearchMode.NORMAL)
                true
            } else false
        }
        setOnEditorActionListener { _, actionId, ev ->
            val go = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
            if (go) {
                val first = commandBarResults.firstOrNull()
                if (first != null) {
                    executeCommandResult(first)
                } else if (commandBarMode == CommandSearchMode.NORMAL) {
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
                if (commandBarUpdatingInput) return
                val text = s?.toString() ?: ""
                if (CommandSearch.isSingleLeadingSpace(text)) {
                    commandBarUpdatingInput = true
                    setText("")
                    commandBarUpdatingInput = false
                    hapticTick(this@apply)
                    setCommandBarMode(CommandSearch.nextModeOnEmptySpace(commandBarMode))
                    return
                }
                commandBarClearBtn.visibility =
                    if (text.isEmpty() && commandBarMode == CommandSearchMode.NORMAL) View.GONE else View.VISIBLE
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
        setOnClickListener {
            input.setText("")
            setCommandBarMode(CommandSearchMode.NORMAL)
        }
    }
    commandBarClearBtn = clearBtn
    inputRow.addView(clearBtn)
    card.addView(inputRow, LinearLayout.LayoutParams(-1, -2))

    // Subtle divider between input and results
    card.addView(View(this).apply {
        setBackgroundColor(Color.argb(65, 0xA3, 0xA8, 0xC2))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    })

    // Subtle discovery hint bar for empty-space mode switching
    val hintRow = TextView(this).apply {
        text = "空白1回で「履歴」・2回で「モード選択」"
        textSize = 11.5f
        setTextColor(muted)
        setPadding(dp(16), dp(7), dp(16), dp(7))
    }
    commandBarHintRow = hintRow
    card.addView(hintRow, LinearLayout.LayoutParams(-1, -2))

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
    if (!uiReady) return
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
    if (!uiReady) return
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

internal fun MainActivity.commandBarModeColor(mode: CommandSearchMode): Int = when (mode) {
    CommandSearchMode.HISTORY -> themePalette.accentColor
    CommandSearchMode.ARCHIVE -> archiveRed
    CommandSearchMode.STOCK -> Color.rgb(0x2E, 0xC4, 0xB6)
    CommandSearchMode.TABS -> Color.rgb(0x8B, 0x7C, 0xFF)
    CommandSearchMode.FAVORITES -> favGold
    CommandSearchMode.ACTIONS -> muted
    CommandSearchMode.PICKER, CommandSearchMode.NORMAL -> textMain
}

internal fun MainActivity.setCommandBarMode(next: CommandSearchMode) {
    if (!uiReady) return
    commandBarMode = next
    updateCommandBarModeChrome()
    if (next != CommandSearchMode.NORMAL) {
        commandBarSuggestions = emptyList()
    }
    refreshCommandBarResults()
}

internal fun MainActivity.updateCommandBarModeChrome() {
    if (!uiReady) return
    val mode = commandBarMode
    commandBarInput.hint = mode.hintText
    if (mode == CommandSearchMode.NORMAL) {
        commandBarModeChip.visibility = View.GONE
    } else {
        val color = commandBarModeColor(mode)
        commandBarModeChip.text = "${mode.label} ×"
        commandBarModeChip.setTextColor(color)
        commandBarModeChip.background = rounded(ThemePaletteFactory.withAlpha(color, 0x30), 9)
        commandBarModeChip.visibility = View.VISIBLE
    }
    val hasText = commandBarInput.text?.isNotEmpty() == true
    commandBarClearBtn.visibility = if (hasText || mode != CommandSearchMode.NORMAL) View.VISIBLE else View.GONE
    commandBarHintRow.visibility = when {
        mode == CommandSearchMode.NORMAL && !hasText -> {
            commandBarHintRow.text = "空白1回で「履歴」・2回で「モード選択」"
            View.VISIBLE
        }
        mode == CommandSearchMode.HISTORY && !hasText -> {
            commandBarHintRow.text = "もう一度「空白」でアーカイブ・ストック等の選択へ（⌫で解除）"
            View.VISIBLE
        }
        mode == CommandSearchMode.PICKER && !hasText -> {
            commandBarHintRow.text = "検索対象を選択してください（⌫で解除）"
            View.VISIBLE
        }
        else -> View.GONE
    }
}

internal fun MainActivity.applyCommandBarTheme() {
    if (!uiReady) return
    val palette = themePalette
    commandBarOverlay.background = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.commandBarTop, palette.commandBarBottom)
    )
    commandBarCard.background = rounded(palette.commandBarCard, 20, palette.commandBarBorder, strokeDp = 1)
    commandBarInputRow.background = null
    commandBarInput.setTextColor(palette.textMain)
    commandBarInput.setHintTextColor(palette.textMuted)
    commandBarClearBtn.setTextColor(palette.textMuted)
    commandBarHintRow.setTextColor(palette.textMuted)
    commandBarSearchIcon.tintColor = palette.accentColor
    commandBarHintRow.setBackgroundColor(ThemePaletteFactory.withAlpha(palette.accentColor, 0x14))
    updateCommandBarModeChrome()
}

internal fun MainActivity.showCommandBar(autoFocus: Boolean, initialText: String = "", selectAll: Boolean = false) {
    if (!uiReady) return
    commandBarMode = CommandSearchMode.NORMAL
    applyCommandBarTheme()
    commandBarVisible = true
    commandBarOverlay.visibility = View.VISIBLE
    commandBarOverlay.alpha = 1f
    if (autoFocus || initialText.isNotEmpty()) {
        commandBarSuggestions = emptyList()
        commandBarUpdatingInput = true
        commandBarInput.setText(initialText)
        if (selectAll && initialText.isNotEmpty()) {
            commandBarInput.selectAll()
        } else {
            commandBarInput.setSelection(initialText.length)
        }
        commandBarUpdatingInput = false
        updateCommandBarModeChrome()
        refreshCommandBarResults()
        if (autoFocus) showKeyboard(commandBarInput)
    } else {
        updateCommandBarModeChrome()
        refreshCommandBarResults()
    }
    updatePipParams()
    syncSystemBarAppearance(animate = true)
}

internal fun MainActivity.hideCommandBar(syncPip: Boolean = true) {
    if (!uiReady || !commandBarVisible) return
    commandBarVisible = false
    commandBarMode = CommandSearchMode.NORMAL
    commandBarSuggestSeq++
    commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
    commandBarOverlay.translationX = 0f
    commandBarOverlay.visibility = View.GONE
    hideKeyboard()
    syncSystemBarAppearance(animate = true)
    if (!syncPip) return
    syncActiveTabPipState(forceReportMedia = false)
}

internal fun MainActivity.discardCommandBlank(targetId: Long) {
    val removedId = state.discardCommandBlank(targetId) ?: return
    destroyTabWebView(removedId)
    if (swipeGuardId == removedId) {
        swipeGuardId = -1L
        swipeGuardUrl = null
    }
}
