package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.json.JSONTokener

/** 記事本文だけを表示するリーダーモードの画面を管理する。 */
internal class ReaderModeController(private val activity: MainActivity) {
    private var readerOverlay: View? = null
    /** 表示中のリーダー画面。ページ内検索の対象になる。 */
    var readerView: WebView? = null
        private set

    fun isReaderModeShown(): Boolean =
        readerOverlay != null

    fun toggleReaderMode() {
        with(activity) {
            if (isReaderModeShown()) {
                hideReaderMode()
                return
            }
            if (!isWebViewInitialized() || commandBarVisible) {
                showInfoSnackbar("記事ページを開いてから実行してください")
                return
            }
            val pageUrl = webView.url?.takeIf { it.startsWith("http") }
            if (pageUrl == null) {
                showInfoSnackbar("このページではリーダー表示を使えません")
                return
            }
            val sourceTabId = state.activeDisplayTabId()
            webView.evaluateJavascript(ReaderModeExtractor.script) { rawResult ->
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    if (state.activeDisplayTabId() != sourceTabId || commandBarVisible) return@runOnUiThread
                    if (rawResult.isNullOrBlank() || rawResult == "null") {
                        showInfoSnackbar("この記事から本文を抽出できませんでした")
                        return@runOnUiThread
                    }
                    try {
                        // evaluateJavascript returns a JSON-encoded string literal.
                        val unquoted = JSONTokener(rawResult).nextValue() as? String ?: return@runOnUiThread
                        val payload = JSONObject(unquoted)
                        val bodyHtml = payload.optString("html", "")
                        if (bodyHtml.isBlank()) {
                            showInfoSnackbar("本文が見つかりませんでした")
                            return@runOnUiThread
                        }
                        val title = payload.optString("title", webView.title ?: "")
                        val byline = payload.optString("byline", "")
                        showReaderOverlay(pageUrl, title, byline, bodyHtml)
                    } catch (_: Exception) {
                        showInfoSnackbar("リーダー表示の作成に失敗しました")
                    }
                }
            }
        }
    }

    private fun showReaderOverlay(
        baseUrl: String,
        title: String,
        byline: String,
        sanitizedHtml: String
    ) {
        with(activity) {
            hideReaderMode()
            val palette = themePalette
            val host = Uri.parse(baseUrl).host?.removePrefix("www.") ?: baseUrl
            val zoom = state.effectiveTextZoomForUrl(baseUrl)
            val readerDark = isWebDarkModeEffectiveForUrl(baseUrl)
            val html = ReaderModeHtml.build(
                title = title,
                sourceHost = host,
                byline = byline,
                sanitizedBodyHtml = sanitizedHtml,
                palette = palette,
                darkMode = readerDark,
                textZoomPercent = zoom
            )

            val overlay = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                elevation = dpF(6)
                setBackgroundColor(if (readerDark) palette.sidebarBottom else Color.parseColor("#F7F5F0"))
            }

            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(palette.sidebarTop)
                setPadding(dp(16), dp(8), dp(12), dp(8))
            }
            bar.addView(ReaderIconView(this, palette.accentColor), LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                rightMargin = dp(8)
            })
            bar.addView(TextView(this).apply {
                text = "リーダー表示 · $host"
                textSize = TextSize.LABEL
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textMain)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            bar.addView(TextView(this).apply {
                text = "元のページ"
                textSize = TextSize.SMALL
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                background = rounded(palette.accentColor, 9)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                setOnClickListener { hideReaderMode() }
            })
            overlay.addView(bar)

            val rWv = WebView(this).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest
                    ): Boolean {
                        val targetUrl = request.url?.toString() ?: return true
                        if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
                            hideReaderMode()
                            openInActiveTab(targetUrl)
                            return true
                        }
                        return handleExternalScheme(targetUrl, webView)
                    }

                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): android.webkit.WebResourceResponse? {
                        val uri = request.url
                        val urlStr = uri.toString()
                        if (HttpSecurityPolicy.isPublicCleartextHttp(urlStr)) {
                            val h = HttpSecurityPolicy.extractHost(urlStr)
                            if (h == null || h !in webViewManager.allowedHttpHosts) {
                                return android.webkit.WebResourceResponse(
                                    "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0))
                                )
                            }
                        }
                        if (isStateInitialized() && state.adBlock &&
                            AdBlocker.shouldBlockRequest(urlStr, uri.host, uri.path)
                        ) {
                            return android.webkit.WebResourceResponse(
                                "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0))
                            )
                        }
                        return null
                    }

                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail
                    ): Boolean {
                        hideReaderMode()
                        showInfoSnackbar("リーダー表示を終了しました")
                        return true
                    }
                }
                loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
            }
            overlay.addView(rWv, LinearLayout.LayoutParams(-1, 0, 1f))

            webContainer.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            readerOverlay = overlay
            readerView = rWv
            hapticTick(overlay)
        }
    }

    fun hideReaderMode() {
        with(activity) {
            val overlay = readerOverlay ?: return
            val wv = readerView
            readerOverlay = null
            readerView = null
            webContainer.removeView(overlay)
            try {
                wv?.stopLoading()
                wv?.onPause()
                wv?.destroy()
            } catch (_: Exception) {
            }
        }
    }
}
