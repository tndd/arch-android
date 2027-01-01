package ai.muse.archproto

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// ---- Window insets, two-pane layout, progress bar, haptics & crash UI ------

internal fun MainActivity.showCrashReportScreen(report: String, onContinue: () -> Unit) {
    crashReportShown = true
    val palette = ThemePaletteFactory.DEFAULT
    val page = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.sidebarTop)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    page.addView(TextView(this).apply {
        text = "前回のクラッシュレポート"
        setTextColor(textMain)
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
    })
    val scroll = ScrollView(this)
    scroll.addView(TextView(this).apply {
        text = report
        setTextColor(muted)
        textSize = 11f
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
    })
    page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    page.addView(TextView(this).apply {
        text = "このまま起動する"
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        background = rounded(palette.accentColor, 22)
        setPadding(0, dp(12), 0, dp(12))
        setOnClickListener {
            try {
                crashFile.delete()
            } catch (_: Exception) {
                // If the delete fails the report will simply be shown once more on the next launch.
            }
            crashReportShown = false
            onContinue()
        }
    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    setContentView(page)
}

internal fun MainActivity.setupEdgeToEdge() {
    window.statusBarColor = Color.TRANSPARENT
    window.navigationBarColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.setSystemBarsAppearance(
            0,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        )
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    root.setOnApplyWindowInsetsListener { _, insets ->
        val topInset: Int
        val bottomInset: Int
        val imeInset: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            topInset = bars.top
            bottomInset = bars.bottom
            imeInset = ime.bottom
        } else {
            @Suppress("DEPRECATION")
            topInset = insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            bottomInset = insets.systemWindowInsetBottom
            imeInset = 0
        }
        lastTopInset = topInset
        lastBottomInset = bottomInset
        lastImeInset = imeInset
        if (isInPictureInPictureMode) {
            webContainer.setPadding(0, 0, 0, 0)
        } else {
            webContainer.setPadding(0, topInset, 0, bottomInset)
        }
        (topBarBackdrop.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.height != topInset) {
                lp.height = topInset
                topBarBackdrop.layoutParams = lp
            }
        }
        (bottomBarBackdrop.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.height != bottomInset) {
                lp.height = bottomInset
                bottomBarBackdrop.layoutParams = lp
            }
        }
        (pageProgressBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != 0) {
                lp.topMargin = 0
                pageProgressBar.layoutParams = lp
            }
        }
        sidebar.setPadding(dp(16), dp(12) + topInset, dp(16), bottomInset)
        overlayPanels.forEach { it.applyInsets(topInset, bottomInset, imeInset) }
        syncSystemBarAppearance(animate = false)
        insets
    }
    if (Build.VERSION.SDK_INT >= 30) {
        root.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(
            DISPATCH_MODE_CONTINUE_ON_SUBTREE
        ) {
            override fun onProgress(
                insets: WindowInsets,
                runningAnimations: MutableList<WindowInsetsAnimation>
            ): WindowInsets {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                lastImeInset = ime.bottom
                overlayPanels.forEach { it.applyInsets(bars.top, bars.bottom, ime.bottom) }
                return insets
            }
        })
    }
}

internal fun MainActivity.probeWebSystemBarColors(target: WebView) {
    if (!uiReady || isDestroyed || isFinishing) return
    val url = target.url
    if (url.isNullOrBlank() || isNewTabUrl(url) || url.startsWith("about:")) {
        pageTopBarColor = null
        pageBottomBarColor = null
        syncSystemBarAppearance(animate = true)
        return
    }
    target.evaluateJavascript(SystemBarTintParser.PROBE_JS) { raw ->
        if (isDestroyed || isFinishing || !isWebViewInitialized() || webView !== target) return@evaluateJavascript
        val parsed = SystemBarTintParser.parseProbeJson(raw)
        pageTopBarColor = parsed?.topColor
        pageBottomBarColor = parsed?.bottomColor
        syncSystemBarAppearance(animate = true)
    }
}

