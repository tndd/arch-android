package ai.muse.archproto

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

internal class TabNavigationClient(
    private val activity: MainActivity,
    private val manager: WebViewPoolManager,
    private val tabId: Long
) : WebViewClient() {
    private val visits = HistoryVisitTracker()

    /** 閲覧履歴への唯一の記録口。タイトルが後から届いた場合は TabChromeClient が更新する。 */
    private fun recordVisit(view: WebView, url: String) {
        val title = view.title?.takeIf { it.isNotBlank() } ?: (Uri.parse(url).host ?: url)
        // お気に入りのようにスペースに属さないタブは、表示中のスペースで閲覧したとみなす。
        val spaceId = activity.state.spaces.firstOrNull { space -> space.tabs.any { it.id == tabId } }?.id
            ?: activity.state.currentSpaceId
        activity.state.addHistory(title, url, System.currentTimeMillis(), spaceId)
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest
    ): Boolean {
        val targetUrl = request.url.toString()
        if (request.isForMainFrame && (targetUrl.startsWith("http://") || targetUrl.startsWith("https://"))) {
            if (activity.uiReady) {
                activity.navGestureController.captureCurrentPage(tabId, view)
            }
            if (HttpSecurityPolicy.isPublicCleartextHttp(targetUrl)) {
                val host = HttpSecurityPolicy.extractHost(targetUrl)
                if (host == null || host !in manager.allowedHttpHosts) {
                    activity.showCleartextHttpWarningDialog(
                        httpUrl = targetUrl,
                        onUpgradeHttps = { view.loadUrl(HttpSecurityPolicy.toHttpsUpgradeUrl(targetUrl)) },
                        onProceedHttp = {
                            if (host != null) manager.allowedHttpHosts += host
                            view.loadUrl(targetUrl)
                        }
                    )
                    return true
                }
            }
            // メインフレーム送信前にドメイン別の倍率・PC版UAを反映し、初回リクエストから正しいUAで取得する。
            activity.applyTextZoomForWebView(view, targetUrl)
            activity.applyDesktopModeForWebView(view, targetUrl)
        }
        return activity.handleExternalScheme(targetUrl, view)
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        if (!request.isForMainFrame) {
            val uri = request.url
            val urlStr = uri.toString()
            // 未許可の公開平文 HTTP サブリソースをアプリ層で遮断する（Issue #110）。
            if (HttpSecurityPolicy.isPublicCleartextHttp(urlStr)) {
                val host = HttpSecurityPolicy.extractHost(urlStr)
                if (host == null || host !in manager.allowedHttpHosts) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                    )
                }
            }
            if (activity.isStateInitialized() && activity.state.adBlock &&
                AdBlocker.shouldBlockRequest(urlStr, uri.host, uri.path)
            ) {
                return WebResourceResponse(
                    "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                )
            }
        }
        return (activity.application as? WebResourceProvider)?.intercept(tabId, request)
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        visits.onPageStarted()
        if (activity.state.activeDisplayTabId() == tabId) {
            activity.hideWebErrorOverlay()
        }
        if (!isNewTabUrl(url) && !url.startsWith("about:")) {
            manager.setTabLoading(tabId, true)
        }
        manager.pipMedia.onTabPageStarted(tabId, view)
        if (activity.uiReady) {
            activity.navGestureController.captureCurrentPage(tabId, view)
        }
        activity.applyTextZoomForWebView(view, url)
        activity.applyDesktopModeForWebView(view, url)
        manager.darkBgFilter.onPageStarted(view)
        manager.applyPageTone(view, url, triggerDarkBgFilter = false)
        manager.injectScripts(view, url)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        manager.applyPageTone(view, url, triggerDarkBgFilter = false)
        activity.applyTextZoomForWebView(view, url)
        manager.injectScripts(view, url)
        if (!isNewTabUrl(url)) manager.applyDarkBackgroundFilter(view)
        val backForward = view.copyBackForwardList()
        val index = backForward.currentIndex
        val previousUrl = if (index > 0) backForward.getItemAtIndex(index - 1)?.url else null
        val visited = visits.onUrlCommitted(url, index, previousUrl)
        if (!isHistoryRecordableUrl(url)) return
        if (visited) recordVisit(view, url)
        var changed = visited
        val tab = activity.findTabById(tabId)
        if (tab != null) {
            if (tab.url != url) {
                tab.url = url
                changed = true
            }
            if (!view.title.isNullOrBlank() && tab.title != view.title) {
                tab.title = view.title!!
                changed = true
            }
        } else {
            activity.state.findFavoriteByTabId(tabId)?.let { fav ->
                if (fav.currentUrl != url) {
                    fav.currentUrl = url
                    changed = true
                }
                if (!view.title.isNullOrBlank() && fav.currentTitle != view.title) {
                    fav.currentTitle = view.title!!
                    changed = true
                }
            }
        }
        if (changed) {
            activity.saveState()
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.refreshSidebarDynamic()
                activity.probeWebSystemBarColors(view)
            }
        }
    }

    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: HttpAuthHandler,
        host: String,
        realm: String?
    ) {
        activity.showHttpAuthDialog(handler, host, realm)
    }

    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError
    ) {
        val host = HttpSecurityPolicy.extractHost(error.url) ?: HttpSecurityPolicy.extractHost(view.url)
        if (host != null && host in manager.allowedSslHosts) {
            handler.proceed()
            return
        }
        activity.showSslErrorDialog(error, handler) {
            if (host != null) manager.allowedSslHosts += host
            handler.proceed()
        }
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        if (!request.isForMainFrame) return
        val code = error.errorCode
        // Ignore navigation aborts / unsupported schemes handled by external apps.
        if (code == ERROR_UNSUPPORTED_SCHEME || code == -3) return
        val failingUrl = request.url?.toString() ?: return
        if (isNewTabUrl(failingUrl) || failingUrl.startsWith("about:")) return
        visits.onPageFailed(failingUrl)
        manager.setTabLoading(tabId, false)
        if (activity.state.activeDisplayTabId() == tabId) {
            activity.showWebErrorOverlay(
                failingUrl = failingUrl,
                errorCode = code,
                description = error.description?.toString().orEmpty()
            ) {
                activity.hideWebErrorOverlay()
                manager.loadUrlWithSecurityPolicy(view, failingUrl)
            }
        }
    }

    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail
    ): Boolean {
        manager.recoverRenderer(tabId, view)
        return true
    }

    override fun onPageFinished(view: WebView, url: String) {
        manager.setTabLoading(tabId, false)
        // 抑制フラグは記録しないページでも消費し、次のページへ持ち越さない。
        val visited = visits.onPageFinished(url, quiet = manager.consumeHistorySuppression(tabId))
        if (isNewTabUrl(url)) return
        activity.applyTextZoomForWebView(view, url)
        manager.injectScripts(view, url)
        manager.applyDarkBackgroundFilter(view)
        val tab = activity.findTabById(tabId)
        if (tab != null) {
            if (tab.id == activity.swipeGuardId && url != activity.swipeGuardUrl) {
                activity.swipeGuardId = -1L
                activity.swipeGuardUrl = null
            }
            tab.url = url
            if (!view.title.isNullOrBlank()) tab.title = view.title!!
        } else {
            activity.state.findFavoriteByTabId(tabId)?.let { fav ->
                fav.currentUrl = url
                if (!view.title.isNullOrBlank()) fav.currentTitle = view.title!!
            }
        }
        if (visited) recordVisit(view, url)
        activity.saveState()
        if (activity.state.activeDisplayTabId() == tabId) {
            activity.refreshSidebarDynamic()
            activity.probeWebSystemBarColors(view)
        }
        view.postDelayed({
            if (!activity.isDestroyed &&
                activity.uiReady &&
                manager.pool[tabId] === view
            ) {
                activity.navGestureController.captureCurrentPage(tabId, view)
            }
        }, 260L)
    }
}
