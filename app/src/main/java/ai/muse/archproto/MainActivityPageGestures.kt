package ai.muse.archproto

import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import kotlin.math.abs

// ---- Page swipe gestures ----------------------------------------------
// Two swipes on the page, judged from raw screen coordinates (the
// WebView itself moves during the left one, which would shift
// view-local coordinates mid-gesture). Touches are only observed,
// never consumed, so page interaction itself is untouched:
// - rightward: summon the sidebar. Fires once past ~80dp, as before.
// - leftward: a new page pushes in, following the finger (v8). The
//   current page slides left with the finger while a preview of
//   the new page enters from the right edge; letting go past the
//   threshold commits — the tab is created only then, and the rest
//   of the slide plays out — while letting go before it cancels
//   and both views slide back. A cancelled swipe leaves no trace.
// Anti-repeat: while a commit/cancel animation runs, further
// swipes are ignored; and the tab a swipe just created refuses to
// spawn another by swipe until it has been navigated somewhere
// (swipeGuardId, lifted in onPageFinished). Repeated left swipes
// therefore cannot pile up blank tabs.
// Both swipes knowingly compete with the page's own horizontal
// scrolling (carousels etc.); that is accepted for this prototype.

internal fun MainActivity.installPageGestures(targetWebView: WebView) {
    var downRawX = 0f
    var downRawY = 0f
    var mode = PageSwipeMode.UNDECIDED
    var fired = false
    var pullArmed = false
    var overscrollStartDy = 0f
    var momentumBusy = false
    val pullTriggerPx = dpF(112)

    fun resistanceDim(): Float =
        targetWebView.height.toFloat().coerceAtLeast(dpF(640))

    fun reboundWebView(durationMs: Long = 540L) {
        if (targetWebView.translationY == 0f) return
        targetWebView.animate().cancel()
        targetWebView.animate()
            .translationY(0f)
            .setStartDelay(0)
            .setDuration(durationMs)
            .setInterpolator(SpringMotion.overscrollSettle)
            .start()
    }

    if (targetWebView is ArchWebView) {
        targetWebView.isManualOverscrollActive = {
            mode == PageSwipeMode.PULL_TO_REFRESH || mode == PageSwipeMode.OVERSCROLL_BOTTOM
        }
        targetWebView.onEdgeOverscroll = { deltaY, atBottom ->
            if (!momentumBusy && !sidebarOpen && !commandBarVisible && abs(targetWebView.translationY) < 1f) {
                momentumBusy = true
                val maxBump = dpF(40)
                val bump = (abs(deltaY) * 0.55f).coerceIn(dpF(8), maxBump) * (if (atBottom) -1f else 1f)
                targetWebView.animate().cancel()
                targetWebView.animate()
                    .translationY(bump)
                    .setStartDelay(0)
                    .setDuration(140)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction {
                        targetWebView.animate()
                            .translationY(0f)
                            .setStartDelay(0)
                            .setDuration(540)
                            .setInterpolator(SpringMotion.overscrollSettle)
                            .withEndAction { momentumBusy = false }
                            .start()
                    }
                    .start()
            }
        }
    }

    targetWebView.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                targetWebView.animate().cancel()
                momentumBusy = false
                downRawX = ev.rawX; downRawY = ev.rawY
                lastTouchRawX = ev.rawX; lastTouchRawY = ev.rawY
                mode = if (pageAnimBusy) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
                fired = false
                pullArmed = false
                overscrollStartDy = 0f
            }
            // A second finger means pinch zoom (or another
            // multi-touch page gesture), not a swipe: abort any
            // tracking and stay dead until every finger lifts and
            // a fresh ACTION_DOWN arrives.
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode == PageSwipeMode.NEW_PAGE_DRAG) abortNewPageDrag()
                if (mode == PageSwipeMode.PULL_TO_REFRESH) {
                    hidePullRefreshIndicator(triggerReload = false)
                    reboundWebView()
                } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM) {
                    reboundWebView()
                }
                pullArmed = false
                mode = PageSwipeMode.IGNORED
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode != PageSwipeMode.IGNORED && !sidebarOpen && !commandBarVisible) {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (mode == PageSwipeMode.UNDECIDED) {
                        if (abs(dx) > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                            abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                        ) {
                            when {
                                dx > 0 -> mode = PageSwipeMode.OPEN_SIDEBAR
                                // The swipe-created tab itself does
                                // not chain-spawn further tabs.
                                space.activeTab()?.id == swipeGuardId -> mode = PageSwipeMode.IGNORED
                                else -> {
                                    mode = PageSwipeMode.NEW_PAGE_DRAG
                                    beginNewPageDrag()
                                }
                            }
                        } else if (dy > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                            dy > abs(dx) * 1.45f &&
                            targetWebView.scrollY == 0 &&
                            !targetWebView.canScrollVertically(-1)
                        ) {
                            mode = PageSwipeMode.PULL_TO_REFRESH
                            overscrollStartDy = dpF(GestureThresholds.SWIPE_SLOP_DP)
                        } else if (dy < -dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                            abs(dy) > abs(dx) * 1.45f &&
                            !targetWebView.canScrollVertically(1)
                        ) {
                            mode = PageSwipeMode.OVERSCROLL_BOTTOM
                            overscrollStartDy = -dpF(GestureThresholds.SWIPE_SLOP_DP)
                        } else if (abs(dy) > dpF(GestureThresholds.SWIPE_SLOP_DP)) {
                            mode = PageSwipeMode.IGNORED // vertical: the page's own scroll
                        }
                    }
                    when (mode) {
                        PageSwipeMode.OPEN_SIDEBAR -> if (!fired && dx > dpF(GestureThresholds.PAGE_SIDEBAR_TRIGGER_DP)) {
                            fired = true
                            openSidebar()
                        }
                        PageSwipeMode.NEW_PAGE_DRAG -> applyNewPageDrag(dx)
                        PageSwipeMode.PULL_TO_REFRESH -> {
                            val pullRaw = dy - overscrollStartDy
                            if (targetWebView.scrollY > 0 || pullRaw <= 0f) {
                                pullArmed = false
                                targetWebView.translationY = 0f
                                resetPullRefreshIndicatorImmediate()
                                if (targetWebView.scrollY > 0) mode = PageSwipeMode.IGNORED
                            } else {
                                val visualY = SpringMotion.rubberBand(pullRaw, resistanceDim(), 0.55f)
                                val progress = (pullRaw / pullTriggerPx).coerceIn(0f, 1f)
                                val armedNow = pullRaw >= pullTriggerPx
                                if (armedNow && !pullArmed) {
                                    hapticTick(targetWebView)
                                    pulsePullRefreshArmed()
                                }
                                pullArmed = armedNow
                                targetWebView.animate().cancel()
                                targetWebView.translationY = visualY
                                updatePullRefreshIndicator(
                                    pullPx = visualY,
                                    progress = progress,
                                    armed = armedNow
                                )
                            }
                        }
                        PageSwipeMode.OVERSCROLL_BOTTOM -> {
                            val pullRaw = dy - overscrollStartDy
                            if (pullRaw >= 0f || targetWebView.canScrollVertically(1)) {
                                targetWebView.translationY = 0f
                                if (pullRaw >= 0f) mode = PageSwipeMode.IGNORED
                            } else {
                                val visualY = SpringMotion.rubberBand(pullRaw, resistanceDim(), 0.55f)
                                targetWebView.animate().cancel()
                                targetWebView.translationY = visualY
                            }
                        }
                        PageSwipeMode.UNDECIDED, PageSwipeMode.IGNORED -> Unit
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == PageSwipeMode.NEW_PAGE_DRAG) {
                    if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        finishNewPageDrag(ev.rawX - downRawX)
                    } else {
                        cancelNewPageDrag()
                    }
                } else if (mode == PageSwipeMode.PULL_TO_REFRESH) {
                    val shouldReload = ev.actionMasked == MotionEvent.ACTION_UP && pullArmed
                    hidePullRefreshIndicator(triggerReload = shouldReload)
                    if (shouldReload) {
                        val gen = pullRefreshGeneration
                        targetWebView.animate().cancel()
                        targetWebView.animate()
                            .translationY(dpF(56))
                            .setStartDelay(0)
                            .setDuration(180)
                            .setInterpolator(android.view.animation.DecelerateInterpolator())
                            .withEndAction {
                                if (gen != pullRefreshGeneration) return@withEndAction
                                targetWebView.animate()
                                    .translationY(0f)
                                    .setStartDelay(520)
                                    .setDuration(540)
                                    .setInterpolator(SpringMotion.overscrollSettle)
                                    .start()
                            }
                            .start()
                        targetWebView.reload()
                    } else {
                        reboundWebView(durationMs = 540L)
                    }
                } else if (mode == PageSwipeMode.OVERSCROLL_BOTTOM) {
                    reboundWebView(durationMs = 540L)
                } else if (targetWebView.translationY != 0f && mode != PageSwipeMode.NEW_PAGE_DRAG) {
                    reboundWebView(durationMs = 460L)
                }
                pullArmed = false
                overscrollStartDy = 0f
                mode = PageSwipeMode.UNDECIDED
            }
        }
        false
    }
}

