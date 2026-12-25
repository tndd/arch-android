package ai.muse.archproto

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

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
    private val tabPageUrls = ConcurrentHashMap<Long, String>()
    private val suppressHistoryTabs = mutableSetOf<Long>()
    private val incognitoTabIds = mutableSetOf<Long>()
    private var activeMediaTabId: Long = -1L
    private var activeMediaPlaying: Boolean = false

    companion object {
        const val INCOGNITO_PROFILE_NAME = "arch_incognito"

        fun isMultiProfileSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        fun purgeIncognitoProfile() {
            if (!isMultiProfileSupported()) return
            try {
                val store = ProfileStore.getInstance()
                if (store.getProfile(INCOGNITO_PROFILE_NAME) != null) {
                    store.deleteProfile(INCOGNITO_PROFILE_NAME)
                }
            } catch (_: Exception) {
            }
        }
    }

    init {
        // Clear any leftover ephemeral profile from an unclean previous exit.
        purgeIncognitoProfile()
    }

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
                    Toast.makeText(activity, "ダウンロードを開始できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private inner class MediaJsBridge(private val tabId: Long) {
        @JavascriptInterface
        fun onMediaState(
            hasMedia: Boolean,
            playing: Boolean,
            title: String,
            artist: String,
            posSec: Long,
            durSec: Long
        ) {
            activity.runOnUiThread {
                if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) {
                    if (activeMediaTabId == tabId) stopBackgroundMedia()
                    return@runOnUiThread
                }
                if (hasMedia && playing) {
                    activeMediaTabId = tabId
                    activeMediaPlaying = true
                    activity.ensureNotificationPermissionForMedia()
                    MediaPlaybackService.update(
                        activity,
                        title = title,
                        artist = artist,
                        playing = true,
                        positionMs = posSec * 1000L,
                        durationMs = durSec * 1000L
                    )
                } else if (activeMediaTabId == tabId) {
                    if (hasMedia) {
                        activeMediaPlaying = false
                        MediaPlaybackService.update(
                            activity,
                            title = title,
                            artist = artist,
                            playing = false,
                            positionMs = posSec * 1000L,
                            durationMs = durSec * 1000L
                        )
                    } else {
                        stopBackgroundMedia()
                    }
                }
            }
        }
    }

    fun stopBackgroundMedia() {
        activeMediaTabId = -1L
        activeMediaPlaying = false
        MediaPlaybackService.stop(activity)
    }

    fun dispatchMediaCommand(cmd: String) {
        val safeCmd = when {
            cmd in setOf("play", "pause", "toggle", "stop") -> cmd
            cmd.startsWith("seek:") || cmd.startsWith("seekTo:") -> cmd.replace("'", "")
            else -> return
        }
        val targetWv = pool[activeMediaTabId]
            ?: if (activity.isWebViewInitialized()) activity.webView else null
        targetWv?.evaluateJavascript(
            "window.__archMediaControl && window.__archMediaControl('$safeCmd');",
            null
        )
        if (safeCmd == "stop") stopBackgroundMedia()
    }

    fun isBackgroundMediaPlaying(): Boolean =
        activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            activeMediaTabId != -1L &&
            activeMediaPlaying

    fun shouldKeepPlaying(wv: WebView): Boolean {
        val id = pool.entries.firstOrNull { it.value === wv }?.key
        return activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            id == activeMediaTabId &&
            activeMediaPlaying
    }

    fun onActivityPause() {
        val keepBgMedia = isBackgroundMediaPlaying()
        for ((id, wv) in pool) {
            if (!keepBgMedia || id != activeMediaTabId) {
                wv.onPause()
            }
        }
        if (!keepBgMedia && activity.isWebViewInitialized()) {
            activity.webView.pauseTimers()
        }
    }

    fun onActivityResume() {
        if (!activity.isWebViewInitialized()) return
        activity.webView.resumeTimers()
        if (!activity.commandBarVisible && activity.webView.visibility == View.VISIBLE) {
            activity.webView.onResume()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun acquire(tabId: Long): WebView {
        pool[tabId]?.let { return it }
        val isIncognito = activity.findTabById(tabId)?.incognito == true
        val wv = ArchWebView(activity) {
            !isIncognito &&
                activity.isStateInitialized() &&
                activity.state.backgroundPlayback &&
                activeMediaTabId == tabId &&
                activeMediaPlaying
        }.apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            // Multi-profile isolation MUST be configured before touching settings/loading.
            if (isIncognito && isMultiProfileSupported()) {
                try {
                    ProfileStore.getInstance().getOrCreateProfile(INCOGNITO_PROFILE_NAME)
                    WebViewCompat.setProfile(this, INCOGNITO_PROFILE_NAME)
                } catch (_: Exception) {
                }
            }
            visibility = View.GONE
            importantForAutofill = if (isIncognito) {
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            } else {
                View.IMPORTANT_FOR_AUTOFILL_YES
            }
            addJavascriptInterface(MediaJsBridge(tabId), MediaBridge.JS_INTERFACE_NAME)
            addJavascriptInterface(DownloadJsBridge(), "ArchDownloadBridge")
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = true
            if (isIncognito) {
                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                @Suppress("DEPRECATION")
                settings.saveFormData = false
            }
            val initialUrl = activity.findTabById(tabId)?.url
                ?: activity.state.findFavoriteByTabId(tabId)?.effectiveUrl
            if (!initialUrl.isNullOrBlank()) tabPageUrls[tabId] = initialUrl
            settings.textZoom = activity.state.effectiveTextZoomForUrl(initialUrl)
            if (activity.state.isDesktopModeForUrl(initialUrl)) {
                settings.userAgentString = DESKTOP_USER_AGENT
            }
            if (Build.VERSION.SDK_INT >= 33) {
                settings.isAlgorithmicDarkeningAllowed = activity.state.darkMode
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.setWebAuthenticationSupport(
                    settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                )
            }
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
        if (isIncognito) incognitoTabIds += tabId
        evictOld(keepId = tabId)
        return wv
    }

    private fun buildWebViewClient(tabId: Long): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean = activity.handleExternalScheme(request.url.toString())

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            val pageUrl = tabPageUrls[tabId]
            if (activity.state.isAdBlockEnabledForUrl(pageUrl) && !request.isForMainFrame) {
                val uri = request.url
                if (AdBlocker.shouldBlockRequest(uri.toString(), uri.host, uri.path)) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                    )
                }
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            tabPageUrls[tabId] = url
            activity.applyTextZoomForWebView(view, url)
            activity.applyDesktopModeForWebView(view, url)
            injectScripts(view, url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            tabPageUrls[tabId] = url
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
            val html = WebErrorPage.buildHtml(failingUrl, code, error.description?.toString().orEmpty())
            view.loadDataWithBaseURL(failingUrl, html, "text/html", "UTF-8", failingUrl)
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            if (activeMediaTabId == tabId) stopBackgroundMedia()
            pool.remove(tabId)
            suppressHistoryTabs.remove(tabId)
            container.removeView(view)
            try { view.destroy() } catch (_: Exception) {}
            val isActive = activity.isStateInitialized() && activity.state.activeDisplayTabId() == tabId
            val reloadUrl = if (activity.isStateInitialized()) {
                activity.findTabById(tabId)?.url ?: activity.state.findFavoriteByTabId(tabId)?.effectiveUrl
            } else null
            if (isActive && !reloadUrl.isNullOrBlank() && !isNewTabUrl(reloadUrl)) {
                val fresh = acquire(tabId)
                activity.webView = fresh
                fresh.visibility = View.VISIBLE
                fresh.onResume()
                fresh.loadUrl(reloadUrl)
                Toast.makeText(activity, "ページを復帰しました", Toast.LENGTH_SHORT).show()
            }
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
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
            val isIncognito = tab?.incognito == true
            if (suppressHistoryTabs.remove(tabId) || activity.suppressNextHistory || isIncognito) {
                if (!isIncognito) activity.suppressNextHistory = false
            } else {
                val hTitle = view.title?.takeIf { it.isNotBlank() }
                    ?: (Uri.parse(url).host ?: url)
                activity.state.addHistory(hTitle, url, System.currentTimeMillis())
            }
            if (!isIncognito) activity.saveState()
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.refreshSidebarDynamic()
            }
        }
    }

    private fun injectScripts(view: WebView, url: String) {
        if (activity.state.isAdBlockEnabledForUrl(url) && AdBlocker.isYouTubeHost(Uri.parse(url).host)) {
            view.evaluateJavascript(AdBlocker.youtubeAdBlockScript, null)
        }
        if (activity.state.backgroundPlayback) {
            view.evaluateJavascript(MediaBridge.script, null)
        }
    }

    private fun buildWebChromeClient(tabId: Long): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (activity.state.activeDisplayTabId() == tabId) {
                activity.updatePageProgress(newProgress)
            }
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (!title.isNullOrBlank()) {
                val tab = activity.findTabById(tabId)
                val isIncognito = tab?.incognito == true
                if (tab != null) {
                    tab.title = title
                    if (!isIncognito) {
                        activity.state.history.firstOrNull()?.let { h ->
                            if (h.url == tab.url) h.title = title
                        }
                    }
                } else {
                    activity.state.findFavoriteByTabId(tabId)?.let { fav ->
                        fav.currentTitle = title
                        activity.state.history.firstOrNull()?.let { h ->
                            if (h.url == fav.effectiveUrl) h.title = title
                        }
                    }
                }
                if (!isIncognito) activity.saveState()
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
            if (activity.findTabById(tabId)?.incognito == true) return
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
            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            val newTab = TabData(
                activity.state.newId(), "about:blank", "新しいタブ",
                lastActiveTime = System.currentTimeMillis()
            )
            activity.state.activeFavoriteTabId = -1L
            activity.space.tabs += newTab
            activity.space.activeTabId = newTab.id
            val childWv = acquire(newTab.id)
            val prev = if (activity.isWebViewInitialized()) activity.webView else null
            if (prev != null && prev !== childWv) {
                prev.visibility = View.GONE
                if (!shouldKeepPlaying(prev)) prev.onPause()
            }
            activity.webView = childWv
            childWv.visibility = View.VISIBLE
            childWv.onResume()
            transport.webView = childWv
            resultMsg.sendToTarget()
            activity.saveState()
            activity.refreshSidebarDynamic()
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

    private fun evictOld(keepId: Long) {
        while (pool.size > maxPooledWebViews) {
            val oldest = pool.entries.firstOrNull {
                it.key != keepId && !(activity.state.backgroundPlayback && it.key == activeMediaTabId && activeMediaPlaying)
            } ?: break
            pool.remove(oldest.key)
            container.removeView(oldest.value)
            oldest.value.onPause()
            oldest.value.destroy()
        }
    }

    fun destroy(tabId: Long) {
        if (activeMediaTabId == tabId) stopBackgroundMedia()
        val wasIncognito = incognitoTabIds.remove(tabId)
        val wv = pool.remove(tabId)
        tabPageUrls.remove(tabId)
        suppressHistoryTabs.remove(tabId)
        if (wv != null) {
            container.removeView(wv)
            if (wasIncognito) {
                try {
                    wv.clearHistory()
                    wv.clearCache(true)
                    wv.clearFormData()
                } catch (_: Exception) {
                }
            }
            wv.onPause()
            wv.destroy()
        }
        if (wasIncognito && incognitoTabIds.isEmpty()) {
            purgeIncognitoProfile()
        }
    }

    fun destroyAll() {
        val hadIncognito = incognitoTabIds.isNotEmpty()
        for ((id, wv) in pool) {
            container.removeView(wv)
            if (id in incognitoTabIds) {
                try {
                    wv.clearHistory()
                    wv.clearCache(true)
                    wv.clearFormData()
                } catch (_: Exception) {
                }
            }
            wv.destroy()
        }
        pool.clear()
        tabPageUrls.clear()
        suppressHistoryTabs.clear()
        incognitoTabIds.clear()
        if (hadIncognito) {
            purgeIncognitoProfile()
        }
    }

    /** Switch visible WebView to a persistent global Favorite tab without disturbing space tabs. */
    fun showFavorite(fav: FavoriteData, quietInitialLoad: Boolean = false) {
        if (activity.isReaderModeShown()) activity.hideReaderMode()
        if (activity.isFindInPageShown()) activity.hideFindInPage()
        activity.hideCommandBar()
        val alreadyPooled = pool.containsKey(fav.tabId)
        val prev = if (activity.isWebViewInitialized()) activity.webView else null
        val target = acquire(fav.tabId)
        if (prev != null && prev !== target) {
            (prev as? ArchWebView)?.cancelOverscroll?.invoke()
            prev.visibility = View.GONE
            if (!shouldKeepPlaying(prev)) {
                prev.onPause()
            }
        }
        activity.resetPullRefreshIndicatorImmediate()
        activity.webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        (target as? ArchWebView)?.cancelOverscroll?.invoke()
        target.translationX = 0f
        target.translationY = 0f
        target.alpha = 1f
        val loadUrl = fav.effectiveUrl
        val activeUrl = target.url?.takeIf { it.isNotBlank() } ?: loadUrl
        tabPageUrls[fav.tabId] = activeUrl
        activity.applyTextZoomForWebView(target, activeUrl)
        activity.applyDesktopModeForWebView(target, activeUrl)
        if (!alreadyPooled || target.url.isNullOrBlank() || isNewTabUrl(target.url)) {
            if (quietInitialLoad) suppressHistoryTabs += fav.tabId
            target.loadUrl(loadUrl)
        }
    }

    /** Switch visible WebView to [tab], preserving page state & history when pooled. */
    fun showTab(tab: TabData, quietInitialLoad: Boolean = true) {
        if (activity.isReaderModeShown()) activity.hideReaderMode()
        if (activity.isFindInPageShown()) activity.hideFindInPage()
        tab.lastActiveTime = System.currentTimeMillis()
        if (isNewTabUrl(tab.url)) {
            activity.resetPullRefreshIndicatorImmediate()
            if (activity.isWebViewInitialized()) {
                (activity.webView as? ArchWebView)?.cancelOverscroll?.invoke()
                activity.webView.visibility = View.GONE
                if (!shouldKeepPlaying(activity.webView)) {
                    activity.webView.onPause()
                }
            }
            activity.showCommandBar(autoFocus = false)
            return
        }
        activity.hideCommandBar()
        val alreadyPooled = pool.containsKey(tab.id)
        val prev = if (activity.isWebViewInitialized()) activity.webView else null
        val target = acquire(tab.id)
        if (prev != null && prev !== target) {
            (prev as? ArchWebView)?.cancelOverscroll?.invoke()
            prev.visibility = View.GONE
            if (!shouldKeepPlaying(prev)) {
                prev.onPause()
            }
        }
        activity.resetPullRefreshIndicatorImmediate()
        activity.webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        (target as? ArchWebView)?.cancelOverscroll?.invoke()
        target.translationX = 0f
        target.translationY = 0f
        target.alpha = 1f
        val activeUrl = target.url?.takeIf { it.isNotBlank() } ?: tab.url
        tabPageUrls[tab.id] = activeUrl
        activity.applyTextZoomForWebView(target, activeUrl)
        activity.applyDesktopModeForWebView(target, activeUrl)
        if (!alreadyPooled || target.url.isNullOrBlank() || isNewTabUrl(target.url)) {
            if (quietInitialLoad) suppressHistoryTabs += tab.id
            target.loadUrl(tab.url)
        }
    }
}
