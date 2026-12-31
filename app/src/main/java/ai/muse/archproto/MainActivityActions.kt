package ai.muse.archproto

import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast

// ---- External intents, OS integration, downloads, clipboard, sharing & link context menu ----

internal fun MainActivity.handleIncomingIntent(incoming: Intent?) {
    when (incoming?.action) {
        Intent.ACTION_VIEW -> {
            val url = incoming.dataString ?: return
            if (url.startsWith("http://") || url.startsWith("https://")) {
                addTabWithUrl(url, Uri.parse(url).host ?: url)
            }
        }
        Intent.ACTION_SEND -> {
            val shared = incoming.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
            if (shared.isEmpty()) return
            val extractedUrl = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(shared)?.value
            if (extractedUrl != null) {
                addTabWithUrl(extractedUrl, Uri.parse(extractedUrl).host ?: extractedUrl)
            } else {
                val target = CommandSearch.resolveNavigationUrl(shared, state.searchEngine)
                addTabWithUrl(target, shared)
            }
        }
        Intent.ACTION_PROCESS_TEXT -> {
            val selected = incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim() ?: return
            if (selected.isEmpty()) return
            val target = CommandSearch.resolveNavigationUrl(selected, state.searchEngine)
            addTabWithUrl(target, selected)
        }
    }
}

internal fun MainActivity.printCurrentPage() {
    if (!isWebViewInitialized() || commandBarVisible) {
        showInfoSnackbar("ページを開いてから印刷してください")
        return
    }
    try {
        val pm = getSystemService(PrintManager::class.java) ?: return
        val jobName = (webView.title?.takeIf { it.isNotBlank() } ?: "arch page")
        val adapter = webView.createPrintDocumentAdapter(jobName)
        pm.print(jobName, adapter, PrintAttributes.Builder().build())
    } catch (_: Exception) {
        showInfoSnackbar("印刷を開始できませんでした")
    }
}

internal fun MainActivity.pinShortcutToHomeScreen() {
    val curUrl = state.activeDisplayUrl()?.takeIf { !isNewTabUrl(it) && it.startsWith("http") }
    if (curUrl == null) {
        showInfoSnackbar("Webページを開いてから実行してください")
        return
    }
    val sm = getSystemService(ShortcutManager::class.java)
    if (sm == null || !sm.isRequestPinShortcutSupported) {
        showInfoSnackbar("このホームアプリではショートカット追加に対応していません")
        return
    }
    val host = Uri.parse(curUrl).host?.removePrefix("www.") ?: curUrl
    val label = (state.activeDisplayTitle()?.takeIf { it.isNotBlank() } ?: host).take(40)
    val cachedIcon = if (uiReady) faviconCache.getCached(Uri.parse(curUrl).host ?: "") else null
    val icon = if (cachedIcon != null) {
        Icon.createWithBitmap(cachedIcon)
    } else {
        Icon.createWithResource(this, R.mipmap.ic_launcher)
    }
    val launchIntent = Intent(this, MainActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        data = Uri.parse(curUrl)
    }
    val info = ShortcutInfo.Builder(this, "arch_pin_${curUrl.hashCode()}")
        .setShortLabel(label)
        .setLongLabel(label)
        .setIcon(icon)
        .setIntent(launchIntent)
        .build()
    try {
        sm.requestPinShortcut(info, null)
        showInfoSnackbar("ホーム画面への追加をリクエストしました")
    } catch (_: Exception) {
        showInfoSnackbar("ホーム画面に追加できませんでした")
    }
}

internal fun MainActivity.runAutoCloseTabs() {
    val hours = state.autoCloseHours
    if (hours <= 0) return
    val cutoff = System.currentTimeMillis() - hours.toLong() * 60L * 60L * 1000L
    var changed = false
    for (sp in state.spaces) {
        for ((_, t) in sp.removeBackgroundTabs(before = cutoff)) {
            destroyTabWebView(t.id)
            changed = true
        }
    }
    if (changed) {
        if (isWebViewManagerInitialized()) webViewManager.pruneTabStates(state.allValidTabIds())
        saveState()
    }
}

internal fun MainActivity.copyTextToClipboard(label: String, text: String) {
    val cm = getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    showInfoSnackbar("コピーしました")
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

internal fun MainActivity.handleExternalScheme(url: String, source: WebView): Boolean {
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
            if (MainActivity.isSafeFallbackUrl(fallback)) {
                webViewManager.loadUrlWithSecurityPolicy(source, fallback!!)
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
    // Android 9 以前は、共有の Downloads への保存に権限が必要。
    val storage = Manifest.permission.WRITE_EXTERNAL_STORAGE
    if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(storage) != PackageManager.PERMISSION_GRANTED) {
        requestRuntimePermissions(arrayOf(storage)) { granted ->
            if (granted) {
                startDownload(url, userAgent, contentDisposition, mimeType)
            } else {
                showInfoSnackbar("保存の権限がないためダウンロードできません")
            }
        }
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
        showInfoSnackbar("ダウンロードを開始: $fileName")
    } catch (_: Exception) {
        showInfoSnackbar("ダウンロードを開始できませんでした")
    }
}

internal fun MainActivity.addBackgroundTabWithUrl(url: String, title: String) {
    val tab = state.openTab(url, title, background = true)
    saveState()
    refreshSidebarDynamic()
    showInfoSnackbar("バックグラウンドで開きました", actionLabel = "切り替え") {
        if (tab in space.tabs) selectTab(tab)
    }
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
