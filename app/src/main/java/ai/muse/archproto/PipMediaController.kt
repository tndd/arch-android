package ai.muse.archproto

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView

private const val MEDIA_GRACE_MS = 15_000L

/**
 * バックグラウンド再生・メディア通知・PiP セッションおよびライフサイクル遷移を管理する。
 */
internal class PipMediaController(
    private val activity: MainActivity,
    private val poolProvider: () -> Map<Long, WebView>,
    private val pauseAllWebViewsAndTimers: () -> Unit
) {
    val lifecycle = PipLifecycleState()

    private data class PipTarget(val tabId: Long, val view: WebView, val mediaId: String)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pipTarget: PipTarget? = null
    private var lastExitedPipView: ArchWebView? = null
    private var pendingRestoreToken: Long = 0L
    private var restoreTokenSeq: Long = 1L
    private var guardedView: WebView? = null
    private var stopOnPipDismiss: (() -> Unit)? = null

    var activeMediaTabId: Long = -1L
        private set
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

    val pipTargetTabId: Long? get() = pipTarget?.tabId

    fun createJsBridge(tabId: Long, owner: WebView, bridgeToken: String): MediaJsBridge =
        MediaJsBridge(tabId, owner, bridgeToken)

    inner class MediaJsBridge(
        private val tabId: Long,
        private val owner: WebView,
        private val expectedToken: String
    ) {
        @JavascriptInterface
        fun onVideoBoundsAuth(token: String, left: Double, top: Double, right: Double, bottom: Double) {
            if (token != expectedToken) return
            activity.runOnUiThread {
                if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) return@runOnUiThread
                if (activeMediaTabId != tabId || activity.isInPictureInPictureMode) return@runOnUiThread
                val view = poolProvider()[tabId]?.takeIf { it === owner } ?: return@runOnUiThread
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
        fun onPipLayoutRestoredAuth(token: String, restoreToken: Long) {
            if (token != expectedToken) return
            activity.runOnUiThread {
                if (poolProvider()[tabId] !== owner) return@runOnUiThread
                if (pendingRestoreToken == restoreToken) pendingRestoreToken = 0L
                (owner as? ArchWebView)?.markPipLayoutRestored(restoreToken)
            }
        }

        @JavascriptInterface
        fun onMediaStateAuth(
            token: String,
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
            if (token != expectedToken) return
            activity.runOnUiThread {
                if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) {
                    if (activeMediaTabId == tabId) stopBackgroundMedia()
                    return@runOnUiThread
                }
                if (poolProvider()[tabId] !== owner) return@runOnUiThread
                // 他のフレームの停止や広告の再生で、表示中の主動画を上書きしない。
                if (activeMediaTabId == tabId && mediaId != activeMediaId) {
                    if (!playing || !hasMedia) return@runOnUiThread
                    if (mediaId.startsWith("child:") && activeMediaId.startsWith("top:") &&
                        activeMediaPlaying && activeVideoWidth > 0) return@runOnUiThread
                }
                if (hasMedia && playing) {
                    cancelDeferredStop()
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
                    notifySidebarMediaIndicator()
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
                        notifySidebarMediaIndicator()
                    } else {
                        stopAfterTrackSwitchGrace()
                    }
                }
            }
        }
    }

    private fun clearBackgroundGuard() {
        val view = guardedView ?: return
        guardedView = null
        if (view in poolProvider().values) {
            view.evaluateJavascript(MediaBridge.setAppBackgroundedJs(false), null)
        }
    }

    private fun pauseBackgroundWebViewsIfIdle() {
        if (lifecycle.shouldPauseBackgroundWebViews() && !isBackgroundMediaPlaying()) {
            pauseAllWebViewsAndTimers()
        }
    }

    private val deferredStop = Runnable { stopBackgroundMedia() }

    /**
     * 曲の差し替えでは一瞬「メディアなし」になる。バックグラウンドでここで止めると、
     * JS タイマーが止まって次の曲が始まらず、前面サービスも起動し直せないため少し待つ。
     */
    private fun stopAfterTrackSwitchGrace() {
        if (!lifecycle.isStopped) {
            stopBackgroundMedia()
            return
        }
        activeMediaPlaying = false
        activeMediaLastPlayMs = System.currentTimeMillis()
        cancelDeferredStop()
        mainHandler.postDelayed(deferredStop, MEDIA_GRACE_MS)
    }

    private fun cancelDeferredStop() = mainHandler.removeCallbacks(deferredStop)

    fun stopBackgroundMedia(pauseIdleWebViews: Boolean = true) {
        cancelDeferredStop()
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
        notifySidebarMediaIndicator()
        if (pauseIdleWebViews) pauseBackgroundWebViewsIfIdle()
    }

    private fun notifySidebarMediaIndicator() {
        if (!activity.uiReady || !activity.sidebarOpen || activity.sidebarInteractionBusy || activity.openSwipeView != null) return
        activity.rebuildPinned()
        activity.rebuildTabList()
    }

    fun isTabPlayingMedia(tabId: Long): Boolean =
        activeMediaTabId == tabId && activeMediaPlaying

    fun toggleMediaForTab(tabId: Long) {
        val targetWv = poolProvider()[tabId] ?: return
        val js = MediaBridge.mediaControlJs("toggle") ?: return
        targetWv.evaluateJavascript(js, null)
        if (activeMediaTabId == tabId && activeMediaPlaying) {
            activeMediaPlaying = false
            notifySidebarMediaIndicator()
        }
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
        val targetWv = poolProvider()[activeMediaTabId]
            ?: if (activity.isWebViewInitialized()) activity.webView else null
        targetWv?.evaluateJavascript(MediaBridge.forceReportMediaJs(), null)
    }

    fun dispatchMediaCommand(cmd: String) {
        val js = MediaBridge.mediaControlJs(cmd) ?: return
        val targetWv = pipTarget?.view
            ?: (if (activeMediaTabId != -1L) poolProvider()[activeMediaTabId] else null)
        if (cmd == "stop") {
            stopBackgroundMedia(pauseIdleWebViews = false)
            if (targetWv != null) {
                targetWv.evaluateJavascript(js) {
                    pauseBackgroundWebViewsIfIdle()
                }
            } else {
                pauseBackgroundWebViewsIfIdle()
            }
        } else {
            targetWv?.evaluateJavascript(js, null)
        }
    }

    private fun isWithinMediaGraceWindow(): Boolean =
        activeMediaLastPlayMs > 0L && (System.currentTimeMillis() - activeMediaLastPlayMs) < MEDIA_GRACE_MS

    fun isBackgroundMediaPlaying(): Boolean =
        activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            activeMediaTabId != -1L &&
            (activeMediaPlaying || isWithinMediaGraceWindow())

    fun shouldKeepVisibleInBackground(tabId: Long): Boolean =
        activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            activeMediaTabId == tabId &&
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
        return PipTarget(activeMediaTabId, poolProvider()[activeMediaTabId] ?: return null, activeMediaId)
    }

    private fun currentFallbackPipView(): ArchWebView? {
        val active = if (activity.isWebViewInitialized()) activity.webView as? ArchWebView else null
        if (active != null && active.isPipTransformed) return active
        return poolProvider().values.firstOrNull { (it as? ArchWebView)?.isPipTransformed == true } as? ArchWebView
    }

    // OS の終了通知はレイアウト解除の後にも届く。開始時の動画だけを停止する。
    fun pipStopAction(): (() -> Unit)? {
        val target = pipTarget ?: currentPipTarget() ?: return null
        return {
            val pool = poolProvider()
            val matchesActive = activeMediaTabId == target.tabId && activeMediaId == target.mediaId
            if (pool[target.tabId] === target.view) {
                val js = MediaBridge.mediaControlJs("stop", target.mediaId)
                if (matchesActive) stopBackgroundMedia(pauseIdleWebViews = false)
                if (js != null) {
                    target.view.evaluateJavascript(js) {
                        pauseBackgroundWebViewsIfIdle()
                    }
                } else {
                    pauseBackgroundWebViewsIfIdle()
                }
            } else if (matchesActive) {
                stopBackgroundMedia(pauseIdleWebViews = true)
            }
        }
    }

    fun preparePipEnter() {
        val target = currentPipTarget() ?: return
        pipTarget = target
        target.view.evaluateJavascript(MediaBridge.preparePipEnterJs(), null)
    }

    fun setPipVideoPresentation(enabled: Boolean, restoringAfterStop: Boolean = false) {
        val pool = poolProvider()
        // OS の自動移行は preparePipEnter を通らない。解除時には再選択しない。
        val target = pipTarget ?: (if (enabled) currentPipTarget() else null)
        if (enabled) {
            if (target == null) return
            pipTarget = target
            lastExitedPipView = null
            pendingRestoreToken = 0L
            if (pool[target.tabId] !== target.view) return
            (target.view as? ArchWebView)?.cancelPipRestore()
            target.view.evaluateJavascript(MediaBridge.setPipModeJs(true, target.mediaId), null)
            return
        }

        pipTarget = null
        val view = target?.view?.takeIf { pool[target.tabId] === it }
            ?: currentFallbackPipView()
            ?: return
        val mediaId = target?.mediaId.orEmpty()
        val archView = view as? ArchWebView
        archView?.resetPipTransform()
        val token = restoreTokenSeq++
        val script = MediaBridge.setPipModeJs(false, mediaId, restoreToken = token)
        if (archView != null && restoringAfterStop) {
            lastExitedPipView = archView
            pendingRestoreToken = token
            archView.restoreAfterPipDismiss(script, restoreToken = token) {
                if (pendingRestoreToken == token && !archView.isRestoringAfterPip) {
                    pendingRestoreToken = 0L
                }
            }
        } else {
            lastExitedPipView = archView
            pendingRestoreToken = token
            view.evaluateJavascript(script) { raw ->
                if (raw != "\"pending\"" && pendingRestoreToken == token) {
                    pendingRestoreToken = 0L
                }
            }
        }
    }

    fun onActivityStart() {
        lifecycle.onStart()
    }

    fun onActivityResume() {
        lifecycle.onResume()
        if (!activity.isInPictureInPictureMode) {
            stopOnPipDismiss = null
            lastExitedPipView = null
            pendingRestoreToken = 0L
        }
        clearBackgroundGuard()
    }

    fun onActivityPause(): Boolean {
        lifecycle.onPause()
        val inPip = activity.isInPictureInPictureMode
        val keepBgMedia = isBackgroundMediaPlaying() || inPip
        if (keepBgMedia && activeMediaTabId != -1L) {
            guardedView = poolProvider()[activeMediaTabId]
            guardedView?.evaluateJavascript(MediaBridge.setAppBackgroundedJs(true), null)
        }
        return keepBgMedia
    }

    fun onActivityStop(isChangingConfigurations: Boolean) {
        val action = lifecycle.onStop(isChangingConfigurations)
        if (action.shouldMaskRestore) {
            val view = lastExitedPipView?.takeIf { it in poolProvider().values }
            view?.maskUntilNextFrame(pendingRestoreToken)
        }
        if (action.shouldStopDismissedMedia) {
            invokeStopOnPipDismiss()
        }
    }

    fun onPipModeChanged(isInPip: Boolean, isChangingConfigurations: Boolean, hasFullscreenView: Boolean) {
        if (isInPip) {
            lifecycle.onEnterPip()
            if (!hasFullscreenView) setPipVideoPresentation(true)
            stopOnPipDismiss = pipStopAction()
        } else {
            val action = lifecycle.onExitPip(isChangingConfigurations)
            setPipVideoPresentation(false, restoringAfterStop = action.shouldMaskRestore)
            if (action.shouldStopDismissedMedia) {
                invokeStopOnPipDismiss()
            }
        }
    }

    fun detachStopOnPipDismiss(): (() -> Unit)? = stopOnPipDismiss.also { stopOnPipDismiss = null }

    fun restoreStopOnPipDismiss(action: (() -> Unit)?) {
        stopOnPipDismiss = action
    }

    fun invokeStopOnPipDismiss() {
        stopOnPipDismiss?.invoke()
        stopOnPipDismiss = null
    }

    fun syncActiveTabPipState(forceReportMedia: Boolean = false) {
        activity.updatePipParams()
        if (!activity.isStateInitialized() || !activity.state.backgroundPlayback) return
        if (activity.commandBarVisible || activity.isInPictureInPictureMode) return
        val activeId = activity.state.activeDisplayTabId() ?: return
        val targetWv = poolProvider()[activeId] ?: return
        val needsReport = forceReportMedia ||
            activeMediaTabId != activeId ||
            !activeMediaPlaying ||
            activeVideoWidth <= 0 ||
            activeVideoHeight <= 0
        if (needsReport) {
            targetWv.evaluateJavascript(MediaBridge.forceReportMediaJs(), null)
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
        val id = poolProvider().entries.firstOrNull { it.value === wv }?.key
        return activity.isStateInitialized() &&
            activity.state.backgroundPlayback &&
            id == activeMediaTabId &&
            (activeMediaPlaying || isWithinMediaGraceWindow())
    }

    fun isProtectedFromEviction(tabId: Long): Boolean =
        tabId == pipTarget?.tabId ||
            (activity.isStateInitialized() &&
                activity.state.backgroundPlayback &&
                tabId == activeMediaTabId &&
                activeMediaPlaying)

    fun onTabPageStarted(tabId: Long, view: WebView) {
        if (pipTarget?.view === view) pipTarget = null
        // ページ遷移で旧ドキュメントが破棄されると rAF 通知が届かないため覆い待ちを解除する。
        (view as? ArchWebView)?.markPipLayoutRestored(0L)
        if (activeMediaTabId == tabId) {
            videoBounds = null
            activeVideoWidth = 0
            activeVideoHeight = 0
            activity.updatePipParams()
            // 旧ページのメディアは停止を通知せずに消える。次のページが再生を始めなければ終了する。
            stopAfterTrackSwitchGrace()
        }
    }

    fun onWebViewDisposed(tabId: Long, view: WebView) {
        (view as? ArchWebView)?.cancelPipRestore()
        if (pipTarget?.view === view || pipTarget?.tabId == tabId) pipTarget = null
        if (lastExitedPipView === view) {
            lastExitedPipView = null
            pendingRestoreToken = 0L
        }
        if (guardedView === view) guardedView = null
        if (activeMediaTabId == tabId) stopBackgroundMedia(pauseIdleWebViews = false)
    }

    fun onDestroyAll() {
        cancelDeferredStop()
        pipTarget = null
        lastExitedPipView = null
        pendingRestoreToken = 0L
        guardedView = null
        stopOnPipDismiss = null
    }
}
