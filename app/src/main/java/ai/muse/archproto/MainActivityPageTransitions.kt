package ai.muse.archproto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

// ---- Pull-to-refresh indicator, new-page swipe transition & nav slide ------

internal fun MainActivity.resetPullRefreshIndicatorImmediate() {
    if (!isPullRefreshInitialized()) return
    pullRefreshGeneration++
    pullRefreshBadge.animate().cancel()
    pullRefreshIcon.animate().cancel()
    pullRefreshIcon.scaleX = 1f
    pullRefreshIcon.scaleY = 1f
    (pullRefreshIcon as? IOSRefreshSpinnerView)?.reset()
    pullRefreshBadge.visibility = View.GONE
    pullRefreshBadge.alpha = 0f
    pullRefreshBadge.translationY = -dpF(36)
    pullRefreshBadge.scaleX = 0.72f
    pullRefreshBadge.scaleY = 0.72f
}

internal fun MainActivity.pulsePullRefreshArmed() {
    if (!isPullRefreshInitialized()) return
    // Animate the inner spinner icon so continuous ACTION_MOVE updates on the badge never cancel it.
    pullRefreshIcon.animate().cancel()
    pullRefreshIcon.animate()
        .scaleX(1.24f)
        .scaleY(1.24f)
        .setStartDelay(0)
        .setDuration(110)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction {
            pullRefreshIcon.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setStartDelay(0)
                .setDuration(220)
                .setInterpolator(SpringMotion.overscrollSettle)
                .start()
        }
        .start()
}

internal fun MainActivity.updatePullRefreshIndicator(pullPx: Float, progress: Float, armed: Boolean) {
    if (!isPullRefreshInitialized()) return
    val p = themePalette
    pullRefreshGeneration++
    pullRefreshBadge.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    spinner?.updateColors(muted, p.accentColor)
    spinner?.setSpinning(false)
    spinner?.setProgress(progress, armed)
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        pullRefreshBadge.visibility = View.VISIBLE
        pullRefreshBadge.bringToFront()
    }
    // Keep the 40dp badge centered inside the rubber-band gap directly below the top inset.
    pullRefreshBadge.translationY = (pullPx * 0.5f - dpF(20)).coerceAtLeast(-dpF(30))
    pullRefreshBadge.alpha = (progress * 1.4f).coerceIn(0.18f, 1f)
    val scale = if (armed) 1f else 0.72f + 0.28f * progress.coerceIn(0f, 1f)
    pullRefreshBadge.scaleX = scale
    pullRefreshBadge.scaleY = scale
    pullRefreshBadge.background = if (armed) {
        rounded(p.tileSelectedBg, 20, ThemePaletteFactory.withAlpha(p.accentColor, 0xCC), 1)
    } else {
        rounded(p.tileSelectedBg, 20, ThemePaletteFactory.withAlpha(p.accentColor, 0x48), 1)
    }
}

internal fun MainActivity.startPullRefreshSpinning(): Int {
    if (!isPullRefreshInitialized()) return pullRefreshGeneration
    val gen = ++pullRefreshGeneration
    pullRefreshBadge.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    spinner?.setSpinning(true)
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        pullRefreshBadge.visibility = View.VISIBLE
        pullRefreshBadge.bringToFront()
    }
    pullRefreshBadge.animate()
        .translationY(dpF(8))
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setStartDelay(0)
        .setDuration(220)
        .setInterpolator(SpringMotion.overscrollSettle)
        .start()
    return gen
}

internal fun MainActivity.dismissPullRefreshIndicator(expectedGeneration: Int) {
    if (!isPullRefreshInitialized()) return
    if (expectedGeneration != pullRefreshGeneration) return
    val gen = ++pullRefreshGeneration
    pullRefreshBadge.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    pullRefreshBadge.animate()
        .translationY(-dpF(38))
        .alpha(0f)
        .scaleX(0.65f)
        .scaleY(0.65f)
        .setStartDelay(0)
        .setDuration(280)
        .setInterpolator(SpringMotion.overscrollSettle)
        .withEndAction {
            if (gen != pullRefreshGeneration) return@withEndAction
            spinner?.reset()
            pullRefreshIcon.scaleX = 1f
            pullRefreshIcon.scaleY = 1f
            pullRefreshBadge.visibility = View.GONE
            pullRefreshBadge.translationY = 0f
            pullRefreshBadge.scaleX = 1f
            pullRefreshBadge.scaleY = 1f
        }
        .start()
}

