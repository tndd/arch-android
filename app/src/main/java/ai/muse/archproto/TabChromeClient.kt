package ai.muse.archproto

import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

internal class TabChromeClient(
    private val activity: MainActivity,
    private val manager: WebViewPoolManager,
    private val tabId: Long
) : WebChromeClient() {
    override fun onProgressChanged(view: WebView, newProgress: Int) {
        if (newProgress >= 100) manager.setTabLoading(tabId, false)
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
        val newTab = activity.state.openTab("about:blank", "新しいタブ", lastActiveTime = System.currentTimeMillis())
        if (activity.readerMode.isReaderModeShown()) activity.readerMode.hideReaderMode()
        if (activity.isFindInPageShown()) activity.hideFindInPage()
        activity.hideCommandBar(syncPip = false)
        manager.popupOpeners[newTab.id] = manager.ownerOf(view) ?: tabId
        val childWv = manager.acquire(newTab.id)
        activity.resetPullRefreshIndicatorImmediate()
        manager.switchVisibleWebView(childWv)
        transport.webView = childWv
        resultMsg.sendToTarget()
        activity.saveState()
        activity.refreshSidebarDynamic()
        manager.syncActiveTabPipState(forceReportMedia = false)
        return true
    }

    override fun onCloseWindow(window: WebView?) {
        val targetId = manager.ownerOf(window) ?: tabId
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
            activity.webPermissions.handleWebPermissionRequest(request)
        }
    }

    override fun onGeolocationPermissionsShowPrompt(
        origin: String,
        callback: GeolocationPermissions.Callback
    ) {
        activity.runOnUiThread {
            activity.webPermissions.handleGeolocationPermissionRequest(origin, callback)
        }
    }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        activity.fullscreenVideo.enterFullscreenVideo(view, callback)
    }

    override fun onHideCustomView() {
        activity.fullscreenVideo.exitFullscreenVideo()
    }
}
