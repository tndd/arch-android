package ai.muse.archproto

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast

// ---- External intents, downloads, clipboard, sharing & link context menu ----

internal fun MainActivity.handleIncomingIntent(incoming: Intent?) {
    if (incoming?.action != Intent.ACTION_VIEW) return
    val url = incoming.dataString ?: return
    if (url.startsWith("http://") || url.startsWith("https://")) {
        addTabWithUrl(url, Uri.parse(url).host ?: url)
    }
}

internal fun MainActivity.runAutoCloseTabs() {
    val hours = state.autoCloseHours
    if (hours <= 0) return
    val cutoff = System.currentTimeMillis() - hours.toLong() * 60L * 60L * 1000L
    var changed = false
    for (sp in state.spaces) {
        val activeId = sp.activeTab()?.id
        val stale = sp.tabs.filter {
            !it.pinned && it.id != activeId && it.lastActiveTime > 0L && it.lastActiveTime < cutoff
        }
        for (t in stale) {
            sp.tabs.remove(t)
            destroyTabWebView(t.id)
            changed = true
        }
    }
    if (changed) saveState()
}

internal fun MainActivity.copyTextToClipboard(label: String, text: String) {
    val cm = getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show()
}

internal fun MainActivity.shareUrl(url: String, title: String? = null) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        if (!title.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
    }
    try {
        startActivity(Intent.createChooser(send, "共有"))
    } catch (_: Exception) {
    }
}

internal fun MainActivity.handleExternalScheme(url: String): Boolean {
    val lower = url.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://") ||
        lower.startsWith("about:") || lower.startsWith("data:") || lower.startsWith("javascript:")
    ) {
        return false
    }
    return try {
        val intent = if (lower.startsWith("intent://")) {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME).apply {
                // Prevent Intent Redirection to non-browsable / internal components.
                component = null
                selector = null
                if (`package` == packageName) `package` = null
            }
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            val fallback = intent.getStringExtra("browser_fallback_url")
            if (MainActivity.isSafeFallbackUrl(fallback) && isWebViewInitialized()) {
                webView.loadUrl(fallback!!)
            }
        }
        true
    } catch (_: Exception) {
        true
    }
}

internal fun MainActivity.startDownload(
    url: String,
    userAgent: String,
    contentDisposition: String,
    mimeType: String
) {
    if (url.startsWith("data:", ignoreCase = true)) {
        saveDataUrlToDownloads(url)
        return
    }
    if (url.startsWith("blob:", ignoreCase = true) && isWebViewInitialized()) {
        startBlobDownload(webView, url, contentDisposition, mimeType)
        return
    }
    try {
        val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val fallbackExt = android.webkit.MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType) ?: "bin"
        val fileName = sanitizeDownloadFileName(guessed, fallbackExt)
        val req = DownloadManager.Request(Uri.parse(url)).apply {
            if (mimeType.isNotBlank() && mimeType != "image/*") setMimeType(mimeType)
            val cookies = CookieManager.getInstance().getCookie(url)
            if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
            if (userAgent.isNotBlank()) addRequestHeader("User-Agent", userAgent)
            val referer = if (isWebViewInitialized()) webView.url else null
            if (!referer.isNullOrBlank()) addRequestHeader("Referer", referer)
            setTitle(fileName)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        }
        val dm = getSystemService(DownloadManager::class.java)
        dm?.enqueue(req)
        Toast.makeText(this, "ダウンロードを開始: $fileName", Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(this, "ダウンロードを開始できませんでした", Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.addBackgroundTabWithUrl(url: String, title: String) {
    val tab = TabData(state.newId(), url, title)
    val activeIdx = space.tabs.indexOfFirst { it.id == space.activeTabId }
    if (activeIdx >= 0) {
        space.tabs.add(activeIdx + 1, tab)
    } else {
        space.tabs += tab
    }
    saveState()
    refreshSidebarDynamic()
    Toast.makeText(this, "バックグラウンドで開きました", Toast.LENGTH_SHORT).show()
}

internal fun MainActivity.showLinkContextMenu(url: String, isImage: Boolean, imageUrl: String? = null) {
    hapticTick(webView)
    val display = Uri.parse(url).host?.ifBlank { null } ?: url
    val actions = mutableListOf<Pair<String, () -> Unit>>()
    if (url.startsWith("http://") || url.startsWith("https://")) {
        actions += "新しいタブで開く" to { addTabWithUrl(url, display) }
        actions += "バックグラウンドで開く" to { addBackgroundTabWithUrl(url, display) }
    }
    val dlImage = imageUrl ?: if (isImage) url else null
    if (!dlImage.isNullOrBlank()) {
        actions += "画像を保存" to {
            val ua = if (isWebViewInitialized()) webView.settings.userAgentString else ""
            startDownload(dlImage, ua, "", "image/*")
        }
    }
    actions += "URL をコピー" to { copyTextToClipboard("URL", url) }
    showDarkMenuDialog(display, actions.map { it.first }) { which ->
        actions[which].second()
    }
}