internal fun MainActivity.hidePullRefreshIndicator(triggerReload: Boolean) {
    if (!isPullRefreshInitialized()) return
    val gen = ++pullRefreshGeneration
    pullRefreshBadge.animate().cancel()
    pullRefreshIcon.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        spinner?.reset()
        return
    }
    spinner?.setSpinning(false)
    pullRefreshBadge.animate()
        .translationY(-dpF(38))
        .alpha(0f)
        .scaleX(0.65f)
        .scaleY(0.65f)
        .setStartDelay(0)
        .setDuration(if (triggerReload) 220 else 280)
        .setInterpolator(SpringMotion.overscrollSettle)
        .withEndAction {
            if (gen != pullRefreshGeneration) return@withEndAction
            spinner?.reset()
            pullRefreshIcon.scaleX = 1f
            pullRefreshIcon.scaleY = 1f
            pullRefreshBadge.visibility = View.GONE
            pullRefreshBadge.translationY = 0f
            pullRefreshBadge.scaleX = 1f
            pullRefreshBadge.scaleY = 1f
        }
        .start()
}

internal fun MainActivity.pageWidth(): Int =
    if (webView.width > 0) webView.width else resources.displayMetrics.widthPixels

internal fun MainActivity.beginNewPageDrag() {
    webView.animate().cancel()
    webView.alpha = 1f
    commandBarOverlay.animate().cancel()
    applyCommandBarTheme()
    commandBarSuggestions = emptyList()
    if (commandBarInput.text?.isNotEmpty() == true) {
        commandBarInput.setText("")
    }
    commandBarClearBtn.visibility = View.GONE
    refreshCommandBarResults(excludeActiveTab = false)
    commandBarVisible = true
    commandBarOverlay.visibility = View.VISIBLE
    commandBarOverlay.alpha = 1f
    commandBarOverlay.translationX = pageWidth().toFloat()
    newPagePreview = commandBarOverlay
}

internal fun MainActivity.applyNewPageDrag(dx: Float) {
    val preview = newPagePreview ?: return
    val w = pageWidth().toFloat()
    val m = (-dx).coerceIn(0f, w)
    webView.translationX = -m
    preview.translationX = w - m
}

internal fun MainActivity.finishNewPageDrag(dx: Float) {
    val threshold = minOf(pageWidth() * 0.35f, dpF(260))
    if (-dx >= threshold) commitNewPage() else cancelNewPageDrag()
}

private fun MainActivity.commitNewPage() {
    val preview = newPagePreview ?: return
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    preview.animate().setStartDelay(0).setInterpolator(DecelerateInterpolator()).translationX(0f).setDuration(160).start()
    webView.animate().setStartDelay(0).setInterpolator(DecelerateInterpolator()).translationX(-w).setDuration(160)
        .withEndAction {
            val activeFav = state.activeFavorite()
            val originSpaceId = space.id
            val originTabId = space.activeTab()?.id ?: -1L
            val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
            state.activeFavoriteTabId = -1L
            space.tabs += tab
            space.activeTabId = tab.id
            if (activeFav != null) {
                commandBarOriginFavoriteTabId = activeFav.tabId
                commandBarOriginSpaceId = -1L
                commandBarOriginTabId = -1L
            } else {
                commandBarOriginFavoriteTabId = -1L
                commandBarOriginSpaceId = originSpaceId
                commandBarOriginTabId = originTabId
            }
            swipeGuardId = tab.id
            swipeGuardUrl = tab.url
            webView.translationX = 0f
            webView.alpha = 1f
            preview.translationX = 0f
            showTabWebView(tab, quietInitialLoad = true)
            showKeyboard(commandBarInput)
            saveState()
            refreshSidebarDynamic()
            if (newPagePreview === preview) newPagePreview = null
            pageAnimBusy = false
        }
        .start()
}

internal fun MainActivity.cancelNewPageDrag() {
    val preview = newPagePreview ?: run {
        webView.translationX = 0f
        return
    }
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    preview.animate().setStartDelay(0).setInterpolator(DecelerateInterpolator()).translationX(w).setDuration(160).start()
    webView.animate().setStartDelay(0).setInterpolator(DecelerateInterpolator()).translationX(0f).setDuration(160)
        .withEndAction {
            preview.translationX = 0f
            if (preview === commandBarOverlay) {
                hideCommandBar()
            } else {
                root.removeView(preview)
            }
            if (newPagePreview === preview) newPagePreview = null
            pageAnimBusy = false
        }
        .start()
}