internal fun MainActivity.syncSystemBarAppearance(animate: Boolean = true) {
    if (!uiReady || isDestroyed || isFinishing) return
    val palette = themePalette
    val overlayActive =
        (sidebarOpen && !isTwoPaneActive) ||
            commandBarVisible ||
            isSettingsPageShown() ||
            isHistoryPageShown() ||
            activeSheetOverlay != null ||
            readerMode.isReaderModeShown()
    val targetTop = if (overlayActive) palette.sidebarTop else (pageTopBarColor ?: palette.sidebarBottom)
    val targetBottom = if (overlayActive) palette.sidebarBottom else (pageBottomBarColor ?: pageTopBarColor ?: palette.sidebarBottom)

    applySystemBarIconContrast(
        lightStatusBar = SystemBarTintParser.shouldUseLightBarIcons(targetTop),
        lightNavBar = SystemBarTintParser.shouldUseLightBarIcons(targetBottom)
    )

    barColorAnimator?.cancel()
    if (!animate || (currentTopBarColor == targetTop && currentBottomBarColor == targetBottom)) {
        currentTopBarColor = targetTop
        currentBottomBarColor = targetBottom
        topBarBackdrop.setBackgroundColor(targetTop)
        bottomBarBackdrop.setBackgroundColor(targetBottom)
        return
    }
    val startTop = currentTopBarColor
    val startBottom = currentBottomBarColor
    barColorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 220L
        interpolator = DecelerateInterpolator()
        addUpdateListener { anim ->
            val f = anim.animatedFraction
            val t = ThemePaletteFactory.blendArgb(startTop, targetTop, f)
            val b = ThemePaletteFactory.blendArgb(startBottom, targetBottom, f)
            currentTopBarColor = t
            currentBottomBarColor = b
            topBarBackdrop.setBackgroundColor(t)
            bottomBarBackdrop.setBackgroundColor(b)
        }
        start()
    }
}

private fun MainActivity.applySystemBarIconContrast(lightStatusBar: Boolean, lightNavBar: Boolean) {
    if (lastLightStatusBar == lightStatusBar && lastLightNavBar == lightNavBar) return
    lastLightStatusBar = lightStatusBar
    lastLightNavBar = lightNavBar
    if (Build.VERSION.SDK_INT >= 30) {
        var appearance = 0
        if (lightStatusBar) appearance = appearance or WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        if (lightNavBar) appearance = appearance or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(
            appearance,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        )
    } else {
        @Suppress("DEPRECATION")
        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (lightStatusBar) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (lightNavBar) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
    }
}

/** 表示するタブが変わったとき、進捗バーと停止ボタンをそのタブの状態に合わせる。 */
internal fun MainActivity.showTabProgress(progress: Int?) {
    if (!uiReady) return
    if (progress != null) {
        updatePageProgress(progress)
        return
    }
    activePageLoading = false
    addressReloadStopBtn.stopping = false
    addressReloadStopBtn.contentDescription = "再読み込み"
    pageProgressBar.animate().cancel()
    pageProgressBar.alpha = 0f
    pageProgressBar.scaleX = 0f
    pageStopPill.animate().cancel()
    pageStopPill.visibility = View.GONE
}

internal fun MainActivity.updatePageProgress(progress: Int) {
    if (!uiReady) return
    val p = progress.coerceIn(0, 100)
    val loading = p in 1..99 && !commandBarVisible
    activePageLoading = loading
    addressReloadStopBtn.stopping = loading
    addressReloadStopBtn.contentDescription = if (loading) "読み込みを停止" else "再読み込み"
    pageProgressBar.animate().cancel()
    if (p < 100) {
        pageProgressBar.alpha = 1f
        pageProgressBar.animate().scaleX((p / 100f).coerceAtLeast(0.08f)).setDuration(120).start()
        if (loading && !isInPictureInPictureMode && pageStopPill.visibility != View.VISIBLE) {
            pageStopPill.animate().cancel()
            pageStopPill.visibility = View.VISIBLE
            pageStopPill.alpha = 0f
            pageStopPill.animate().alpha(1f).setDuration(150).start()
        }
    } else {
        pageProgressBar.animate().scaleX(1f).setDuration(100).withEndAction {
            pageProgressBar.animate().alpha(0f).setDuration(220).withEndAction {
                pageProgressBar.scaleX = 0f
            }.start()
        }.start()
        if (pageStopPill.visibility == View.VISIBLE) {
            pageStopPill.animate().cancel()
            pageStopPill.animate().alpha(0f).setDuration(160).withEndAction {
                if (!activePageLoading) pageStopPill.visibility = View.GONE
            }.start()
        }
    }
}

