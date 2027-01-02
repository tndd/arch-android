package ai.muse.archproto

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.util.Collections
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
    /** 別ウィンドウで開いたタブから、開いた元のタブへの対応。 */
    val popupOpeners = mutableMapOf<Long, Long>()
    private val suppressHistoryTabs = mutableSetOf<Long>()
    /** 読み込み中のタブと進捗（0〜99）。読み込み中でないタブは持たない。 */
    private val loadProgress = mutableMapOf<Long, Int>()
    private val scripts = DocumentScriptRegistry()
    private val renderCrashTracker = mutableMapOf<Long, Pair<Long, Int>>()
    private val tabStateStore = TabWebStateStore(activity.filesDir)
    internal val allowedHttpHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    internal val allowedSslHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    internal val pipMedia = PipMediaController(
        activity = activity,
        poolProvider = { poolReadOnlyView },
        pauseAllWebViewsAndTimers = ::pauseAllWebViewsAndTimers
    )
    internal val pageTone = PageToneController(
        pageLookForUrl = activity::pageLookForUrl,
        isWebViewAlive = { wv -> ownerOf(wv) != null && !activity.isDestroyed && !activity.isFinishing }
    )

    private inner class DownloadJsBridge {
        @JavascriptInterface
        fun onBlobData(token: String, dataUrl: String) {
            activity.runOnUiThread {
                activity.downloads.onBlobData(token, dataUrl)
            }
        }

        @JavascriptInterface
        fun onBlobError(token: String) {
            activity.runOnUiThread {
                activity.downloads.onBlobError(token)
            }
        }
    }

    private fun pauseAllWebViewsAndTimers() {
        for (wv in pool.values) wv.onPause()
        timerHost()?.pauseTimers()
    }

    /** タイマーの停止・再開は全 WebView 共通だが、破棄済みのインスタンスからは効かない。 */
    private fun timerHost(): WebView? {
        val current = if (activity.isWebViewInitialized()) activity.webView else null
        return current?.takeIf { ownerOf(it) != null } ?: poolReadOnlyView.values.firstOrNull()
    }

    fun applyBackgroundPlaybackSetting(enabled: Boolean) {
        for ((id, wv) in pool) {
            wv.settings.mediaPlaybackRequiresUserGesture = !enabled
            scripts.syncMediaScript(id, wv, enabled)
        }
        if (!enabled) {
            pipMedia.stopBackgroundMedia()
        } else {
            activity.updatePipParams()
        }
    }

    fun applyAdBlockSetting() {
        val enabled = activity.isStateInitialized() && activity.state.adBlock
        for ((id, wv) in poolReadOnlyView) {
            scripts.syncAdScript(id, wv, enabled)
        }
    }

    /** 全体・サイト別のページの明暗をプール内の全 WebView へ反映する。 */
    fun applyPageTones() {
        pageTone.applyAll(poolReadOnlyView) { id ->
            activity.findTabById(id)?.url ?: activity.state.findFavoriteByTabId(id)?.effectiveUrl
        }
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

    fun isTabLoading(tabId: Long): Boolean = tabId in loadProgress

    internal fun setTabLoading(tabId: Long, loading: Boolean) {
        if (loading == isTabLoading(tabId)) return
        if (loading) loadProgress[tabId] = 0 else loadProgress.remove(tabId)
        activity.refreshTabRow(tabId)
    }

    internal fun onTabProgress(tabId: Long, progress: Int) {
        if (progress >= 100) setTabLoading(tabId, false)
        else if (isTabLoading(tabId)) loadProgress[tabId] = progress
        if (activity.state.activeDisplayTabId() == tabId) activity.updatePageProgress(progress)
    }

    fun setPipVideoPresentation(enabled: Boolean, restoringAfterStop: Boolean = false) =
        pipMedia.setPipVideoPresentation(enabled, restoringAfterStop)

    fun syncActiveTabPipState(forceReportMedia: Boolean = false) =
        pipMedia.syncActiveTabPipState(forceReportMedia)

    fun onActivityStop(isChangingConfigurations: Boolean) =
        pipMedia.onActivityStop(isChangingConfigurations)

    fun onPipModeChanged(isInPip: Boolean, isChangingConfigurations: Boolean, hasFullscreenView: Boolean) =
        pipMedia.onPipModeChanged(isInPip, isChangingConfigurations, hasFullscreenView)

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
        if (!keepBgMedia) timerHost()?.pauseTimers()
    }

    fun onActivityResume() {
        pipMedia.onActivityResume()
        timerHost()?.resumeTimers()
        if (!activity.isWebViewInitialized()) return
        if (!activity.commandBarVisible && ownerOf(activity.webView) != null && activity.webView.visibility == View.VISIBLE) {
            activity.webView.onResume()
        }
        pipMedia.syncActiveTabPipState(forceReportMedia = true)
    }

    // WrongConstant は、androidx.webkit の注釈が WEB_AUTHENTICATION を許可値に含めないための誤検知。
    @SuppressLint("SetJavaScriptEnabled", "WrongConstant")
    fun acquire(tabId: Long): WebView {
        pool[tabId]?.let { return it }
        val bridgeToken = scripts.tokenFor(tabId)
        val wv = ArchWebView(
            context = PageToneContext(activity),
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
            pageTone.applyInitial(this, initialUrl)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.setWebAuthenticationSupport(
                    settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                )
            }
            scripts.registerInitial(
                tabId = tabId,
                wv = this,
                backgroundPlayback = activity.state.backgroundPlayback,
                adBlock = activity.isStateInitialized() && activity.state.adBlock
            )
            setDownloadListener { url, ua, cd, mime, _ ->
                handleDownload(this, ownerOf(this) ?: tabId, url, ua, cd, mime)
            }
            setOnLongClickListener { view ->
                val wvTarget = view as WebView
                val hit = wvTarget.hitTestResult
                val extra = hit.extra
                val sourceTabId = ownerOf(wvTarget) ?: tabId
                when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        if (!extra.isNullOrBlank()) {
                            activity.showLinkContextMenu(sourceTabId, extra, isImage = false)
                            true
                        } else false
                    }
                    WebView.HitTestResult.IMAGE_TYPE -> {
                        if (!extra.isNullOrBlank()) {
                            activity.showLinkContextMenu(sourceTabId, extra, isImage = true, imageUrl = extra)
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
                                    activity.showLinkContextMenu(sourceTabId, href, isImage = true, imageUrl = src)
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
            webViewClient = TabNavigationClient(activity, this@WebViewPoolManager, tabId)
            webChromeClient = TabChromeClient(activity, this@WebViewPoolManager, tabId)
        }
        activity.installPageGestures(wv)
        container.addView(wv, FrameLayout.LayoutParams(-1, -1))
        pool[tabId] = wv
        poolReadOnlyView[tabId] = wv
        evictOld(keepId = tabId)
        return wv
    }
    internal fun ownerOf(view: WebView?): Long? = poolReadOnlyView.entries.firstOrNull { it.value === view }?.key

    internal fun consumeHistorySuppression(tabId: Long) = suppressHistoryTabs.remove(tabId)

    internal fun recoverRenderer(tabId: Long, view: WebView) {
        // 破棄済みの通知が後から届いても、作り直した WebView には触れない。
        if (poolReadOnlyView[tabId] !== view) return
        // 新規タブ画面などでは、表示対象でないタブの WebView が現在の参照のままになっている。
        val wasCurrent = activity.isWebViewInitialized() && activity.webView === view
        pool.remove(tabId)
        poolReadOnlyView.remove(tabId)
        disposeWebView(tabId, view, clearNavSnapshots = false)
        val isActive = activity.isStateInitialized() && activity.state.activeDisplayTabId() == tabId
        val reloadUrl = if (activity.isStateInitialized()) {
            activity.findTabById(tabId)?.url ?: activity.state.findFavoriteByTabId(tabId)?.effectiveUrl
        } else null
        if (!isActive && wasCurrent) {
            // 読み込みは次にこのタブを表示するときに行う。
            activity.webView = acquire(tabId)
        }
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
    }

    internal fun injectScripts(view: WebView, url: String) {
        scripts.injectOnNavigation(
            tabId = ownerOf(view),
            wv = view,
            url = url,
            adBlock = activity.state.adBlock,
            backgroundPlayback = activity.state.backgroundPlayback
        )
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
        pageTone.onWebViewDisposed(wv)
        scripts.clearTab(tabId)
        suppressHistoryTabs.remove(tabId)
        loadProgress.remove(tabId)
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

    private fun handleDownload(
        source: WebView, tabId: Long, url: String, userAgent: String, contentDisposition: String, mimeType: String
    ) {
        fun start(webView: WebView) {
            if (url.startsWith("blob:", ignoreCase = true)) {
                activity.downloads.startBlobDownload(webView, url, contentDisposition, mimeType)
            } else {
                activity.downloads.startDownload(url, userAgent, contentDisposition, mimeType)
            }
        }
        // ページを一度も表示していない別ウィンドウは、ダウンロード専用なので閉じる。
        val openerId = popupOpeners.remove(tabId)
        if (openerId == null || source.copyBackForwardList().size > 0) {
            start(source)
            return
        }
        // WebView 自身のコールバック内では破棄しない。
        source.post {
            activity.closeDownloadPopup(tabId, openerId)
            start(pool[openerId] ?: activity.webView)
        }
    }

    fun destroy(tabId: Long) {
        popupOpeners.remove(tabId)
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
            scripts.clearTab(tabId)
            suppressHistoryTabs.remove(tabId)
            loadProgress.remove(tabId)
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
        pageTone.shutdown()
        scripts.clearAll()
        for (wv in pool.values) {
            (wv as? ArchWebView)?.cancelPipRestore()
            container.removeView(wv)
            try { wv.onPause() } catch (_: Exception) {}
            try { wv.destroy() } catch (_: Exception) {}
        }
        pool.clear()
        poolReadOnlyView.clear()
        renderCrashTracker.clear()
        suppressHistoryTabs.clear()
        loadProgress.clear()
    }

    /** 現在表示中の WebView を隠して必要に応じ休止する。 */
    fun hideActiveWebView() {
        if (!activity.isWebViewInitialized()) return
        leaveWebView(activity.webView)
    }

    /**
     * 表示中のタブから離れるときの唯一の経路。最終利用時刻を離れた時点に更新し、
     * バックグラウンド再生の対象でなければ休止する。
     */
    fun leaveWebView(view: WebView) {
        // 新規タブ画面の裏に残る非表示の WebView は、既に離れたタブなので時刻を更新しない。
        if (view.visibility == View.VISIBLE) {
            ownerOf(view)?.let { activity.findTabById(it) }?.lastActiveTime = System.currentTimeMillis()
        }
        view.visibility = View.GONE
        if (!pipMedia.shouldKeepPlaying(view)) view.onPause()
    }

    /** 表示する WebView を統一手順で切り替え、変形状態や休止状態を揃える。 */
    fun switchVisibleWebView(target: WebView, resetTransform: Boolean = true) {
        val prev = if (activity.isWebViewInitialized()) activity.webView else null
        if (prev != null && prev !== target) leaveWebView(prev)
        activity.webView = target
        target.animate().cancel()
        (target as? ArchWebView)?.resetPipTransform()
        target.visibility = View.VISIBLE
        target.onResume()
        if (resetTransform) {
            target.translationX = 0f
            target.alpha = 1f
        }
        activity.showTabProgress(ownerOf(target)?.let(loadProgress::get))
        activity.probeWebSystemBarColors(target)
        pageTone.onTabShown(target)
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
        if (activity.readerMode.isReaderModeShown()) activity.readerMode.hideReaderMode()
        if (activity.isFindInPageShown()) activity.hideFindInPage()
        if (activity.uiReady) activity.navGestureController.cleanupImmediate()
        activity.hideCommandBar(syncPip = false)
        val alreadyPooled = pool.containsKey(tabId)
        val target = acquire(tabId)
        var restoredFromBundle = false
        if (!alreadyPooled && !forceLoadIfUrlDiffers && !isNewTabUrl(url)) {
            restoredFromBundle = tabStateStore.restore(tabId, target, url)
        }
        activity.resetPullRefreshIndicatorImmediate()
        switchVisibleWebView(target)
        // 新しく用意した WebView は復元中のページではなく、これから開く URL の設定に合わせる。
        val activeUrl = if (forceLoadIfUrlDiffers || !alreadyPooled) url else (target.url?.takeIf { it.isNotBlank() } ?: url)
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
        } else if (restoredFromBundle) {
            // 復元に伴う再読み込みは新しい訪問ではない。
            suppressHistoryTabs += tabId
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
            activity.hideWebErrorOverlay()
            if (activity.readerMode.isReaderModeShown()) activity.readerMode.hideReaderMode()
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
