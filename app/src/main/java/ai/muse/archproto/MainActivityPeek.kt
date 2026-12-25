package ai.muse.archproto

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayInputStream
import kotlin.math.abs

/**
 * iOS Safari-style Link Preview (Peek):
 * - Blurs the page behind (real-time RenderEffect on API 31+, deep tinted scrim on older APIs).
 * - Pops a floating rounded preview card with a damped spring from the touch point.
 * - Shows a compact floating action menu right underneath (Open in Tab, Background, Copy, Share, Save Image).
 * - Dragging downward stretches with rubber-band physics and dismisses with spring shrink.
 * - Dragging upward or tapping the header/action promotes the preview directly into a full tab with zoom-expand.
 * - Always stops, pauses, and destroys its ephemeral WebView on dismissal.
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun MainActivity.showPeekSheet(
    initialUrl: String,
    originRawX: Float = lastTouchRawX,
    originRawY: Float = lastTouchRawY,
    imageUrl: String? = null
) {
    dismissActiveSheet()
    activeSheetIsCentered = true

    val palette = themePalette
    val density = resources.displayMetrics.density
    val screenW = resources.displayMetrics.widthPixels
    val screenH = resources.displayMetrics.heightPixels
    val touchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()

    var currentUrl = initialUrl
    var currentTitle = Uri.parse(initialUrl).host?.takeIf { it.isNotBlank() } ?: initialUrl
    var peekWebView: WebView? = null
    var destroyed = false
    var closing = false
    var blurAnimator: ValueAnimator? = null

    fun applyBackgroundBlur(radiusPx: Float) {
        if (Build.VERSION.SDK_INT >= 31 && isWebContainerInitialized()) {
            webContainer.setRenderEffect(
                if (radiusPx > 0.5f) {
                    RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                } else {
                    null
                }
            )
        }
    }

    fun clearBackgroundBlur() {
        blurAnimator?.cancel()
        blurAnimator = null
        if (Build.VERSION.SDK_INT >= 31 && isWebContainerInitialized()) {
            webContainer.setRenderEffect(null)
        }
    }

    fun destroyPeekWebView() {
        if (destroyed) return
        destroyed = true
        clearBackgroundBlur()
        val wv = peekWebView ?: return
        peekWebView = null
        try {
            (wv.parent as? FrameLayout)?.removeView(wv)
            wv.stopLoading()
            wv.onPause()
            wv.destroy()
        } catch (_: Exception) {
        }
    }

    val overlay = FrameLayout(this).apply {
        tag = PEEK_SHEET_TAG
        setBackgroundColor(Color.argb(if (Build.VERSION.SDK_INT >= 31) 0x7A else 0xC4, 8, 9, 22))
        elevation = dpF(28)
        alpha = 0f
        setPadding(dp(16), lastTopInset + dp(16), dp(16), maxOf(lastBottomInset, lastImeInset) + dp(16))
    }

    val stack = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false
    }

    val cardRadius = dpF(24)
    val cardHeight = (screenH * 0.60f).toInt().coerceIn(dp(300), dp(620))

    lateinit var card: FrameLayout
    lateinit var actionMenu: LinearLayout

    fun animateBlur(from: Float, to: Float, durationMs: Long) {
        if (Build.VERSION.SDK_INT < 31) return
        blurAnimator?.cancel()
        blurAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyBackgroundBlur(it.animatedValue as Float) }
            start()
        }
    }

    fun closeWithAnimation(promote: Boolean = false) {
        if (closing) return
        closing = true
        val targetUrl = peekWebView?.url?.takeIf { it.startsWith("http") } ?: currentUrl
        val targetTitle = peekWebView?.title?.takeIf { it.isNotBlank() } ?: currentTitle
        if (activeSheetOverlay === overlay) {
            activeSheetOverlay = null
            activeSheetCard = null
            activeSheetIsCentered = false
        }
        overlay.animate().cancel()
        card.animate().cancel()
        actionMenu.animate().cancel()
        animateBlur(24f, 0f, 180L)
        if (promote) {
            actionMenu.animate().alpha(0f).translationY(dpF(18)).setDuration(120).start()
            card.animate()
                .scaleX(1.09f)
                .scaleY(1.16f)
                .translationY(-dpF(12))
                .alpha(0f)
                .setDuration(200)
                .setInterpolator(DecelerateInterpolator())
                .start()
            overlay.animate()
                .alpha(0f)
                .setDuration(210)
                .withEndAction {
                    destroyPeekWebView()
                    root.removeView(overlay)
                    addTabWithUrl(targetUrl, targetTitle)
                }
                .start()
        } else {
            actionMenu.animate().alpha(0f).translationY(dpF(20)).setDuration(140).start()
            card.animate()
                .scaleX(0.80f)
                .scaleY(0.80f)
                .translationY(card.translationY + dpF(40))
                .alpha(0f)
                .setDuration(190)
                .setInterpolator(DecelerateInterpolator())
                .start()
            overlay.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction {
                    destroyPeekWebView()
                    root.removeView(overlay)
                }
                .start()
        }
    }

    overlay.setOnClickListener { closeWithAnimation(promote = false) }

    // Rubber-band vertical drag wrapper for iOS Peek feel (down = dismiss, up = promote to tab)
    val cardGestureWrap = object : FrameLayout(this) {
        private var velocityTracker: VelocityTracker? = null
        private var downRawX = 0f
        private var downRawY = 0f
        private var dragging = false
        private var rawDragY = 0f

        private fun canDrag(dy: Float): Boolean {
            val wv = peekWebView ?: return true
            return if (dy > 0f) {
                wv.scrollY <= 0 && !wv.canScrollVertically(-1)
            } else {
                !wv.canScrollVertically(1)
            }
        }

        private fun track(ev: MotionEvent) {
            if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
            val c = MotionEvent.obtain(ev)
            c.setLocation(ev.rawX, ev.rawY)
            velocityTracker?.addMovement(c)
            c.recycle()
        }

        private fun clearTrack() {
            velocityTracker?.recycle()
            velocityTracker = null
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (closing) return true
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    rawDragY = 0f
                    dragging = false
                    clearTrack()
                    track(ev)
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    track(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.35f && canDrag(dy)) {
                        dragging = true
                        downRawY = ev.rawY
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    clearTrack()
                    dragging = false
                    return false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (closing) return true
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    track(ev)
                    rawDragY = ev.rawY - downRawY
                    val visualY = SpringMotion.rubberBand(rawDragY, screenH * 0.42f, 0.58f)
                    val frac = (abs(rawDragY) / (260f * density)).coerceIn(0f, 1f)
                    translationY = visualY
                    if (rawDragY >= 0f) {
                        val s = 1f - 0.12f * frac
                        scaleX = s
                        scaleY = s
                        actionMenu.alpha = (1f - frac * 1.25f).coerceIn(0f, 1f)
                    } else {
                        val s = 1f + 0.05f * frac
                        scaleX = s
                        scaleY = s
                        actionMenu.alpha = (1f - frac * 1.25f).coerceIn(0f, 1f)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    track(ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    val releasedDown = rawDragY > 100f * density || (vy > 750f * density && rawDragY > 24f * density)
                    val releasedUp = rawDragY < -105f * density || (vy < -800f * density && rawDragY < -24f * density)
                    clearTrack()
                    dragging = false
                    when {
                        ev.actionMasked == MotionEvent.ACTION_UP && releasedDown -> {
                            hapticTick(this)
                            closeWithAnimation(promote = false)
                        }
                        ev.actionMasked == MotionEvent.ACTION_UP && releasedUp -> {
                            hapticTick(this)
                            closeWithAnimation(promote = true)
                        }
                        else -> {
                            animate()
                                .translationY(0f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(420)
                                .setInterpolator(SpringMotion.bounceBack)
                                .start()
                            actionMenu.animate().alpha(1f).setDuration(200).start()
                        }
                    }
                    return true
                }
            }
            return true
        }
    }.apply {
        clipChildren = true
        clipToPadding = false
        elevation = dpF(20)
        background = GradientDrawable().apply {
            setColor(palette.sheetBg)
            cornerRadius = cardRadius
            setStroke(dp(1), palette.sheetBorder)
        }
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, cardRadius)
            }
        }
        clipToOutline = true
    }
    card = cardGestureWrap

    val cardContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    // Header: compact iOS-style preview bar; tapping expands into a real tab.
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(palette.sheetBg)
        setPadding(dp(16), dp(11), dp(12), dp(10))
        setOnClickListener {
            hapticTick(this)
            closeWithAnimation(promote = true)
        }
    }
    val titleCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
    }
    val titleView = TextView(this).apply {
        text = currentTitle
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val hostRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    if (initialUrl.startsWith("https://")) {
        hostRow.addView(LockIconView(this, muted), LinearLayout.LayoutParams(dp(11), dp(11)).apply {
            rightMargin = dp(4)
        })
    }
    val hostView = TextView(this).apply {
        text = Uri.parse(initialUrl).host?.removePrefix("www.") ?: initialUrl
        textSize = 11.5f
        setTextColor(muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    hostRow.addView(hostView)
    titleCol.addView(titleView)
    titleCol.addView(hostRow)
    header.addView(titleCol)
    header.addView(TextView(this).apply {
        text = "↗"
        contentDescription = "タブで開く"
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(palette.accentColor)
        gravity = Gravity.CENTER
        background = rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x26), 12)
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
    })
    cardContent.addView(header)

    val progressBar = View(this).apply {
        setBackgroundColor(palette.accentColor)
        pivotX = 0f
        scaleX = 0.08f
        alpha = 1f
    }
    cardContent.addView(progressBar, LinearLayout.LayoutParams(-1, dp(2)))

    val webBg = if (state.darkMode) Color.rgb(0x14, 0x16, 0x24) else Color.rgb(0xF8, 0xF9, 0xFC)
    val webWrap = FrameLayout(this).apply {
        setBackgroundColor(webBg)
    }
    val wv = WebView(this).apply {
        setBackgroundColor(webBg)
        overScrollMode = View.OVER_SCROLL_NEVER
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.textZoom = state.effectiveTextZoomForUrl(initialUrl)
        if (state.isDesktopModeForUrl(initialUrl)) {
            settings.userAgentString = DESKTOP_USER_AGENT
        }
        if (Build.VERSION.SDK_INT >= 33) {
            settings.isAlgorithmicDarkeningAllowed = state.darkMode
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean = handleExternalScheme(request.url.toString())

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                if (state.isAdBlockEnabledForUrl(currentUrl) && !request.isForMainFrame) {
                    val uri = request.url
                    if (AdBlocker.shouldBlockRequest(uri.toString(), uri.host, uri.path)) {
                        return WebResourceResponse(
                            "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                        )
                    }
                }
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (destroyed) return
                currentUrl = url
                hostView.text = Uri.parse(url).host?.removePrefix("www.") ?: url
                view.title?.takeIf { it.isNotBlank() }?.let {
                    currentTitle = it
                    titleView.text = it
                }
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (destroyed) return
                val p = newProgress.coerceIn(0, 100)
                progressBar.animate().cancel()
                if (p < 100) {
                    progressBar.alpha = 1f
                    progressBar.animate().scaleX((p / 100f).coerceAtLeast(0.08f)).setDuration(100).start()
                } else {
                    progressBar.animate().scaleX(1f).setDuration(80).withEndAction {
                        progressBar.animate().alpha(0f).setDuration(180).start()
                    }.start()
                }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (destroyed || title.isNullOrBlank()) return
                currentTitle = title
                titleView.text = title
            }
        }
        loadUrl(initialUrl)
    }
    peekWebView = wv
    webWrap.addView(wv, FrameLayout.LayoutParams(-1, -1))
    cardContent.addView(webWrap, LinearLayout.LayoutParams(-1, 0, 1f))
    card.addView(cardContent, FrameLayout.LayoutParams(-1, -1))

    // Compact iOS-style floating action menu right below the preview card
    val menuItems = mutableListOf<Triple<String, Boolean, () -> Unit>>(
        Triple("新しいタブで開く", true) { closeWithAnimation(promote = true) },
        Triple("シークレットタブで開く", false) {
            val u = peekWebView?.url?.takeIf { it.startsWith("http") } ?: currentUrl
            val t = peekWebView?.title?.takeIf { it.isNotBlank() } ?: currentTitle
            closeWithAnimation(promote = false)
            addIncognitoTab(u, t)
        },
        Triple("バックグラウンドで開く", false) {
            val u = peekWebView?.url?.takeIf { it.startsWith("http") } ?: currentUrl
            val t = peekWebView?.title?.takeIf { it.isNotBlank() } ?: currentTitle
            closeWithAnimation(promote = false)
            addBackgroundTabWithUrl(u, t)
        }
    )
    if (!imageUrl.isNullOrBlank()) {
        menuItems += Triple("画像を保存", false) {
            val ua = if (isWebViewInitialized()) webView.settings.userAgentString else ""
            closeWithAnimation(promote = false)
            startDownload(imageUrl, ua, "", "image/*")
        }
    }
    menuItems += Triple("URL をコピー", false) {
        val u = peekWebView?.url?.takeIf { it.startsWith("http") } ?: currentUrl
        closeWithAnimation(promote = false)
        copyTextToClipboard("URL", u)
    }
    menuItems += Triple("共有", false) {
        val u = peekWebView?.url?.takeIf { it.startsWith("http") } ?: currentUrl
        val t = peekWebView?.title?.takeIf { it.isNotBlank() } ?: currentTitle
        closeWithAnimation(promote = false)
        shareUrl(u, t)
    }

    actionMenu = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        elevation = dpF(16)
        background = rounded(
            ThemePaletteFactory.withAlpha(palette.sheetBg, 0xF0),
            18,
            palette.sheetBorder,
            1
        )
        layoutParams = LinearLayout.LayoutParams(
            (screenW * 0.78f).toInt().coerceAtMost(dp(320)),
            -2
        ).apply {
            topMargin = dp(14)
        }
        setOnTouchListener { _, _ -> true }
    }
    menuItems.forEachIndexed { idx, (label, isPrimary, action) ->
        if (idx > 0) {
            actionMenu.addView(View(this).apply {
                setBackgroundColor(ThemePaletteFactory.withAlpha(muted, 0x33))
                layoutParams = LinearLayout.LayoutParams(-1, dp(1))
            })
        }
        actionMenu.addView(TextView(this).apply {
            text = label
            textSize = 14.5f
            typeface = if (isPrimary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (isPrimary) palette.accentColor else textMain)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setOnClickListener {
                hapticTick(this)
                action()
            }
        })
    }

    stack.addView(card, LinearLayout.LayoutParams(-1, cardHeight))
    stack.addView(actionMenu)

    overlay.addView(stack, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
    overlay.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            destroyPeekWebView()
        }
    })

    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    activeSheetOverlay = overlay
    activeSheetCard = card

    // Spring pop from approximate press origin
    val startTx = if (originRawX > 0f) (originRawX - screenW / 2f) * 0.25f else 0f
    val startTy = if (originRawY > 0f) (originRawY - screenH / 2f) * 0.25f else dpF(40)
    card.scaleX = 0.76f
    card.scaleY = 0.76f
    card.translationX = startTx
    card.translationY = startTy
    card.alpha = 0f

    actionMenu.alpha = 0f
    actionMenu.translationY = dpF(24)

    overlay.animate().alpha(1f).setDuration(200).start()
    animateBlur(0f, 24f, 240L)
    card.animate()
        .scaleX(1f)
        .scaleY(1f)
        .translationX(0f)
        .translationY(0f)
        .alpha(1f)
        .setDuration(420)
        .setInterpolator(SpringMotion.modalPop)
        .start()
    actionMenu.animate()
        .alpha(1f)
        .translationY(0f)
        .setStartDelay(70)
        .setDuration(360)
        .setInterpolator(SpringMotion.modalPop)
        .start()
    hapticTick(overlay)
}

internal const val PEEK_SHEET_TAG = "arch_peek_sheet"
