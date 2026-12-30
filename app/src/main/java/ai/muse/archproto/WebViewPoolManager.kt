package ai.muse.archproto

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.CookieManager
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
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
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
    private val suppressHistoryTabs = mutableSetOf<Long>()
    private val mediaDocStartScripts = mutableMapOf<Long, ScriptHandler>()
    private var activeMediaTabId: Long = -1L
    private data class PipTarget(val tabId: Long, val view: WebView, val mediaId: String)
    private var pipTarget: PipTarget? = null
    private var guardedView: WebView? = null
    private var activeMediaId = ""
    private var activeMediaPlaying: Boolean = false
    private var activeMediaLastPlayMs: Long = 0L
    private var videoBounds: Rect? = null
    private var activeVideoWidth: Int = 0
    private var activeVideoHeight: Int = 0
    private var lastMediaTitle: String = ""
    private var lastMediaArtist: String = ""
    private var lastMediaArtwork: String = ""
    private var lastMediaPosMs: Long = 0L
    private var lastMediaDurMs: Long = 0L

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

    private inner class MediaJsBridge(private val tabId: Long, private val owner: WebView) {
        @JavascriptInterface
        fun onVideoBounds(left: Double, top: Double, right: Double, bottom: Double) {
            activity.runOnUiThread {
                if (activeMediaTabId != tabId || activity.isInPictureInPictureMode) return@runOnUiThread
                val view = pool[tabId]?.takeIf { it === owner } ?: return@runOnUiThread
                if ((view as? ArchWebView)?.isPipTransformed == true) return@runOnUiThread
                if (activeVideoWidth <= 0 || !view.isShown || !listOf(left, top, right, bottom).all { it.isFinite() }) return@runOnUiThread
                val rect = Rect(
                    (left * view.width).toInt(), (top * view.height).toInt(),
                    (right * view.width).toInt(), (bottom * view.height).toInt()
                )
                if (!rect.intersect(0, 0, view.width, view.height)) return@runOnUiThread
                // レターボックスを除いて PiP の縦横比に揃える。
                val (w, h) = activeVideoAspectRatioPair()
                val width = minOf(rect.width(), rect.height() * w / h)
                val height = minOf(rect.height(), rect.width() * h / w)
                if (width < 2 || height < 2) return@runOnUiThread
                rect.inset((rect.width() - width) / 2, (rect.height() - height) / 2)
                val location = IntArray(2)
                view.getLocationInWindow(location)
                rect.offset(location[0], location[1])
                if (rect != videoBounds) {
                    videoBounds = rect
                    activity.updatePipParams()
                }
            }
        }

        @JavascriptInterface
        fun onMediaState(
            hasMedia: Boolean,
            playing: Boolean,
            title: String,
            artist: String,
            artworkUrl: String,
            posSec: Long,
            durSec: Long,
            videoWidth: Int,
            videoHeight: Int,
            mediaId: String
        ) {
            activity.runOnUiThread {
                if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) {
                    if (activeMediaTabId == tabId) stopBackgroundMedia()
                    return@runOnUiThread
                }
                if (pool[tabId] !== owner) return@runOnUiThread
                // 他のフレームの停止や広告の再生で、表示中の主動画を上書きしない。
                if (activeMediaTabId == tabId && mediaId != activeMediaId) {
                    if (!playing || !hasMedia) return@runOnUiThread
                    if (mediaId.startsWith("child:") && activeMediaId.startsWith("top:") &&
                        activeMediaPlaying && activeVideoWidth > 0) return@runOnUiThread
                }
                if (hasMedia && playing) {
                    val displayId = activity.state.activeDisplayTabId()
                    val visibleVideoAlreadyPlaying = displayId != null &&
                        displayId != tabId &&
                        activeMediaTabId == displayId &&
                        activeMediaPlaying &&
                        activeVideoWidth > 0 &&
                        activeVideoHeight > 0
                    if (visibleVideoAlreadyPlaying) return@runOnUiThread
                    if (activeMediaId != mediaId || videoWidth == 0) videoBounds = null
                    if (activeMediaTabId != tabId) clearBackgroundGuard()
                    activeMediaId = mediaId
                    activeMediaTabId = tabId
                    activeMediaPlaying = true
                    activeMediaLastPlayMs = System.currentTimeMillis()
                    activeVideoWidth = videoWidth
                    activeVideoHeight = videoHeight
                    lastMediaTitle = title
                    lastMediaArtist = artist
                    lastMediaArtwork = artworkUrl
                    lastMediaPosMs = posSec * 1000L
                    lastMediaDurMs = durSec * 1000L
                    activity.ensureNotificationPermissionForMedia()
                    MediaPlaybackService.update(
                        activity,
                        title = title,
                        artist = artist,
                        artworkUrl = artworkUrl,
                        playing = true,
                        positionMs = lastMediaPosMs,
                        durationMs = lastMediaDurMs
                    )
                    activity.updatePipParams()
                } else if (activeMediaTabId == tabId) {
                    if (hasMedia) {
                        activeMediaPlaying = false
                        activeVideoWidth = videoWidth
                        activeVideoHeight = videoHeight
                        lastMediaTitle = title
                        lastMediaArtist = artist
                        lastMediaArtwork = artworkUrl
                        lastMediaPosMs = posSec * 1000L
                        lastMediaDurMs = durSec * 1000L
                        MediaPlaybackService.update(
                            activity,
                            title = title,
                            artist = artist,
                            artworkUrl = artworkUrl,
                            playing = false,
                            positionMs = lastMediaPosMs,
                            durationMs = lastMediaDurMs
                        )
                        activity.updatePipParams()
                    } else {
                        stopBackgroundMedia()
                    }
                }
            }
        }
    }

    private fun clearBackgroundGuard() {
        val view = guardedView ?: return
        guardedView = null
        if (view in pool.values) {
            view.evaluateJavascript("window.__archSetAppBackgrounded?.(false)", null)
        }
    }

    fun stopBackgroundMedia() {
        clearBackgroundGuard()
        videoBounds = null
        activeMediaTabId = -1L
        activeMediaId = ""
        activeMediaPlaying = false
        activeMediaLastPlayMs = 0L
        activeVideoWidth = 0
        activeVideoHeight = 0
        MediaPlaybackService.stop(activity)
        activity.updatePipParams()
    }

    fun repostMediaNotificationIfActive() {
        if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) return
        if (activeMediaTabId != -1L && (activeMediaPlaying || lastMediaTitle.isNotBlank())) {
            MediaPlaybackService.update(
                activity,
                title = lastMediaTitle,
                artist = lastMediaArtist,
                artworkUrl = lastMediaArtwork,
                playing = activeMediaPlaying,
                positionMs = lastMediaPosMs,
                durationMs = lastMediaDurMs
            )
        }
        val targetWv = pool[activeMediaTabId]
            ?: if (activity.isWebViewInitialized()) activity.webView else null
        targetWv?.evaluateJavascript(
            "window.__archForceReportMedia && window.__archForceReportMedia();",
            null
        )
    }

    fun applyBackgroundPlaybackSetting(enabled: Boolean) {
        for ((id, wv) in pool) {
            wv.settings.mediaPlaybackRequiresUserGesture = !enabled
            syncDocumentStartMediaScript(id, wv, enabled)
        }
        if (!enabled) {
            stopBackgroundMedia()
        } else {
            activity.updatePipParams()
        }
    }

    private fun syncDocumentStartMediaScript(tabId: Long, wv: WebView, enabled: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (enabled) {
            if (!mediaDocStartScripts.containsKey(tabId)) {
                try {
                    mediaDocStartScripts[tabId] = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        MediaBridge.script,
                        setOf("*")
                    )
                } catch (_: Exception) {
                }
            }
        } else {
            mediaDocStartScripts.remove(tabId)?.remove()
        }
    }

    fun dispatchMediaCommand(cmd: String) {
        val safeCmd = when {
            cmd in setOf("play", "pause", "toggle", "stop", "prev", "next") -> cmd
            cmd.startsWith("seek:") || cmd.startsWith("seekTo:") -> cmd.replace("'", "")
            else -> return
        }
        val targetWv = pipTarget?.view ?: pool[activeMediaTabId]
            ?: if (activity.isWebViewInitialized()) activity.webView else null
        targetWv?.evaluateJavascript(
            "window.__archMediaControl && window.__archMediaControl('$safeCmd');",
            null
        )
        if (safeCmd == "stop") stopBackgroundMedia()
    }

    private fun isWithinMediaGraceWindow(): Boolean =
        activeMediaLastPlayMs > 0L && (System.currentTimeMillis() - activeMediaLastPlayMs) < 15_000L

    fun isBackgroundMediaPlaying(): Boolean =
        activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            activeMediaTabId != -1L &&
            (activeMediaPlaying || isWithinMediaGraceWindow())

    fun canEnterPip(): Boolean {
        if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) return false
        if (activity.commandBarVisible) return false
        val activeId = activity.state.activeDisplayTabId() ?: return false
        return activeMediaTabId == activeId &&
            activeMediaPlaying &&
            activeVideoWidth > 0 &&
            activeVideoHeight > 0
    }

    fun isActiveMediaPlayingNow(): Boolean = activeMediaPlaying

    fun pipSourceRect(): Rect? = videoBounds?.takeIf { canEnterPip() }

    fun activeVideoAspectRatioPair(): Pair<Int, Int> =
        MediaPipAspectRatio.clampRationalPair(activeVideoWidth, activeVideoHeight)

    private fun currentPipTarget(): PipTarget? {
        if (!canEnterPip()) return null
        return PipTarget(activeMediaTabId, pool[activeMediaTabId] ?: return null, activeMediaId)
    }

    // OS の終了通知はレイアウト解除の後にも届く。開始時の動画だけを停止する。
    fun pipStopAction(): (() -> Unit)? {
        val target = pipTarget ?: currentPipTarget() ?: return null
        return {
            if (pool[target.tabId] === target.view) {
                val id = org.json.JSONObject.quote(target.mediaId)
                target.view.evaluateJavascript("window.__archMediaControl?.('stop', $id)", null)
                if (activeMediaTabId == target.tabId && activeMediaId == target.mediaId) {
                    stopBackgroundMedia()
                }
            }
        }
    }

    fun preparePipEnter() {
        val target = currentPipTarget() ?: return
        pipTarget = target
        target.view.evaluateJavascript("window.__archPreparePipEnter?.()", null)
    }

    fun setPipVideoPresentation(enabled: Boolean, restoringAfterStop: Boolean = false) {
        // OS の自動移行は preparePipEnter を通らない。解除時には再選択しない。
        val target = pipTarget ?: (if (enabled) currentPipTarget() else null) ?: return
        pipTarget = if (enabled) target else null
        if (pool[target.tabId] !== target.view) return
        val id = org.json.JSONObject.quote(target.mediaId)
        val script = "window.__archSetPipMode?.($enabled, $id)"
        val view = target.view
        if (view is ArchWebView && !enabled && restoringAfterStop) {
            view.restoreAfterPipDismiss(script)
        } else {
            if (enabled) (view as? ArchWebView)?.cancelPipRestore()
            view.evaluateJavascript(script, null)
        }
    }

    fun syncActiveTabPipState(forceReportMedia: Boolean = false) {
        activity.updatePipParams()
        if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) return
        if (activity.commandBarVisible || activity.isInPictureInPictureMode) return
        val activeId = activity.state.activeDisplayTabId() ?: return
        val targetWv = pool[activeId] ?: return
        val needsReport = forceReportMedia ||
            activeMediaTabId != activeId ||
            !activeMediaPlaying ||
            activeVideoWidth <= 0 ||
            activeVideoHeight <= 0
        if (needsReport) {
            targetWv.evaluateJavascript(
                "window.__archForceReportMedia && window.__archForceReportMedia();",
                null
            )
        }
    }

    fun pipDebugState(): String {
        val activeId = if (activity.isStateInitialized()) activity.state.activeDisplayTabId() else null
        val bgEnabled = activity.isStateInitialized() && activity.state.backgroundPlayback
        return "bg=$bgEnabled cmdBar=${activity.commandBarVisible} displayId=$activeId " +
            "mediaId=$activeMediaTabId playing=$activeMediaPlaying video=${activeVideoWidth}x${activeVideoHeight} " +
            "bounds=${videoBounds != null}"
    }

    fun shouldKeepPlaying(wv: WebView): Boolean {
        val id = pool.entries.firstOrNull { it.value === wv }?.key
        return activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            id == activeMediaTabId &&
            (activeMediaPlaying || isWithinMediaGraceWindow())
    }

    fun onActivityPause() {
        // 更新やプロセス終了に備え、全タブ共通の Cookie を UI スレッド外で保存する。
        if (pool.isNotEmpty()) {
            val cookies = CookieManager.getInstance()
            ForkJoinPool.commonPool().execute { cookies.flush() }
        }
        val inPip = activity.isInPictureInPictureMode
        val keepBgMedia = isBackgroundMediaPlaying() || inPip
        if (keepBgMedia && activeMediaTabId != -1L) {
            guardedView = pool[activeMediaTabId]
            guardedView?.evaluateJavascript(
                "window.__archSetAppBackgrounded && window.__archSetAppBackgrounded(true);",
                null
            )
        }
        for ((id, wv) in pool) {
            val isVisiblePipTarget = inPip && activity.isWebViewInitialized() && wv === activity.webView
            if ((!keepBgMedia || id != activeMediaTabId) && !isVisiblePipTarget) {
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
        clearBackgroundGuard()
        if (!activity.commandBarVisible && activity.webView.visibility == View.VISIBLE) {
            activity.webView.onResume()
        }
        syncActiveTabPipState(forceReportMedia = true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun acquire(tabId: Long): WebView {
        pool[tabId]?.let { return it }
        val wv = ArchWebView(activity) {
            activity.isStateInitialized() &&
                activity.state.backgroundPlayback &&
                activeMediaTabId == tabId &&
                (activeMediaPlaying || isWithinMediaGraceWindow())
        }.apply {
            visibility = View.GONE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            addJavascriptInterface(MediaJsBridge(tabId, this), MediaBridge.JS_INTERFACE_NAME)
            addJavascriptInterface(DownloadJsBridge(), "ArchDownloadBridge")
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = !activity.state.backgroundPlayback
            val initialUrl = activity.findTabById(tabId)?.url
                ?: activity.state.findFavoriteByTabId(tabId)?.effectiveUrl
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
            syncDocumentStartMediaScript(tabId, this, activity.state.backgroundPlayback)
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
                if (activity.isNavGestureControllerInitialized()) {
                    activity.navGestureController.captureCurrentPage(tabId, view)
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
            if (activity.state.adBlock && !request.isForMainFrame) {
                val uri = request.url
                if (AdBlocker.shouldBlockRequest(uri.toString(), uri.host, uri.path)) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                    )
                }
            }
            return (activity.application as? WebResourceProvider)?.intercept(tabId, request)
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (pipTarget?.view === view) pipTarget = null
            if (activeMediaTabId == tabId) {
                videoBounds = null
                activeVideoWidth = 0
                activeVideoHeight = 0
                activity.updatePipParams()
            }
            if (activity.isNavGestureControllerInitialized()) {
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
            releaseWebView(tabId, view)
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
            }
            view.postDelayed({
                if (!activity.isDestroyed &&
                    activity.isNavGestureControllerInitialized() &&
                    pool[tabId] === view
                ) {
                    activity.navGestureController.captureCurrentPage(tabId, view)
                }
            }, 260L)
        }
    }

    private fun injectScripts(view: WebView, url: String) {
        if (activity.state.adBlock && AdBlocker.isYouTubeHost(Uri.parse(url).host)) {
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
                if (tab != null) {
                    tab.title = title
                    activity.state.history.firstOrNull()?.let { h ->
                        if (h.url == tab.url) h.title = title
                    }
                } else {
                    activity.state.findFavoriteByTabId(tabId)?.let { fav ->
                        fav.currentTitle = title
                        activity.state.history.firstOrNull()?.let { h ->
                            if (h.url == fav.effectiveUrl) h.title = title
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
            val prev = if (activity.isWebViewInitialized()) activity.webView else null
            if (prev != null && prev !== childWv) {
                prev.visibility = View.GONE
                if (!shouldKeepPlaying(prev)) prev.onPause()
            }
            activity.resetPullRefreshIndicatorImmediate()
            activity.webView = childWv
            childWv.visibility = View.VISIBLE
            childWv.onResume()
            childWv.translationX = 0f
            childWv.alpha = 1f
            transport.webView = childWv
            resultMsg.sendToTarget()
            activity.saveState()
            activity.refreshSidebarDynamic()
            syncActiveTabPipState(forceReportMedia = false)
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
    private fun releaseWebView(
        tabId: Long,
        view: WebView,
        removeFromPool: Boolean = true,
        clearNavSnapshots: Boolean = true,
        stopMediaIfActive: Boolean = true
    ) {
        if (pipTarget?.tabId == tabId || pipTarget?.view === view) pipTarget = null
        if (guardedView === view) guardedView = null
        if (stopMediaIfActive && activeMediaTabId == tabId) stopBackgroundMedia()
        if (clearNavSnapshots && activity.isNavGestureControllerInitialized()) {
            activity.navGestureController.clearTab(tabId)
        }
        try {
            mediaDocStartScripts.remove(tabId)?.remove()
        } catch (_: Exception) {
        }
        if (removeFromPool && pool[tabId] === view) {
            pool.remove(tabId)
        }
        suppressHistoryTabs.remove(tabId)
        container.removeView(view)
        try { view.onPause() } catch (_: Exception) {}
        try { view.destroy() } catch (_: Exception) {}
    }

    private fun evictOld(keepId: Long) {
        while (pool.size > maxPooledWebViews) {
            val oldest = pool.entries.firstOrNull {
                it.key != keepId && it.key != pipTarget?.tabId &&
                    !(activity.state.backgroundPlayback && it.key == activeMediaTabId && activeMediaPlaying)
            } ?: break
            releaseWebView(oldest.key, oldest.value)
        }
    }

    fun destroy(tabId: Long) {
        val wv = pool[tabId]
        if (wv != null) {
            releaseWebView(tabId, wv)
            return
        }
        if (pipTarget?.tabId == tabId) pipTarget = null
        if (activeMediaTabId == tabId) stopBackgroundMedia()
        if (activity.isNavGestureControllerInitialized()) activity.navGestureController.clearTab(tabId)
        try { mediaDocStartScripts.remove(tabId)?.remove() } catch (_: Exception) {}
        suppressHistoryTabs.remove(tabId)
    }

    fun destroyAll() {
        val entries = pool.entries.toList()
        pool.clear()
        for ((id, wv) in entries) {
            releaseWebView(
                tabId = id,
                view = wv,
                removeFromPool = false,
                clearNavSnapshots = false,
                stopMediaIfActive = false
            )
        }
        pipTarget = null
        guardedView = null
        for (handler in mediaDocStartScripts.values) {
            try { handler.remove() } catch (_: Exception) {}
        }
        mediaDocStartScripts.clear()
        suppressHistoryTabs.clear()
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
        if (activity.isReaderModeShown()) activity.hideReaderMode()
        if (activity.isFindInPageShown()) activity.hideFindInPage()
        if (activity.isNavGestureControllerInitialized()) activity.navGestureController.cleanupImmediate()
        activity.hideCommandBar(syncPip = false)
        val alreadyPooled = pool.containsKey(tabId)
        val prev = if (activity.isWebViewInitialized()) activity.webView else null
        val target = acquire(tabId)
        if (prev != null && prev !== target) {
            prev.visibility = View.GONE
            if (!shouldKeepPlaying(prev)) {
                prev.onPause()
            }
        }
        activity.resetPullRefreshIndicatorImmediate()
        activity.webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        target.translationX = 0f
        target.alpha = 1f
        val activeUrl = if (forceLoadIfUrlDiffers) url else (target.url?.takeIf { it.isNotBlank() } ?: url)
        activity.applyTextZoomForWebView(target, activeUrl)
        activity.applyDesktopModeForWebView(target, activeUrl)
        val shouldLoad = if (forceLoadIfUrlDiffers) {
            !alreadyPooled || target.url != url
        } else {
            !alreadyPooled || target.url.isNullOrBlank() || isNewTabUrl(target.url)
        }
        if (shouldLoad) {
            if (quietInitialLoad) suppressHistoryTabs += tabId
            target.loadUrl(url)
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
            if (activity.isWebViewInitialized()) {
                activity.webView.visibility = View.GONE
                if (!shouldKeepPlaying(activity.webView)) {
                    activity.webView.onPause()
                }
            }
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
