package ai.muse.archproto

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ForkJoinPool

internal fun interface WebResourceProvider {
    fun intercept(tabId: Long, request: WebResourceRequest): WebResourceResponse?
}

/**
 * Owns the pooled [WebView] instances, LRU eviction, background media bridge,
 * and client wiring so [MainActivity] stays focused on high-level coordination.
 */
internal class WebViewPoolManager(
    private val activity: MainActivity,
    val container: FrameLayout,
    private val maxPooledWebViews: Int = 8
) {
    val pool = LinkedHashMap<Long, WebView>(8, 0.75f, true)
    private val poolReadOnlyView = HashMap<Long, WebView>()
    private val suppressHistoryTabs = mutableSetOf<Long>()
    private val loadingTabIds = mutableSetOf<Long>()
    private val mediaDocStartScripts = mutableMapOf<Long, ScriptHandler>()
    private val darkDocStartScripts = mutableMapOf<Long, ScriptHandler>()
    private val ytAdDocStartScripts = mutableMapOf<Long, ScriptHandler>()
    private val mediaBridgeTokens = mutableMapOf<Long, String>()
    private val renderCrashTracker = mutableMapOf<Long, Pair<Long, Int>>()
    private val tabStateStore = TabWebStateStore(activity.filesDir)
    internal val allowedHttpHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    internal val allowedSslHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    internal val pipMedia = PipMediaController(
        activity = activity,
        poolProvider = { poolReadOnlyView },
        pauseAllWebViewsAndTimers = ::pauseAllWebViewsAndTimers
    )

    private inner class DownloadJsBridge {
        @JavascriptInterface
        fun onBlobData(token: String, dataUrl: String) {
            activity.runOnUiThread {
                val suggested = activity.pendingBlobDownloads.remove(token) ?: return@runOnUiThread
                activity.saveDataUrlToDownloads(dataUrl, suggestedFileName = suggested)
            }
        }

        @JavascriptInterface
        fun onBlobError(token: String) {
            activity.runOnUiThread {
                if (activity.pendingBlobDownloads.remove(token) != null) {
                    activity.showInfoSnackbar("ダウンロードを開始できませんでした")
                }
            }
        }
    }

    private fun pauseAllWebViewsAndTimers() {
        for (wv in pool.values) wv.onPause()
        if (activity.isWebViewInitialized()) {
            activity.webView.pauseTimers()
        } else {
            pool.values.firstOrNull()?.pauseTimers()
        }
    }

    fun stopBackgroundMedia() = pipMedia.stopBackgroundMedia()

    fun repostMediaNotificationIfActive() = pipMedia.repostMediaNotificationIfActive()

    fun applyBackgroundPlaybackSetting(enabled: Boolean) {
        for ((id, wv) in pool) {
            wv.settings.mediaPlaybackRequiresUserGesture = !enabled
            syncDocumentStartMediaScript(id, wv, enabled)
        }
        if (!enabled) {
            pipMedia.stopBackgroundMedia()
        } else {
            activity.updatePipParams()
        }
    }

    private fun syncDocumentStartMediaScript(tabId: Long, wv: WebView, enabled: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (enabled) {
            if (!mediaDocStartScripts.containsKey(tabId)) {
                val token = mediaBridgeTokens.getOrPut(tabId) { UUID.randomUUID().toString() }
                try {
                    mediaDocStartScripts[tabId] = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        MediaBridge.buildScript(token),
                        setOf("*")
                    )
                } catch (_: Exception) {
                }
            }
        } else {
            mediaDocStartScripts.remove(tabId)?.remove()
        }
    }

    private fun syncDocumentStartDarkScript(tabId: Long, wv: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        darkDocStartScripts.remove(tabId)?.remove()
        if (!activity.isStateInitialized()) return
        val hasAnyDark = activity.state.darkMode || activity.state.domainDarkModes.values.any { it }
        if (!hasAnyDark) return
        try {
            darkDocStartScripts[tabId] = WebViewCompat.addDocumentStartJavaScript(
                wv,
                WebDarkModeEngine.buildDocumentStartScript(
                    defaultEnabled = activity.state.darkMode,
                    domainOverrides = activity.state.domainDarkModes
                ),
                setOf("*")
            )
        } catch (_: Exception) {
        }
    }

    private fun syncDocumentStartYtAdScript(tabId: Long, wv: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        ytAdDocStartScripts.remove(tabId)?.remove()
        if (!activity.isStateInitialized() || !activity.state.adBlock) return
        try {
            ytAdDocStartScripts[tabId] = WebViewCompat.addDocumentStartJavaScript(
                wv,
                AdBlocker.youtubeDocumentStartScript,
                setOf("*")
            )
        } catch (_: Exception) {
        }
    }

    fun applyAdBlockSetting() {
        for ((id, wv) in poolReadOnlyView) {
            syncDocumentStartYtAdScript(id, wv)
        }
    }

    /** 全体・サイト別ダークモード設定をプール内全 WebView へリロード不要で即時反映する。 */
    fun applyDarkModeSettings() {
        if (!activity.isStateInitialized()) return
        for ((id, wv) in poolReadOnlyView) {
            if (Build.VERSION.SDK_INT >= 33) {
                wv.settings.isAlgorithmicDarkeningAllowed = false
            }
            syncDocumentStartDarkScript(id, wv)
            val url = wv.url
            if (!url.isNullOrBlank() && !isNewTabUrl(url) && !url.startsWith("about:")) {
                val enabled = activity.state.isDarkModeForUrl(url)
                wv.evaluateJavascript(WebDarkModeEngine.buildApplyJs(enabled), null)
            }
        }
    }

    fun applyDarkModeForWebView(wv: WebView, url: String?) {
        if (!activity.isStateInitialized()) return
        if (url.isNullOrBlank() || isNewTabUrl(url) || url.startsWith("about:")) return
        val enabled = activity.state.isDarkModeForUrl(url)
        wv.evaluateJavascript(WebDarkModeEngine.buildApplyJs(enabled), null)
    }

    /**
     * すべての直接 `loadUrl()` 入口を通す統一セキュリティゲート（Issue #110）。
     * `shouldOverrideUrlLoading` は直接 `loadUrl()` で呼ばれないため、公開平文 HTTP は
     * ここで警告シート＋HTTPS 昇格提案を行う。
     */
    fun loadUrlWithSecurityPolicy(view: WebView, url: String) {
        if (HttpSecurityPolicy.isPublicCleartextHttp(url)) {
            val host = HttpSecurityPolicy.extractHost(url)
            if (host == null || host !in allowedHttpHosts) {
                activity.showCleartextHttpWarningDialog(
                    httpUrl = url,
                    onUpgradeHttps = { view.loadUrl(HttpSecurityPolicy.toHttpsUpgradeUrl(url)) },
                    onProceedHttp = {
                        if (host != null) allowedHttpHosts += host
                        view.loadUrl(url)
                    }
                )
                return
            }
        }
        view.loadUrl(url)
    }

    fun dispatchMediaCommand(cmd: String) = pipMedia.dispatchMediaCommand(cmd)

    fun isBackgroundMediaPlaying(): Boolean = pipMedia.isBackgroundMediaPlaying()

    fun isTabLoading(tabId: Long): Boolean = tabId in loadingTabIds

    fun isTabPlayingMedia(tabId: Long): Boolean = pipMedia.isTabPlayingMedia(tabId)

    fun toggleMediaForTab(tabId: Long) = pipMedia.toggleMediaForTab(tabId)

    private fun setTabLoading(tabId: Long, loading: Boolean) {
        val changed = if (loading) loadingTabIds.add(tabId) else loadingTabIds.remove(tabId)
        if (!changed) return
        // サイドバー操作・ドラッグ・スワイプ中のビューツリー破棄を避けるため、
        // 読み込み完了・開始のインジケータ反映は安全に次回更新へ寄せる。
        activity.sidebarDirty = true
    }

    fun canEnterPip(): Boolean = pipMedia.canEnterPip()

    fun isActiveMediaPlayingNow(): Boolean = pipMedia.isActiveMediaPlayingNow()

    fun pipSourceRect() = pipMedia.pipSourceRect()

    fun activeVideoAspectRatioPair(): Pair<Int, Int> = pipMedia.activeVideoAspectRatioPair()

    fun pipStopAction(): (() -> Unit)? = pipMedia.pipStopAction()

    fun preparePipEnter() = pipMedia.preparePipEnter()

    fun setPipVideoPresentation(enabled: Boolean, restoringAfterStop: Boolean = false) =
        pipMedia.setPipVideoPresentation(enabled, restoringAfterStop)

    fun syncActiveTabPipState(forceReportMedia: Boolean = false) =
        pipMedia.syncActiveTabPipState(forceReportMedia)

    fun pipDebugState(): String = pipMedia.pipDebugState()

    fun shouldKeepPlaying(wv: WebView): Boolean = pipMedia.shouldKeepPlaying(wv)

    fun onActivityStart() = pipMedia.onActivityStart()

    fun onActivityStop(isChangingConfigurations: Boolean) =
        pipMedia.onActivityStop(isChangingConfigurations)

    fun onPipModeChanged(isInPip: Boolean, isChangingConfigurations: Boolean, hasFullscreenView: Boolean) =
        pipMedia.onPipModeChanged(isInPip, isChangingConfigurations, hasFullscreenView)

    fun detachStopOnPipDismiss(): (() -> Unit)? = pipMedia.detachStopOnPipDismiss()

    fun restoreStopOnPipDismiss(action: (() -> Unit)?) = pipMedia.restoreStopOnPipDismiss(action)

    fun invokeStopOnPipDismiss() = pipMedia.invokeStopOnPipDismiss()

    fun onActivityPause() {
        // 更新やプロセス終了に備え、全タブ共通の Cookie を UI スレッド外で保存する。
        if (pool.isNotEmpty()) {
            for ((id, wv) in pool) {
                tabStateStore.save(id, wv)
            }
            val cookies = CookieManager.getInstance()
            ForkJoinPool.commonPool().execute { cookies.flush() }
        }
        val inPip = activity.isInPictureInPictureMode
        val keepBgMedia = pipMedia.onActivityPause()
        val activeMediaId = pipMedia.activeMediaTabId
        for ((id, wv) in pool) {
            val isVisiblePipTarget = inPip && activity.isWebViewInitialized() && wv === activity.webView
            if ((!keepBgMedia || id != activeMediaId) && !isVisiblePipTarget) {
                wv.onPause()
            }
        }
        if (!keepBgMedia && activity.isWebViewInitialized()) {
            activity.webView.pauseTimers()
        }
    }

    fun onActivityResume() {
        pipMedia.onActivityResume()
        if (!activity.isWebViewInitialized()) return
        activity.webView.resumeTimers()
        if (!activity.commandBarVisible && activity.webView.visibility == View.VISIBLE) {
            activity.webView.onResume()
        }
        pipMedia.syncActiveTabPipState(forceReportMedia = true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun acquire(tabId: Long): WebView {
        pool[tabId]?.let { return it }
        val bridgeToken = mediaBridgeTokens.getOrPut(tabId) { UUID.randomUUID().toString() }
        val wv = ArchWebView(
            context = activity,
            isActivityStopped = { pipMedia.lifecycle.isStopped },
            shouldKeepVisibleInBackground = { pipMedia.shouldKeepVisibleInBackground(tabId) }
        ).apply {
            visibility = View.GONE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            addJavascriptInterface(pipMedia.createJsBridge(tabId, this, bridgeToken), MediaBridge.JS_INTERFACE_NAME)
            addJavascriptInterface(DownloadJsBridge(), "ArchDownloadBridge")
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = false
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.mediaPlaybackRequiresUserGesture = !activity.state.backgroundPlayback
            val initialUrl = activity.findTabById(tabId)?.url
                ?: activity.state.findFavoriteByTabId(tabId)?.effectiveUrl
            settings.textZoom = activity.state.effectiveTextZoomForUrl(initialUrl)
            if (activity.state.isDesktopModeForUrl(initialUrl)) {
                settings.userAgentString = DESKTOP_USER_AGENT
            }
            if (Build.VERSION.SDK_INT >= 33) {
                // 自前 Dark Reader エンジンとの二重反転を防ぐため Chromium 自動暗色化はオフにする。
                settings.isAlgorithmicDarkeningAllowed = false
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.setWebAuthenticationSupport(
                    settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                )
            }
            syncDocumentStartMediaScript(tabId, this, activity.state.backgroundPlayback)
            syncDocumentStartDarkScript(tabId, this)
            syncDocumentStartYtAdScript(tabId, this)
            setDownloadListener { url, ua, cd, mime, _ ->
                if (url.startsWith("blob:", ignoreCase = true)) {
                    activity.startBlobDownload(this, url, cd, mime)
                } else {
                    activity.startDownload(url, ua, cd, mime)
                }
            }
            setOnLongClickListener { view ->
                val wvTarget = view as WebView
                val hit = wvTarget.hitTestResult
                val extra = hit.extra
                when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        if (!extra.isNullOrBlank()) {
                            activity.showLinkContextMenu(extra, isImage = false)
                            true
                        } else false
                    }
                    WebView.HitTestResult.IMAGE_TYPE -> {
                        if (!extra.isNullOrBlank()) {
                            activity.showLinkContextMenu(extra, isImage = true, imageUrl = extra)
                            true
                        } else false
                    }
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        val msg = Message.obtain(
                            Handler(Looper.getMainLooper()) { m ->
                                if (activity.isDestroyed || activity.isFinishing) return@Handler true
                                val href = m.data.getString("url")?.takeIf { it.isNotBlank() } ?: extra
                                val src = m.data.getString("src")?.takeIf { it.isNotBlank() } ?: extra
                                if (!href.isNullOrBlank()) {
                                    activity.showLinkContextMenu(href, isImage = true, imageUrl = src)
                                }
                                true
                            }
                        )
                        wvTarget.requestFocusNodeHref(msg)
                        true
                    }
                    else -> false
                }
            }
            webViewClient = buildWebViewClient(tabId)
            webChromeClient = buildWebChromeClient(tabId)
        }
        activity.installPageGestures(wv)
        container.addView(wv, FrameLayout.LayoutParams(-1, -1))
        pool[tabId] = wv
        poolReadOnlyView[tabId] = wv
        evictOld(keepId = tabId)
        return wv
    }

    private fun buildWebViewClient(tabId: Long): WebViewClient = object : WebViewClient() {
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
                    if (host == null || host !in allowedHttpHosts) {
                        activity.showCleartextHttpWarningDialog(
                            httpUrl = targetUrl,
                            onUpgradeHttps = { view.loadUrl(HttpSecurityPolicy.toHttpsUpgradeUrl(targetUrl)) },
                            onProceedHttp = {
                                if (host != null) allowedHttpHosts += host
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
            return activity.handleExternalScheme(targetUrl)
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
                    if (host == null || host !in allowedHttpHosts) {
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
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.hideWebErrorOverlay()
            }
            if (!isNewTabUrl(url) && !url.startsWith("about:")) {
                setTabLoading(tabId, true)
            }
            pipMedia.onTabPageStarted(tabId, view)
            if (activity.uiReady) {
                activity.navGestureController.captureCurrentPage(tabId, view)
            }
            activity.applyTextZoomForWebView(view, url)
            activity.applyDesktopModeForWebView(view, url)
            injectScripts(view, url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            activity.applyTextZoomForWebView(view, url)
            injectScripts(view, url)
            if (isNewTabUrl(url) || url.isBlank() || url.startsWith("about:") || url.startsWith("data:")) return
            var changed = false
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
            if (host != null && host in allowedSslHosts) {
                handler.proceed()
                return
            }
            activity.showSslErrorDialog(error, handler) {
                if (host != null) allowedSslHosts += host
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
            setTabLoading(tabId, false)
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.showWebErrorOverlay(
                    failingUrl = failingUrl,
                    errorCode = code,
                    description = error.description?.toString().orEmpty()
                ) {
                    activity.hideWebErrorOverlay()
                    loadUrlWithSecurityPolicy(view, failingUrl)
                }
            }
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            pool.remove(tabId)
            poolReadOnlyView.remove(tabId)
            disposeWebView(tabId, view, clearNavSnapshots = false)
            val isActive = activity.isStateInitialized() && activity.state.activeDisplayTabId() == tabId
            val reloadUrl = if (activity.isStateInitialized()) {
                activity.findTabById(tabId)?.url ?: activity.state.findFavoriteByTabId(tabId)?.effectiveUrl
            } else null
            if (isActive) {
                val fresh = acquire(tabId)
                if (!activity.commandBarVisible) {
                    switchVisibleWebView(fresh)
                } else {
                    activity.webView = fresh
                }
                if (!reloadUrl.isNullOrBlank() && !isNewTabUrl(reloadUrl)) {
                    val now = System.currentTimeMillis()
                    val prev = renderCrashTracker[tabId]
                    val recentCount = if (prev != null && now - prev.first < 10_000L) prev.second + 1 else 1
                    renderCrashTracker[tabId] = now to recentCount
                    if (recentCount <= 2) {
                        loadUrlWithSecurityPolicy(fresh, reloadUrl)
                        activity.showInfoSnackbar("ページを復帰しました")
                    } else {
                        activity.showWebErrorOverlay(
                            failingUrl = reloadUrl,
                            errorCode = -1,
                            description = "ページの描画プロセスが繰り返し停止しました"
                        ) {
                            renderCrashTracker.remove(tabId)
                            activity.hideWebErrorOverlay()
                            loadUrlWithSecurityPolicy(fresh, reloadUrl)
                        }
                    }
                }
            }
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            setTabLoading(tabId, false)
            if (isNewTabUrl(url)) return
            activity.applyTextZoomForWebView(view, url)
            injectScripts(view, url)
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
            if (suppressHistoryTabs.remove(tabId) || activity.suppressNextHistory) {
                activity.suppressNextHistory = false
            } else {
                val hTitle = view.title?.takeIf { it.isNotBlank() }
                    ?: (Uri.parse(url).host ?: url)
                activity.state.addHistory(hTitle, url, System.currentTimeMillis())
            }
            activity.saveState()
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.refreshSidebarDynamic()
                activity.probeWebSystemBarColors(view)
            }
            view.postDelayed({
                if (!activity.isDestroyed &&
                    activity.uiReady &&
                    pool[tabId] === view
                ) {
                    activity.navGestureController.captureCurrentPage(tabId, view)
                }
            }, 260L)
        }
    }

    private fun injectScripts(view: WebView, url: String) {
        if (activity.isStateInitialized() && !isNewTabUrl(url) && !url.startsWith("about:")) {
            val darkEnabled = activity.state.isDarkModeForUrl(url)
            if (darkEnabled) {
                view.evaluateJavascript(WebDarkModeEngine.buildApplyJs(true), null)
            }
        }
        if (activity.state.adBlock && AdBlocker.isYouTubeHost(Uri.parse(url).host)) {
            view.evaluateJavascript(AdBlocker.youtubeAdBlockScript, null)
        }
        if (activity.state.backgroundPlayback) {
            val tabId = poolReadOnlyView.entries.firstOrNull { it.value === view }?.key
            val token = tabId?.let { mediaBridgeTokens[it] } ?: ""
            view.evaluateJavascript(MediaBridge.buildScript(token), null)
        }
    }

    private fun buildWebChromeClient(tabId: Long): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (newProgress >= 100) setTabLoading(tabId, false)
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.updatePageProgress(newProgress)
            }
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (!title.isNullOrBlank()) {
                val tab = activity.findTabById(tabId)
                if (tab != null) {
                    tab.title = title
                    activity.state.history.firstOrNull()?.let { h ->
                        if (h.url == tab.url && h.title != title) {
                            h.title = title
                            activity.state.markHistoryModified()
                        }
                    }
                } else {
                    activity.state.findFavoriteByTabId(tabId)?.let { fav ->
                        fav.currentTitle = title
                        activity.state.history.firstOrNull()?.let { h ->
                            if (h.url == fav.effectiveUrl && h.title != title) {
                                h.title = title
                                activity.state.markHistoryModified()
                            }
                        }
                    }
                }
                activity.saveState()
                if (!activity.sidebarOpen) {
                    activity.sidebarDirty = true
                } else if (activity.sidebarInteractionBusy) {
                    activity.sidebarRefreshDeferred = true
                } else if (activity.openSwipeView == null &&
                    activity.state.activeDisplayTabId() == tabId
                ) {
                    activity.rebuildPinned()
                    activity.rebuildTabList()
                }
            }
        }

        override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
            val host = Uri.parse(view.url ?: "").host
            if (host != null && icon != null) {
                activity.faviconCache.put(host, icon)
                if (!activity.sidebarOpen) {
                    activity.sidebarDirty = true
                } else if (activity.sidebarInteractionBusy) {
                    activity.sidebarRefreshDeferred = true
                } else if (activity.openSwipeView == null) {
                    activity.rebuildFavorites()
                    activity.rebuildPinned()
                    activity.rebuildTabList()
                }
            }
        }

        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            if (!isUserGesture) return false
            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            val newTab = TabData(
                activity.state.newId(), "about:blank", "新しいタブ",
                lastActiveTime = System.currentTimeMillis()
            )
            activity.state.activeFavoriteTabId = -1L
            activity.space.tabs += newTab
            activity.space.activeTabId = newTab.id
            if (activity.isReaderModeShown()) activity.hideReaderMode()
            if (activity.isFindInPageShown()) activity.hideFindInPage()
            activity.hideCommandBar(syncPip = false)
            val childWv = acquire(newTab.id)
            activity.resetPullRefreshIndicatorImmediate()
            switchVisibleWebView(childWv)
            transport.webView = childWv
            resultMsg.sendToTarget()
            activity.saveState()
            activity.refreshSidebarDynamic()
            syncActiveTabPipState(forceReportMedia = false)
            return true
        }

        override fun onCloseWindow(window: WebView?) {
            val targetId = poolReadOnlyView.entries.firstOrNull { it.value === window }?.key ?: tabId
            val ownerSpace = activity.state.spaces.firstOrNull { sp -> sp.tabs.any { it.id == targetId } } ?: return
            val tab = ownerSpace.tabs.firstOrNull { it.id == targetId } ?: return
            activity.removeTabFromSpace(ownerSpace, tab)
        }

        override fun onJsAlert(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult
        ): Boolean {
            activity.showJsAlertDialog(url, message, result)
            return true
        }

        override fun onJsConfirm(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult
        ): Boolean {
            activity.showJsConfirmDialog(url, message, result)
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult
        ): Boolean {
            activity.showJsPromptDialog(url, message, defaultValue, result)
            return true
        }

        override fun onJsBeforeUnload(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult
        ): Boolean {
            activity.showJsBeforeUnloadDialog(url, message, result)
            return true
        }

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams
        ): Boolean {
            activity.fileChooserCallback?.onReceiveValue(null)
            activity.fileChooserCallback = filePathCallback
            return try {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(fileChooserParams.createIntent(), activity.fileChooserReqCode)
                true
            } catch (_: Exception) {
                activity.fileChooserCallback = null
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            activity.runOnUiThread {
                activity.handleWebPermissionRequest(request)
            }
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String,
            callback: GeolocationPermissions.Callback
        ) {
            activity.runOnUiThread {
                activity.handleGeolocationPermissionRequest(origin, callback)
            }
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            activity.enterFullscreenVideo(view, callback)
        }

        override fun onHideCustomView() {
            activity.exitFullscreenVideo()
        }
    }

    /**
     * WebView の破棄に伴う全リソース（メディア状態・document-start スクリプト・
     * 履歴抑制フラグ・遷移スナップショット）を漏れなく解放する単一経路。
     */
    private fun disposeWebView(tabId: Long, wv: WebView, clearNavSnapshots: Boolean) {
        if (clearNavSnapshots && activity.uiReady) {
            activity.navGestureController.clearTab(tabId)
        }
        pipMedia.onWebViewDisposed(tabId, wv)
        try {
            mediaDocStartScripts.remove(tabId)?.remove()
        } catch (_: Exception) {
        }
        try {
            darkDocStartScripts.remove(tabId)?.remove()
        } catch (_: Exception) {
        }
        try {
            ytAdDocStartScripts.remove(tabId)?.remove()
        } catch (_: Exception) {
        }
        mediaBridgeTokens.remove(tabId)
        suppressHistoryTabs.remove(tabId)
        loadingTabIds.remove(tabId)
        container.removeView(wv)
        try { wv.onPause() } catch (_: Exception) {}
        try { wv.destroy() } catch (_: Exception) {}
    }

    private fun evictOld(keepId: Long) {
        while (pool.size > maxPooledWebViews) {
            val oldest = pool.entries.firstOrNull {
                it.key != keepId && !pipMedia.isProtectedFromEviction(it.key)
            } ?: break
            tabStateStore.save(oldest.key, oldest.value)
            pool.remove(oldest.key)
            poolReadOnlyView.remove(oldest.key)
            disposeWebView(oldest.key, oldest.value, clearNavSnapshots = false)
        }
    }

    fun destroy(tabId: Long) {
        tabStateStore.remove(tabId)
        renderCrashTracker.remove(tabId)
        poolReadOnlyView.remove(tabId)
        val wv = pool.remove(tabId)
        if (wv != null) {
            disposeWebView(tabId, wv, clearNavSnapshots = true)
        } else {
            if (activity.uiReady) {
                activity.navGestureController.clearTab(tabId)
            }
            try { mediaDocStartScripts.remove(tabId)?.remove() } catch (_: Exception) {}
            try { darkDocStartScripts.remove(tabId)?.remove() } catch (_: Exception) {}
            try { ytAdDocStartScripts.remove(tabId)?.remove() } catch (_: Exception) {}
            mediaBridgeTokens.remove(tabId)
            suppressHistoryTabs.remove(tabId)
            loadingTabIds.remove(tabId)
            if (pipMedia.activeMediaTabId == tabId) {
                pipMedia.stopBackgroundMedia()
            }
        }
    }

    fun pruneTabStates(validTabIds: Set<Long>) {
        tabStateStore.pruneTo(validTabIds)
    }

    fun clearAllTabStates() {
        tabStateStore.clearAll()
    }

    fun shutdownTabStates() {
        tabStateStore.flushAndShutdown()
    }

    fun clearSecuritySessionAllows() {
        allowedHttpHosts.clear()
        allowedSslHosts.clear()
    }

    fun destroyAll() {
        pipMedia.onDestroyAll()
        for (handler in mediaDocStartScripts.values) {
            try { handler.remove() } catch (_: Exception) {}
        }
        mediaDocStartScripts.clear()
        for (handler in darkDocStartScripts.values) {
            try { handler.remove() } catch (_: Exception) {}
        }
        darkDocStartScripts.clear()
        for (handler in ytAdDocStartScripts.values) {
            try { handler.remove() } catch (_: Exception) {}
        }
        ytAdDocStartScripts.clear()
        for (wv in pool.values) {
            (wv as? ArchWebView)?.cancelPipRestore()
            container.removeView(wv)
            try { wv.onPause() } catch (_: Exception) {}
            try { wv.destroy() } catch (_: Exception) {}
        }
        pool.clear()
        poolReadOnlyView.clear()
        mediaBridgeTokens.clear()
        renderCrashTracker.clear()
        suppressHistoryTabs.clear()
        loadingTabIds.clear()
    }

    /** 現在表示中の WebView を隠して必要に応じ休止する。 */
    fun hideActiveWebView() {
        if (!activity.isWebViewInitialized()) return
        val current = activity.webView
        current.visibility = View.GONE
        if (!shouldKeepPlaying(current)) {
            current.onPause()
        }
    }

    /** 表示する WebView を統一手順で切り替え、変形状態や休止状態を揃える。 */
    fun switchVisibleWebView(target: WebView, resetTransform: Boolean = true) {
        val prev = if (activity.isWebViewInitialized()) activity.webView else null
        if (prev != null && prev !== target) {
            prev.visibility = View.GONE
            if (!shouldKeepPlaying(prev)) {
                prev.onPause()
            }
        }
        activity.webView = target
        target.animate().cancel()
        (target as? ArchWebView)?.resetPipTransform()
        target.visibility = View.VISIBLE
        target.onResume()
        if (resetTransform) {
            target.translationX = 0f
            target.alpha = 1f
        }
        activity.probeWebSystemBarColors(target)
    }

    /**
     * Unified WebView activation path shared by tab switching, favorite switching,
     * and direct URL navigation. Cleans transient overlays, applies
     * per-domain zoom & desktop UA, and loads [url] when needed.
     */
    fun activateWebView(
        tabId: Long,
        url: String,
        quietInitialLoad: Boolean = false,
        forceLoadIfUrlDiffers: Boolean = false
    ) {
        activity.hideWebErrorOverlay()
        if (activity.isReaderModeShown()) activity.hideReaderMode()
        if (activity.isFindInPageShown()) activity.hideFindInPage()
        if (activity.uiReady) activity.navGestureController.cleanupImmediate()
        activity.hideCommandBar(syncPip = false)
        val alreadyPooled = pool.containsKey(tabId)
        val target = acquire(tabId)
        var restoredFromBundle = false
        if (!alreadyPooled && !forceLoadIfUrlDiffers && !isNewTabUrl(url)) {
            restoredFromBundle = tabStateStore.restore(tabId, target)
        }
        activity.resetPullRefreshIndicatorImmediate()
        switchVisibleWebView(target)
        val activeUrl = if (forceLoadIfUrlDiffers) url else (target.url?.takeIf { it.isNotBlank() } ?: url)
        activity.applyTextZoomForWebView(target, activeUrl)
        activity.applyDesktopModeForWebView(target, activeUrl)
        val shouldLoad = if (forceLoadIfUrlDiffers) {
            !alreadyPooled || target.url != url
        } else {
            !restoredFromBundle && (!alreadyPooled || target.url.isNullOrBlank() || isNewTabUrl(target.url))
        }
        if (shouldLoad) {
            if (quietInitialLoad) suppressHistoryTabs += tabId
            loadUrlWithSecurityPolicy(target, url)
        }
        syncActiveTabPipState(forceReportMedia = false)
    }

    /** Switch visible WebView to a persistent global Favorite tab without disturbing space tabs. */
    fun showFavorite(fav: FavoriteData, quietInitialLoad: Boolean = false) {
        activateWebView(
            tabId = fav.tabId,
            url = fav.effectiveUrl,
            quietInitialLoad = quietInitialLoad,
            forceLoadIfUrlDiffers = false
        )
    }

    /** Switch visible WebView to [tab], preserving page state & history when pooled. */
    fun showTab(tab: TabData, quietInitialLoad: Boolean = true) {
        tab.lastActiveTime = System.currentTimeMillis()
        if (isNewTabUrl(tab.url)) {
            if (activity.isReaderModeShown()) activity.hideReaderMode()
            if (activity.isFindInPageShown()) activity.hideFindInPage()
            activity.resetPullRefreshIndicatorImmediate()
            hideActiveWebView()
            activity.showCommandBar(autoFocus = false)
            return
        }
        activateWebView(
            tabId = tab.id,
            url = tab.url,
            quietInitialLoad = quietInitialLoad,
            forceLoadIfUrlDiffers = false
        )
    }
}
