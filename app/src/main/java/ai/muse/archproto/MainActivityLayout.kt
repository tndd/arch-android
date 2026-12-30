package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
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
        (pageProgressBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != 0) {
                lp.topMargin = 0
                pageProgressBar.layoutParams = lp
            }
        }
        sidebar.setPadding(dp(16), dp(12) + topInset, dp(16), bottomInset)
        overlayPanels.forEach { it.applyInsets(topInset, bottomInset, imeInset) }
        if (activeSheetIsCentered) {
            activeSheetOverlay?.setPadding(0, topInset, 0, maxOf(bottomInset, imeInset))
        } else {
            activeSheetOverlay?.setPadding(0, 0, 0, 0)
            activeSheetCard?.setPadding(dp(20), dp(4), dp(20), dp(18) + maxOf(bottomInset, imeInset))
        }
        insets
    }
}

internal fun MainActivity.updatePageProgress(progress: Int) {
    if (!isPageProgressBarInitialized()) return
    val p = progress.coerceIn(0, 100)
    pageProgressBar.animate().cancel()
    if (p < 100) {
        pageProgressBar.alpha = 1f
        pageProgressBar.animate().scaleX((p / 100f).coerceAtLeast(0.08f)).setDuration(120).start()
    } else {
        pageProgressBar.animate().scaleX(1f).setDuration(100).withEndAction {
            pageProgressBar.animate().alpha(0f).setDuration(220).withEndAction {
                pageProgressBar.scaleX = 0f
            }.start()
        }.start()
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
    refreshSidebarDynamic()
}

internal fun MainActivity.applyTwoPaneLayout() {
    if (!isSidebarInitialized() || isInPictureInPictureMode) return
    val eligible = canUseTwoPane()
    if (!eligible && sidebarPinnedTwoPane) {
        sidebarPinnedTwoPane = false
    }
    val active = isTwoPaneActive
    if (isSidebarPinInitialized()) {
        sidebarPinBtn.visibility = if (eligible) View.VISIBLE else View.GONE
        sidebarPinBtn.background = if (active) {
            rounded(ThemePaletteFactory.withAlpha(themePalette.accentColor, 0x33), 10, themePalette.accentColor, 1)
        } else {
            rounded(themePalette.tileBg, 10)
        }
        sidebarPinIcon.pinned = active
        sidebarPinIcon.tintColor = if (active) themePalette.accentColor else muted
    }
    sidebarWidth = computeSidebarWidth()
    (sidebar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
        if (lp.width != sidebarWidth) {
            lp.width = sidebarWidth
            sidebar.layoutParams = lp
        }
    }
    val contentLeft = if (active) sidebarWidth else 0
    if (isWebContainerInitialized()) {
        (webContainer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.leftMargin != contentLeft) {
                lp.leftMargin = contentLeft
                webContainer.layoutParams = lp
            }
        }
    }
    if (isCommandBarOverlayInitialized()) {
        (commandBarOverlay.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.leftMargin != contentLeft) {
                lp.leftMargin = contentLeft
                commandBarOverlay.layoutParams = lp
            }
        }
    }
    if (isFindInPageInitialized()) {
        findInPageController.applyTwoPaneOffset(contentLeft)
    }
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
    if (isAddressEditInitialized()) addressEdit.clearFocus()
}

internal fun MainActivity.showKeyboard(target: View) {
    target.requestFocus()
    target.post {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
    }
}