@Suppress("DEPRECATION")
internal fun MainActivity.hapticTick(v: View?) {
    if (Build.VERSION.SDK_INT >= 33) {
        v?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    } else {
        v?.performHapticFeedback(
            HapticFeedbackConstants.CLOCK_TICK,
            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }
}

// Two-pane uses a compact desktop-Arc sidebar width; one-pane overlay caps
// at 420dp so unfolded foldables do not get an oversized sheet.
internal fun MainActivity.computeSidebarWidth(): Int {
    val screenW = resources.displayMetrics.widthPixels
    return if (isTwoPaneActive) {
        minOf((screenW * 0.34).toInt(), dp(320)).coerceAtLeast(dp(250))
    } else {
        minOf((screenW * 0.84).toInt(), dp(420))
    }
}

internal fun MainActivity.toggleTwoPaneSidebar() {
    if (!canUseTwoPane()) return
    sidebarPinnedTwoPane = !sidebarPinnedTwoPane
    if (sidebarPinnedTwoPane) {
        sidebarOpen = true
    }
    applyTwoPaneLayout()
    hapticTick(sidebarPinBtn)
    saveState()
    refreshSidebarDynamic()
}

internal fun MainActivity.applyTwoPaneLayout() {
    if (!uiReady || isInPictureInPictureMode) return
    val eligible = canUseTwoPane()
    val active = isTwoPaneActive
    // 折りたたんで狭くなったときは、開きっぱなしのサイドバーでページを隠さない。
    if (twoPaneApplied && !eligible) sidebarOpen = false
    twoPaneApplied = active
    sidebarPinBtn.visibility = if (eligible) View.VISIBLE else View.GONE
    sidebarPinBtn.background = if (active) {
        rounded(ThemePaletteFactory.withAlpha(themePalette.accentColor, 0x33), 10, themePalette.accentColor, 1)
    } else {
        rounded(themePalette.tileBg, 10)
    }
    sidebarPinIcon.pinned = active
    sidebarPinIcon.tintColor = if (active) themePalette.accentColor else muted
    sidebarWidth = computeSidebarWidth()
    (sidebar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
        if (lp.width != sidebarWidth) {
            lp.width = sidebarWidth
            sidebar.layoutParams = lp
        }
    }
    val contentLeft = if (active) sidebarWidth else 0
    (webContainer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
        if (lp.leftMargin != contentLeft) {
            lp.leftMargin = contentLeft
            webContainer.layoutParams = lp
        }
    }
    (commandBarOverlay.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
        if (lp.leftMargin != contentLeft) {
            lp.leftMargin = contentLeft
            commandBarOverlay.layoutParams = lp
        }
    }
    findInPageController.applyTwoPaneOffset(contentLeft)
    sidebar.animate().cancel()
    if (active) {
        sidebarOpen = true
        scrim.visibility = View.GONE
        sidebar.translationX = 0f
    } else {
        scrim.visibility = if (sidebarOpen) View.VISIBLE else View.GONE
        sidebar.translationX = if (sidebarOpen) 0f else -sidebarWidth.toFloat()
    }
    updateCommandBarCardWidth()
}

internal fun MainActivity.hideKeyboard() {
    val imm = getSystemService(InputMethodManager::class.java)
    val token = currentFocus?.windowToken ?: window.decorView.windowToken
    imm?.hideSoftInputFromWindow(token, 0)
}

internal fun MainActivity.showKeyboard(target: View) {
    target.requestFocus()
    target.post {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
    }
}