private var pullRefreshGeneration = 0

internal fun MainActivity.resetPullRefreshIndicatorImmediate() {
    if (!isPullRefreshInitialized()) return
    pullRefreshGeneration++
    pullRefreshBadge.animate().cancel()
    pullRefreshIcon.animate().cancel()
    (pullRefreshIcon as? IOSRefreshSpinnerView)?.reset()
    pullRefreshBadge.visibility = View.GONE
    pullRefreshBadge.alpha = 0f
    pullRefreshBadge.translationY = -dpF(36)
    pullRefreshBadge.scaleX = 0.72f
    pullRefreshBadge.scaleY = 0.72f
}

internal fun MainActivity.pulsePullRefreshArmed() {
    if (!isPullRefreshInitialized()) return
    pullRefreshBadge.animate().cancel()
    pullRefreshBadge.animate()
        .scaleX(1.16f)
        .scaleY(1.16f)
        .setStartDelay(0)
        .setDuration(110)
        .setInterpolator(android.view.animation.DecelerateInterpolator())
        .withEndAction {
            pullRefreshBadge.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setStartDelay(0)
                .setDuration(200)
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
    pullRefreshIcon.animate().cancel()
    val spinner = pullRefreshIcon as? IOSRefreshSpinnerView
    spinner?.updateColors(muted, p.accentColor)
    spinner?.setSpinning(false)
    spinner?.setProgress(progress, armed)
    if (pullRefreshBadge.visibility != View.VISIBLE) {
        pullRefreshBadge.visibility = View.VISIBLE
        pullRefreshBadge.bringToFront()
    }
    // Keep the badge centered inside the rubber-band gap directly below the top inset.
    pullRefreshBadge.translationY = (pullPx * 0.5f - dpF(20)).coerceAtLeast(-dpF(30))
    pullRefreshBadge.alpha = (progress * 1.4f).coerceIn(0.18f, 1f)
    if (!armed) {
        val scale = 0.72f + 0.28f * progress.coerceIn(0f, 1f)
        pullRefreshBadge.scaleX = scale
        pullRefreshBadge.scaleY = scale
    }
    pullRefreshBadge.background = if (armed) {
        rounded(p.tileSelectedBg, 20, ThemePaletteFactory.withAlpha(p.accentColor, 0xCC), 1)
    } else {
        rounded(p.tileSelectedBg, 20, ThemePaletteFactory.withAlpha(p.accentColor, 0x48), 1)
    }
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
    if (triggerReload) {
        spinner?.setSpinning(true)
        pullRefreshBadge.animate()
            .translationY(dpF(8))
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(0)
            .setDuration(180)
            .setInterpolator(SpringMotion.overscrollSettle)
            .withEndAction {
                if (gen != pullRefreshGeneration) return@withEndAction
                pullRefreshBadge.animate()
                    .translationY(-dpF(38))
                    .alpha(0f)
                    .scaleX(0.65f)
                    .scaleY(0.65f)
                    .setStartDelay(520)
                    .setDuration(260)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction {
                        if (gen != pullRefreshGeneration) return@withEndAction
                        spinner?.reset()
                        pullRefreshBadge.visibility = View.GONE
                        pullRefreshBadge.translationY = 0f
                        pullRefreshBadge.scaleX = 1f
                        pullRefreshBadge.scaleY = 1f
                    }
                    .start()
            }
            .start()
    } else {
        spinner?.setSpinning(false)
        pullRefreshBadge.animate()
            .translationY(-dpF(38))
            .alpha(0f)
            .scaleX(0.65f)
            .scaleY(0.65f)
            .setStartDelay(0)
            .setDuration(260)
            .setInterpolator(SpringMotion.overscrollSettle)
            .withEndAction {
                if (gen != pullRefreshGeneration) return@withEndAction
                spinner?.reset()
                pullRefreshBadge.visibility = View.GONE
                pullRefreshBadge.translationY = 0f
                pullRefreshBadge.scaleX = 1f
                pullRefreshBadge.scaleY = 1f
            }
            .start()
    }
}

internal fun MainActivity.pageWidth(): Int =
    if (webView.width > 0) webView.width else resources.displayMetrics.widthPixels

private fun MainActivity.beginNewPageDrag() {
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

private fun MainActivity.applyNewPageDrag(dx: Float) {
    val preview = newPagePreview ?: return
    val w = pageWidth().toFloat()
    val m = (-dx).coerceIn(0f, w)
    webView.translationX = -m
    preview.translationX = w - m
}

private fun MainActivity.finishNewPageDrag(dx: Float) {
    val threshold = minOf(pageWidth() * 0.35f, dpF(260))
    if (-dx >= threshold) commitNewPage() else cancelNewPageDrag()
}

private fun MainActivity.commitNewPage() {
    val preview = newPagePreview ?: return
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    preview.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(0f).setDuration(160).start()
    webView.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(-w).setDuration(160)
        .withEndAction {
            // Swap under the already-visible command bar: create the tab
            // for real only now, point the active state at it, and focus
            // the input without rebuilding a different screen.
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

private fun MainActivity.cancelNewPageDrag() {
    val preview = newPagePreview ?: run {
        webView.translationX = 0f
        return
    }
    pageAnimBusy = true
    val w = pageWidth().toFloat()
    preview.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(w).setDuration(160).start()
    webView.animate().setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).translationX(0f).setDuration(160)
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
private fun MainActivity.abortNewPageDrag() {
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

// ---- Tab operations -----------------------------------------------------------
/**
 * Entrance for page changes other than the left swipe — a new tab
 * from the float button and tab switches alike: a plain short
 * fade, no sideways motion. Only the swipe path slides (via the
 * finger-tracked preview in the page gestures), because only
 * there does the finger's movement give the motion a meaning.
 */
internal fun MainActivity.animatePageFade() {
    webView.animate().cancel()
    webView.translationX = 0f
    webView.alpha = 0f
    webView.animate().alpha(1f).setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).setDuration(200).start()
}

/**
 * Safari-style back / forward transition: captures the outgoing
 * page into a temporary ImageView snapshot so the two layers
 * slide independently with a parallax reveal and soft edge shadow
 * instead of translating a single fading WebView.
 * - back: the snapshot slides out to the right while the WebView
 *   (destination) slides in from slightly left (-28%) underneath.
 * - forward: the snapshot slides slightly left (-28%) underneath
 *   while the WebView (destination) slides in from the right.
 */

private fun MainActivity.captureWebViewSnapshot(): android.graphics.Bitmap? {
    val w = webView.width
    val h = webView.height
    if (w <= 0 || h <= 0) return null
    return try {
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        webView.draw(canvas)
        bmp
    } catch (_: Exception) {
        null
    }
}

private fun MainActivity.animateNavSlide(backward: Boolean, snapshot: android.graphics.Bitmap?) {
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
        webView.animate().translationX(0f).alpha(1f).setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator()).setDuration(220)
            .withEndAction {
                webView.translationX = 0f
                webView.alpha = 1f
            }
            .start()
        return
    }
    val overlay = android.widget.ImageView(this).apply {
        setImageBitmap(snapshot)
        scaleType = android.widget.ImageView.ScaleType.FIT_XY
        elevation = if (backward) dpF(6) else 0f
        isClickable = false
    }
    navSnapshotView = overlay
    val webIndex = root.indexOfChild(webContainer).coerceAtLeast(0)
    // Back: snapshot ABOVE webContainer so outgoing page slides off to reveal destination.
    // Forward: snapshot BELOW webContainer so incoming page slides over the outgoing page.
    val insertIndex = if (backward) webIndex + 1 else webIndex
    val snapLp = FrameLayout.LayoutParams(-1, -1).apply {
        leftMargin = if (isTwoPaneActive) sidebarWidth else 0
    }
    root.addView(overlay, insertIndex, snapLp)

    val parallax = w * 0.28f
    val duration = 260L
    val interp = android.view.animation.DecelerateInterpolator()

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
    val snap = captureWebViewSnapshot()
    webView.goBack()
    animateNavSlide(backward = true, snapshot = snap)
}

internal fun MainActivity.goForwardAnimated() {
    if (!webView.canGoForward()) return
    val snap = captureWebViewSnapshot()
    webView.goForward()
    animateNavSlide(backward = false, snapshot = snap)
}
