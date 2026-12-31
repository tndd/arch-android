package ai.muse.archproto

import android.Manifest
import android.app.DownloadManager
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal fun sanitizeDownloadFileName(raw: String, fallbackExt: String): String {
    val cleaned = raw
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[\\r\\n\\t:*?\"<>|]"), "_")
        .trim()
        .trim('.')
    return if (cleaned.isNotEmpty()) cleaned else "arch_${System.currentTimeMillis()}.$fallbackExt"
}

internal fun buildBlobDownloadScript(blobUrl: String, token: String): String {
    val quotedUrl = org.json.JSONObject.quote(blobUrl)
    val quotedToken = org.json.JSONObject.quote(token)
    return """
        (function() {
          fetch($quotedUrl)
            .then(function(r) { return r.blob(); })
            .then(function(blob) {
              var reader = new FileReader();
              reader.onloadend = function() {
                if (window.ArchDownloadBridge && typeof reader.result === 'string') {
                  window.ArchDownloadBridge.onBlobData($quotedToken, reader.result);
                }
              };
              reader.readAsDataURL(blob);
            })
            .catch(function() {
              if (window.ArchDownloadBridge) {
                window.ArchDownloadBridge.onBlobError($quotedToken);
              }
            });
        })();
    """.trimIndent()
}

/** 通常・data・blob の各 URL を端末へ保存する。 */
internal class DownloadController(private val activity: MainActivity) {
    private val pendingBlobDownloads = LinkedHashMap<String, String>()

    fun startDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        with(activity) {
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
                webPermissions.requestRuntimePermissions(arrayOf(storage)) { granted ->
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
    }

    fun saveDataUrlToDownloads(dataUrl: String, suggestedFileName: String? = null) {
        with(activity) {
            val comma = dataUrl.indexOf(',')
            if (comma < 5) return
            val meta = dataUrl.substring(5, comma)
            val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
            val fileName = if (!suggestedFileName.isNullOrBlank()) {
                sanitizeDownloadFileName(suggestedFileName, ext)
            } else {
                "arch_${System.currentTimeMillis()}.$ext"
            }
            val payload = dataUrl.substring(comma + 1)
            val isBase64 = meta.contains(";base64", ignoreCase = true)
            val resolver = contentResolver
            val fallbackDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
            java.util.concurrent.ForkJoinPool.commonPool().execute {
                val saved = try {
                    val bytes = if (isBase64) {
                        android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
                    } else {
                        Uri.decode(payload).toByteArray()
                    }
                    if (Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                            put(MediaStore.Downloads.MIME_TYPE, mime)
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                            true
                        } else false
                    } else {
                        fallbackDir.mkdirs()
                        val outFile = File(fallbackDir, fileName)
                        FileOutputStream(outFile).use { it.write(bytes) }
                        true
                    }
                } catch (_: Exception) {
                    false
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    showInfoSnackbar(if (saved) "保存しました: $fileName" else "保存できませんでした")
                }
            }
        }
    }

    fun startBlobDownload(
        targetWebView: WebView,
        blobUrl: String,
        contentDisposition: String,
        mimeType: String
    ) {
        with(activity) {
            val suggested = URLUtil.guessFileName(blobUrl, contentDisposition, mimeType)
            val token = UUID.randomUUID().toString()
            pendingBlobDownloads[token] = suggested
            // Bound map size in case a blob fetch never returns.
            if (pendingBlobDownloads.size > 16) {
                val oldest = pendingBlobDownloads.keys.firstOrNull()
                if (oldest != null && oldest != token) pendingBlobDownloads.remove(oldest)
            }
            targetWebView.evaluateJavascript(buildBlobDownloadScript(blobUrl, token), null)
        }
    }

    fun onBlobData(token: String, dataUrl: String) {
        val suggested = pendingBlobDownloads.remove(token) ?: return
        saveDataUrlToDownloads(dataUrl, suggestedFileName = suggested)
    }

    fun onBlobError(token: String) {
        if (pendingBlobDownloads.remove(token) != null) {
            activity.showInfoSnackbar("ダウンロードを開始できませんでした")
        }
    }
}
