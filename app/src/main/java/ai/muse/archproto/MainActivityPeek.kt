package ai.muse.archproto

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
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

/**
 * Arc-style Peek preview: opens a link in an ephemeral bottom-sheet WebView
 * covering ~85% of the screen without creating a tab or polluting history.
 * The temporary WebView is always paused and destroyed when the sheet closes.
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun MainActivity.showPeekSheet(initialUrl: String) {
    dismissActiveSheet()
    activeSheetIsCentered = false

    val palette = themePalette
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.argb(0xA6, 8, 9, 22))
        elevation = dpF(28)
        alpha = 0f
        setOnClickListener { dismissActiveSheet() }
    }

    var currentUrl = initialUrl
    var currentTitle = Uri.parse(initialUrl).host?.takeIf { it.isNotBlank() } ?: initialUrl
    var peekWebView: WebView? = null
    var destroyed = false

    fun destroyPeekWebView() {
        if (destroyed) return
        destroyed = true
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

    val sheetH = (resources.displayMetrics.heightPixels * 0.85f).toInt()
    val card = BottomSheetCardLayout(this).apply {
        tag = PEEK_SHEET_TAG
        background = sheetCardBackground()
        clipToOutline = true
        setPadding(0, dp(4), 0, maxOf(lastBottomInset, lastImeInset))
        onDismiss = { dismissActiveSheet() }
        canStartDrag = {
            val wv = peekWebView
            wv == null || (wv.scrollY <= 0 && !wv.canScrollVertically(-1))
        }
    }

    val handle = sheetHandleView()
    card.handleArea = handle
    card.addView(handle)

    // Header: title/host + "タブで開く" button + close button
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(2), dp(12), dp(10))
    }

    val titleCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
    }
    val titleView = TextView(this).apply {
        text = currentTitle
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val hostView = TextView(this).apply {
        text = Uri.parse(initialUrl).host?.removePrefix("www.") ?: initialUrl
        textSize = 11.5f
        setTextColor(muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    titleCol.addView(titleView)
    titleCol.addView(hostView)
    header.addView(titleCol)

    val promoteBtn = TextView(this).apply {
        text = "タブで開く"
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = rounded(palette.accentColor, 10)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
        setOnClickListener {
            val promoteUrl = peekWebView?.url?.takeIf { it.startsWith("http") } ?: currentUrl
            val promoteTitle = peekWebView?.title?.takeIf { it.isNotBlank() } ?: currentTitle
            dismissActiveSheet()
            addTabWithUrl(promoteUrl, promoteTitle)
        }
    }
    header.addView(promoteBtn)

    val closeBtn = TextView(this).apply {
        text = "✕"
        contentDescription = "Peekを閉じる"
        textSize = 14f
        setTextColor(muted)
        gravity = Gravity.CENTER
        background = rounded(ThemePaletteFactory.withAlpha(palette.tileBg, 0x70), 14)
        layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        setOnClickListener { dismissActiveSheet() }
    }
    header.addView(closeBtn)
    card.addView(header)

    // Thin progress bar under the header
    val progressBar = View(this).apply {
        setBackgroundColor(palette.accentColor)
        pivotX = 0f
        scaleX = 0.08f
        alpha = 1f
    }
    card.addView(progressBar, LinearLayout.LayoutParams(-1, dp(2)))

    val webWrap = FrameLayout(this).apply {
        setBackgroundColor(if (state.darkMode) Color.rgb(0x14, 0x16, 0x24) else Color.WHITE)
    }
    val wv = WebView(this).apply {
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
    card.addView(webWrap, LinearLayout.LayoutParams(-1, 0, 1f))

    // Always destroy the ephemeral WebView regardless of how the sheet closes
    // (swipe down, scrim tap, close button, Back key, or replacement sheet).
    overlay.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            destroyPeekWebView()
        }
    })

    overlay.addView(card, FrameLayout.LayoutParams(-1, sheetH).apply {
        gravity = Gravity.BOTTOM
    })
    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    activeSheetOverlay = overlay
    activeSheetCard = card

    card.translationY = sheetH.toFloat()
    overlay.animate().alpha(1f).setDuration(180).start()
    card.animate().translationY(0f).setDuration(240)
        .setInterpolator(DecelerateInterpolator())
        .start()
}

internal const val PEEK_SHEET_TAG = "arch_peek_sheet"