/** Pinch or interruption mid-drag: snap back with no tab created. */
internal fun MainActivity.abortNewPageDrag() {
    val preview = newPagePreview ?: return
    preview.animate().cancel()
    webView.animate().cancel()
    webView.translationX = 0f
    preview.translationX = 0f
    if (preview === commandBarOverlay) {
        hideCommandBar()
    } else {
        root.removeView(preview)
    }
    newPagePreview = null
}

/**
 * Entrance for page changes other than the left swipe — a new tab
 * from the float button and tab switches alike: a plain short fade.
 */
internal fun MainActivity.animatePageFade() {
    webView.animate().cancel()
    webView.translationX = 0f
    webView.alpha = 0f
    webView.animate().alpha(1f).setStartDelay(0).setInterpolator(DecelerateInterpolator()).setDuration(200).start()
}

private fun MainActivity.captureWebViewSnapshot(): Bitmap? {
    val w = webView.width
    val h = webView.height
    if (w <= 0 || h <= 0) return null
    return try {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        webView.draw(canvas)
        bmp
    } catch (_: Exception) {
        null
    }
}

private fun MainActivity.animateNavSlide(backward: Boolean, snapshot: Bitmap?) {
    val w = pageWidth().toFloat()
    webView.animate().cancel()
    navSnapshotView?.let { old ->
        old.animate().cancel()
        root.removeView(old)
        navSnapshotView = null
    }
    if (snapshot == null) {
        val dist = w * 0.35f
        webView.translationX = if (backward) -dist else dist
        webView.alpha = 0.55f
        webView.animate().translationX(0f).alpha(1f).setStartDelay(0)
            .setInterpolator(DecelerateInterpolator()).setDuration(220)
            .withEndAction {
                webView.translationX = 0f
                webView.alpha = 1f
            }
            .start()
        return
    }
    val overlay = ImageView(this).apply {
        setImageBitmap(snapshot)
        scaleType = ImageView.ScaleType.FIT_XY
        elevation = if (backward) dpF(6) else 0f
        isClickable = false
    }
    navSnapshotView = overlay
    val webIndex = root.indexOfChild(webContainer).coerceAtLeast(0)
    val insertIndex = if (backward) webIndex + 1 else webIndex
    val snapLp = FrameLayout.LayoutParams(-1, -1).apply {
        leftMargin = if (isTwoPaneActive) sidebarWidth else 0
    }
    root.addView(overlay, insertIndex, snapLp)

    val parallax = w * 0.28f
    val duration = 260L
    val interp = DecelerateInterpolator()

    if (backward) {
        overlay.translationX = 0f
        webView.translationX = -parallax
        webView.alpha = 1f
        overlay.animate().translationX(w).setStartDelay(0).setDuration(duration).setInterpolator(interp).start()
        webView.animate().translationX(0f).setStartDelay(0).setDuration(duration).setInterpolator(interp)
            .withEndAction {
                root.removeView(overlay)
                if (navSnapshotView === overlay) navSnapshotView = null
                snapshot.recycle()
            }
            .start()
    } else {
        overlay.translationX = 0f
        webView.translationX = w
        webView.alpha = 1f
        overlay.animate().translationX(-parallax).setStartDelay(0).setDuration(duration).setInterpolator(interp).start()
        webView.animate().translationX(0f).setStartDelay(0).setDuration(duration).setInterpolator(interp)
            .withEndAction {
                root.removeView(overlay)
                if (navSnapshotView === overlay) navSnapshotView = null
                snapshot.recycle()
            }
            .start()
    }
}

internal fun MainActivity.goBackAnimated() {
    if (!webView.canGoBack()) return
    state.activeDisplayTabId()?.let { id ->
        if (isNavGestureControllerInitialized()) navGestureController.captureCurrentPage(id, webView)
    }
    val snap = captureWebViewSnapshot()
    webView.goBack()
    animateNavSlide(backward = true, snapshot = snap)
}

internal fun MainActivity.goForwardAnimated() {
    if (!webView.canGoForward()) return
    state.activeDisplayTabId()?.let { id ->
        if (isNavGestureControllerInitialized()) navGestureController.captureCurrentPage(id, webView)
    }
    val snap = captureWebViewSnapshot()
    webView.goForward()
    animateNavSlide(backward = false, snapshot = snap)
}
