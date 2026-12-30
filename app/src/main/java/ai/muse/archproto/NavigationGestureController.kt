package ai.muse.archproto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal enum class NavGestureDirection {
    BACKWARD,
    FORWARD
}

/**
 * Pure-Kotlin decision logic for edge swipe navigation direction (#38).
 * Extracted for JVM unit testing.
 */
internal object NavGestureDecision {
    fun resolveDirection(
        isRightEdge: Boolean,
        rightEdgeForwardEnabled: Boolean,
        canGoBack: Boolean,
        canGoForward: Boolean,
        hasBlockingOverlay: Boolean
    ): NavGestureDirection? {
        if (hasBlockingOverlay) return null
        if (isRightEdge && rightEdgeForwardEnabled && canGoForward) {
            return NavGestureDirection.FORWARD
        }
        return if (canGoBack) NavGestureDirection.BACKWARD else null
    }
}

/**
 * Owns per-history-index scaled page snapshots and finger-tracking peek
 * transitions for Android 14+ predictive back / right-edge forward gestures (#38).
 */
internal class NavigationGestureController(
    private val activity: MainActivity,
    private val webContainer: FrameLayout
) {
    private val maxSnapshots = 16
    private val snapshots = LinkedHashMap<Pair<Long, Int>, Bitmap>(16, 0.75f, true)

    private var activeDirection: NavGestureDirection? = null
    private var activePreviewLayer: FrameLayout? = null
    private var activeScrimView: View? = null
    private var activePreviewBitmap: Bitmap? = null
    private var pendingFadeRunnable: Runnable? = null

    val isPeeking: Boolean
        get() = activeDirection != null

    /** Captures a 0.5x RGB_565 snapshot for `(tabId, currentHistoryIndex)`. */
    fun captureCurrentPage(tabId: Long, wv: WebView) {
        if (isPeeking || activePreviewLayer != null) return
        if (activity.isInPictureInPictureMode) return
        if (!wv.isAttachedToWindow || wv.windowVisibility != View.VISIBLE) return
        if ((wv as? ArchWebView)?.isRestoringAfterPip == true) return
        val w = wv.width
        val h = wv.height
        if (w <= 0 || h <= 0 || wv.visibility != View.VISIBLE) return
        val url = wv.url
        if (url.isNullOrBlank() || isNewTabUrl(url) || url.startsWith("about:")) return
        val historyIdx = try {
            wv.copyBackForwardList().currentIndex
        } catch (_: Exception) {
            -1
        }
        if (historyIdx < 0) return

        val sw = (w / 2).coerceAtLeast(1)
        val sh = (h / 2).coerceAtLeast(1)
        val bmp = try {
            Bitmap.createBitmap(sw, sh, Bitmap.Config.RGB_565).also { target ->
                val canvas = Canvas(target)
                canvas.scale(sw.toFloat() / w.toFloat(), sh.toFloat() / h.toFloat())
                wv.draw(canvas)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } ?: return

        val key = tabId to historyIdx
        val prev = snapshots.put(key, bmp)
        if (prev != null && prev !== bmp && prev !== activePreviewBitmap && !prev.isRecycled) {
            prev.recycle()
        }
        trimCache()
    }

    private fun trimCache() {
        while (snapshots.size > maxSnapshots) {
            val oldest = snapshots.entries.firstOrNull { it.value !== activePreviewBitmap } ?: break
            snapshots.remove(oldest.key)
            if (!oldest.value.isRecycled) oldest.value.recycle()
        }
    }

    fun clearTab(tabId: Long) {
        val it = snapshots.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.key.first == tabId) {
                if (entry.value !== activePreviewBitmap && !entry.value.isRecycled) {
                    entry.value.recycle()
                }
                it.remove()
            }
        }
    }

    fun clearAll() {
        cleanupImmediate()
        for (bmp in snapshots.values) {
            if (!bmp.isRecycled) bmp.recycle()
        }
        snapshots.clear()
    }

    fun beginPeek(direction: NavGestureDirection): Boolean {
        if (!activity.isWebViewInitialized() || activity.commandBarVisible) return false
        val wv = activity.webView
        val tabId = activity.state.activeDisplayTabId() ?: return false
        val history = try {
            wv.copyBackForwardList()
        } catch (_: Exception) {
            return false
        }
        val curIdx = history.currentIndex
        val targetIdx = if (direction == NavGestureDirection.BACKWARD) curIdx - 1 else curIdx + 1
        if (targetIdx !in 0 until history.size) return false

        cleanupImmediate()
        // Snapshot the current page before moving so reversing direction right after can peek it.
        captureCurrentPage(tabId, wv)

        val cachedBmp = snapshots[tabId to targetIdx]?.takeIf { !it.isRecycled }
        val targetItem = history.getItemAtIndex(targetIdx)
        val w = activity.pageWidth().toFloat().coerceAtLeast(1f)

        val preview = buildPreviewLayer(
            direction = direction,
            snapshot = cachedBmp,
            title = targetItem?.title.orEmpty(),
            url = targetItem?.url.orEmpty()
        )
        val scrim = View(activity).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = false
            isFocusable = false
        }

        val wvIdx = webContainer.indexOfChild(wv).coerceAtLeast(0)
        val lp = FrameLayout.LayoutParams(-1, -1)
        wv.animate().cancel()

        if (direction == NavGestureDirection.BACKWARD) {
            preview.addView(scrim, FrameLayout.LayoutParams(-1, -1))
            preview.translationX = -w * PARALLAX_FRACTION
            scrim.alpha = MAX_SCRIM_ALPHA
            webContainer.addView(preview, wvIdx, lp)
            wv.elevation = activity.dpF(8)
            wv.translationX = 0f
        } else {
            scrim.alpha = 0f
            webContainer.addView(scrim, wvIdx + 1, lp)
            preview.elevation = activity.dpF(8)
            preview.translationX = w
            webContainer.addView(preview, wvIdx + 2, lp)
            wv.elevation = 0f
            wv.translationX = 0f
        }

        activeDirection = direction
        activePreviewLayer = preview
        activeScrimView = scrim
        activePreviewBitmap = cachedBmp
        return true
    }

    fun updatePeek(rawProgress: Float) {
        val dir = activeDirection ?: return
        val preview = activePreviewLayer ?: return
        val scrim = activeScrimView
        val wv = if (activity.isWebViewInitialized()) activity.webView else return
        val w = activity.pageWidth().toFloat().coerceAtLeast(1f)
        // Map system progress directly so dragging exposes the adjacent page proportionally.
        val p = rawProgress.coerceIn(0f, 1f)

        if (dir == NavGestureDirection.BACKWARD) {
            wv.translationX = p * w
            preview.translationX = -w * PARALLAX_FRACTION * (1f - p)
            scrim?.alpha = MAX_SCRIM_ALPHA * (1f - p)
        } else {
            preview.translationX = w * (1f - p)
            wv.translationX = -w * PARALLAX_FRACTION * p
            scrim?.alpha = MAX_SCRIM_ALPHA * p
        }
    }

    fun cancelPeek() {
        val dir = activeDirection ?: return
        val preview = activePreviewLayer
        val scrim = activeScrimView
        val wv = if (activity.isWebViewInitialized()) activity.webView else null
        val w = activity.pageWidth().toFloat().coerceAtLeast(1f)
        activeDirection = null

        val interp = DecelerateInterpolator()
        val duration = 180L
        if (dir == NavGestureDirection.BACKWARD) {
            preview?.animate()?.translationX(-w * PARALLAX_FRACTION)?.setDuration(duration)?.setInterpolator(interp)?.start()
            scrim?.animate()?.alpha(MAX_SCRIM_ALPHA)?.setDuration(duration)?.start()
            if (wv != null) {
                wv.animate().translationX(0f).setDuration(duration).setInterpolator(interp)
                    .withEndAction { cleanupImmediate() }
                    .start()
            } else {
                cleanupImmediate()
            }
        } else {
            wv?.animate()?.translationX(0f)?.setDuration(duration)?.setInterpolator(interp)?.start()
            scrim?.animate()?.alpha(0f)?.setDuration(duration)?.start()
            if (preview != null) {
                preview.animate().translationX(w).setDuration(duration).setInterpolator(interp)
                    .withEndAction { cleanupImmediate() }
                    .start()
            } else {
                cleanupImmediate()
            }
        }
    }

    fun commitPeek() {
        val dir = activeDirection ?: return
        val preview = activePreviewLayer
        val scrim = activeScrimView
        val wv = if (activity.isWebViewInitialized()) activity.webView else null
        val w = activity.pageWidth().toFloat().coerceAtLeast(1f)
        activeDirection = null

        if (wv == null || preview == null) {
            cleanupImmediate()
            if (wv != null) {
                if (dir == NavGestureDirection.BACKWARD) wv.goBack() else wv.goForward()
            }
            return
        }

        val interp = DecelerateInterpolator()
        val duration = 165L

        if (dir == NavGestureDirection.BACKWARD) {
            scrim?.animate()?.alpha(0f)?.setDuration(duration)?.start()
            preview.animate().translationX(0f).setDuration(duration).setInterpolator(interp).start()
            wv.animate().translationX(w).setDuration(duration).setInterpolator(interp)
                .withEndAction {
                    // Keep the revealed preview on top momentarily while WebView switches pages to prevent flicker.
                    preview.bringToFront()
                    preview.translationX = 0f
                    scrim?.alpha = 0f
                    wv.elevation = 0f
                    wv.translationX = 0f
                    if (wv.canGoBack()) wv.goBack()
                    schedulePreviewFadeOut(preview)
                }
                .start()
        } else {
            scrim?.animate()?.alpha(MAX_SCRIM_ALPHA)?.setDuration(duration)?.start()
            wv.animate().translationX(-w * PARALLAX_FRACTION).setDuration(duration).setInterpolator(interp).start()
            preview.animate().translationX(0f).setDuration(duration).setInterpolator(interp)
                .withEndAction {
                    scrim?.let { webContainer.removeView(it) }
                    activeScrimView = null
                    wv.translationX = 0f
                    if (wv.canGoForward()) wv.goForward()
                    schedulePreviewFadeOut(preview)
                }
                .start()
        }
    }

    private fun schedulePreviewFadeOut(preview: FrameLayout) {
        pendingFadeRunnable?.let { webContainer.removeCallbacks(it) }
        val r = Runnable {
            pendingFadeRunnable = null
            if (activePreviewLayer !== preview) return@Runnable
            preview.animate().alpha(0f).setDuration(120L)
                .withEndAction {
                    if (activePreviewLayer === preview) cleanupImmediate()
                }
                .start()
        }
        pendingFadeRunnable = r
        webContainer.postDelayed(r, 150L)
    }

    fun cleanupImmediate() {
        pendingFadeRunnable?.let { webContainer.removeCallbacks(it) }
        pendingFadeRunnable = null
        activeDirection = null
        activePreviewLayer?.let { layer ->
            layer.animate().cancel()
            webContainer.removeView(layer)
        }
        activeScrimView?.let { s ->
            s.animate().cancel()
            if (s.parent === webContainer) webContainer.removeView(s)
        }
        activePreviewLayer = null
        activeScrimView = null
        activePreviewBitmap = null
        if (activity.isWebViewInitialized()) {
            activity.webView.animate().cancel()
            activity.webView.elevation = 0f
            activity.webView.translationX = 0f
        }
    }

    private fun buildPreviewLayer(
        direction: NavGestureDirection,
        snapshot: Bitmap?,
        title: String,
        url: String
    ): FrameLayout {
        val palette = activity.themePalette
        val layer = FrameLayout(activity).apply {
            setBackgroundColor(palette.sidebarBottom)
            isClickable = false
            isFocusable = false
        }
        if (snapshot != null && !snapshot.isRecycled) {
            layer.addView(ImageView(activity).apply {
                setImageBitmap(snapshot)
                scaleType = ImageView.ScaleType.FIT_XY
            }, FrameLayout.LayoutParams(-1, -1))
            return layer
        }
        // Fallback preview card when no bitmap snapshot exists yet (e.g. cold-restored tab).
        val host = Uri.parse(url).host?.removePrefix("www.") ?: url
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(activity.dp(28), activity.dp(24), activity.dp(28), activity.dp(24))
        }
        val dirBadge = TextView(activity).apply {
            text = if (direction == NavGestureDirection.BACKWARD) "‹ 前のページ" else "次のページ ›"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentColor)
            background = activity.rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x28), 10)
            setPadding(activity.dp(12), activity.dp(5), activity.dp(12), activity.dp(5))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = activity.dp(16) }
        }
        card.addView(dirBadge)
        val badge = FaviconBadgeView(activity, sizeDp = 40, outerCornerDp = 11, innerCornerDp = 8).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(40), activity.dp(40)).apply {
                bottomMargin = activity.dp(12)
            }
            bind(url, if (activity.isFaviconCacheInitialized()) activity.faviconCache else null)
        }
        card.addView(badge)
        card.addView(TextView(activity).apply {
            text = title.ifBlank { host.ifBlank { "ページ" } }
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (host.isNotBlank()) {
            card.addView(TextView(activity).apply {
                text = host
                textSize = 13f
                setTextColor(activity.muted)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, activity.dp(6), 0, 0)
            })
        }
        layer.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        return layer
    }

    companion object {
        private const val PARALLAX_FRACTION = 0.28f
        private const val MAX_SCRIM_ALPHA = 0.30f
    }
}
