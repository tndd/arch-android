package ai.muse.archproto

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

// ---- WebView permissions, HTTP auth, blob downloads, error pages, immersive video ----

internal object WebErrorPage {
    fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    fun buildHtml(failingUrl: String, errorCode: Int, description: String): String {
        val safeUrl = escapeHtml(failingUrl)
        val safeDesc = escapeHtml(description.ifBlank { "ページを読み込めませんでした" })
        val safeHost = escapeHtml(
            try {
                java.net.URI(failingUrl).host?.takeIf { it.isNotBlank() } ?: failingUrl
            } catch (_: Exception) {
                failingUrl
            }
        )
        return """
            <!DOCTYPE html>
            <html lang="ja">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>接続できません</title>
              <style>
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  min-height: 100vh;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  padding: 24px;
                  background: linear-gradient(180deg, #1d2038 0%, #141629 100%);
                  color: #eceef6;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                }
                .card {
                  width: 100%;
                  max-width: 420px;
                  background: rgba(54, 60, 95, 0.42);
                  border: 1px solid rgba(163, 168, 194, 0.22);
                  border-radius: 18px;
                  padding: 24px 22px;
                }
                h1 { margin: 0 0 8px; font-size: 19px; font-weight: 700; }
                .host { margin: 0 0 12px; font-size: 13px; color: #a3a8c2; word-break: break-all; }
                .detail {
                  margin: 0 0 20px;
                  font-size: 13px;
                  color: #c7cce0;
                  background: rgba(17, 19, 36, 0.55);
                  border-radius: 10px;
                  padding: 10px 12px;
                  word-break: break-word;
                }
                button {
                  width: 100%;
                  border: none;
                  border-radius: 12px;
                  padding: 12px 16px;
                  background: #5b8cff;
                  color: #fff;
                  font-size: 15px;
                  font-weight: 600;
                  cursor: pointer;
                }
              </style>
            </head>
            <body>
              <div class="card">
                <h1>ページを表示できません</h1>
                <p class="host">$safeHost</p>
                <div class="detail">$safeDesc (code: $errorCode)</div>
                <button data-url="$safeUrl" onclick="location.href=this.dataset.url">再読み込み</button>
              </div>
            </body>
            </html>
        """.trimIndent()
    }
}

internal fun sanitizeDownloadFileName(raw: String, fallbackExt: String): String {
    val cleaned = raw
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[\\r\\n\\t:*?\"<>|]"), "_")
        .trim()
        .trim('.')
    return if (cleaned.isNotEmpty()) cleaned else "arch_${System.currentTimeMillis()}.$fallbackExt"
}

internal fun MainActivity.saveDataUrlToDownloads(dataUrl: String, suggestedFileName: String? = null) {
    try {
        val comma = dataUrl.indexOf(',')
        if (comma < 0) return
        val meta = dataUrl.substring(5, comma)
        val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
        val bytes = if (meta.contains(";base64", ignoreCase = true)) {
            android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
        } else {
            Uri.decode(dataUrl.substring(comma + 1)).toByteArray()
        }
        val fileName = if (!suggestedFileName.isNullOrBlank()) {
            sanitizeDownloadFileName(suggestedFileName, ext)
        } else {
            "arch_${System.currentTimeMillis()}.$ext"
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                Toast.makeText(this, "保存しました: $fileName", Toast.LENGTH_SHORT).show()
                return
            }
        } else {
            val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
            dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { it.write(bytes) }
            Toast.makeText(this, "保存しました: $fileName", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
    }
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

internal fun MainActivity.startBlobDownload(
    targetWebView: WebView,
    blobUrl: String,
    contentDisposition: String,
    mimeType: String
) {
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

/** 複数のランタイム権限要求が連続しても先行コールバックを潰さず順次処理するキュー。 */
internal class RuntimePermissionQueue(
    private val isGranted: (String) -> Boolean,
    private val launchSystemRequest: (Array<String>) -> Unit
) {
    private data class Request(
        val permissions: List<String>,
        val onResult: (Boolean) -> Unit
    )

    private val queue = ArrayDeque<Request>()
    private var inFlight: Request? = null

    fun enqueue(permissions: Array<String>, onResult: (Boolean) -> Unit) {
        val distinct = permissions.distinct()
        if (inFlight == null && distinct.all(isGranted)) {
            onResult(true)
            return
        }
        queue.addLast(Request(distinct, onResult))
        drainNext()
    }

    fun onSystemResult(allGranted: Boolean) {
        val active = inFlight ?: return
        inFlight = null
        active.onResult(allGranted)
        drainNext()
    }

    private fun drainNext() {
        while (inFlight == null && queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val missing = next.permissions.filter { !isGranted(it) }
            if (missing.isEmpty()) {
                next.onResult(true)
            } else {
                inFlight = next
                launchSystemRequest(missing.toTypedArray())
            }
        }
    }
}

internal fun MainActivity.requestRuntimePermissions(
    permissions: Array<String>,
    onResult: (granted: Boolean) -> Unit
) {
    runtimePermissionQueue.enqueue(permissions, onResult)
}

internal fun MainActivity.handleWebPermissionRequest(request: PermissionRequest) {
    val originHost = request.origin?.host?.takeIf { it.isNotBlank() }
        ?: request.origin?.toString()
        ?: "このサイト"
    val resources = request.resources ?: emptyArray()
    val neededAndroidPerms = mutableListOf<String>()
    val labels = mutableListOf<String>()
    for (res in resources) {
        when (res) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                neededAndroidPerms += Manifest.permission.CAMERA
                labels += "カメラ"
            }
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                neededAndroidPerms += Manifest.permission.RECORD_AUDIO
                labels += "マイク"
            }
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> {
                labels += "保護されたメディア"
            }
        }
    }
    if (labels.isEmpty()) {
        request.deny()
        return
    }
    val msg = TextView(this).apply {
        text = "「$originHost」が ${labels.distinct().joinToString("・")} へのアクセスを要求しています。"
        textSize = 14.5f
        setTextColor(muted)
    }
    var handled = false
    showDarkDialog(
        title = "サイトの権限要求",
        body = msg,
        positiveLabel = "許可",
        negativeLabel = "拒否",
        onPositive = {
            handled = true
            if (neededAndroidPerms.isEmpty()) {
                try { request.grant(resources) } catch (_: Exception) {}
            } else {
                requestRuntimePermissions(neededAndroidPerms.distinct().toTypedArray()) { granted ->
                    try {
                        if (granted) request.grant(resources) else request.deny()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    )
    activeSheetOverlay?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (!handled) {
                handled = true
                try { request.deny() } catch (_: Exception) {}
            }
        }
    })
}

internal fun MainActivity.handleGeolocationPermissionRequest(
    origin: String,
    callback: GeolocationPermissions.Callback
) {
    val host = Uri.parse(origin).host?.takeIf { it.isNotBlank() } ?: origin
    val msg = TextView(this).apply {
        text = "「$host」が現在地の利用を要求しています。"
        textSize = 14.5f
        setTextColor(muted)
    }
    var handled = false
    showDarkDialog(
        title = "位置情報の要求",
        body = msg,
        positiveLabel = "許可",
        negativeLabel = "拒否",
        onPositive = {
            handled = true
            requestRuntimePermissions(
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            ) { granted ->
                val hasAny = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                callback.invoke(origin, granted || hasAny, false)
            }
        }
    )
    activeSheetOverlay?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (!handled) {
                handled = true
                callback.invoke(origin, false, false)
            }
        }
    })
}

internal fun MainActivity.showHttpAuthDialog(
    handler: HttpAuthHandler,
    host: String,
    realm: String?
) {
    val userInput = darkDialogInput("ユーザー名").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    val passInput = darkDialogInput("パスワード").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (!realm.isNullOrBlank()) {
            addView(TextView(this@showHttpAuthDialog).apply {
                text = realm
                textSize = 13f
                setTextColor(muted)
                setPadding(0, 0, 0, dp(10))
            })
        }
        addView(userInput)
        addView(passInput)
    }
    var handled = false
    showDarkDialog(
        title = "$host にログイン",
        body = box,
        positiveLabel = "ログイン",
        negativeLabel = "キャンセル",
        onPositive = {
            handled = true
            handler.proceed(userInput.text.toString(), passInput.text.toString())
        }
    )
    activeSheetOverlay?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (!handled) {
                handled = true
                handler.cancel()
            }
        }
    })
    showKeyboard(userInput)
}

internal fun MainActivity.enterFullscreenVideo(view: View, callback: WebChromeClient.CustomViewCallback) {
    exitFullscreenVideo()
    fullscreenView = view
    fullscreenCallback = callback
    view.setBackgroundColor(Color.BLACK)
    view.elevation = dpF(30)
    root.addView(view, FrameLayout.LayoutParams(-1, -1))
    setImmersiveSystemBars(hidden = true)
    updatePipParams()
}

internal fun MainActivity.exitFullscreenVideo() {
    val v = fullscreenView ?: return
    fullscreenView = null
    root.removeView(v)
    fullscreenCallback?.onCustomViewHidden()
    fullscreenCallback = null
    setImmersiveSystemBars(hidden = false)
    updatePipParams()
}

private fun MainActivity.setImmersiveSystemBars(hidden: Boolean) {
    if (Build.VERSION.SDK_INT >= 30) {
        val controller = window.insetsController ?: return
        if (hidden) {
            controller.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsets.Type.systemBars())
        } else {
            controller.show(WindowInsets.Type.systemBars())
        }
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (hidden) {
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN
        } else {
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }
}

// ---- JSON State Backup Export / Import (Android SAF) -----------------------

internal fun MainActivity.launchExportStateBackup() {
    val dateStamp = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(android.content.Intent.CATEGORY_OPENABLE)
        type = "application/json"
        putExtra(android.content.Intent.EXTRA_TITLE, "arch-backup-$dateStamp.json")
    }
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, MainActivity.EXPORT_STATE_REQ_CODE)
    } catch (_: Exception) {
        Toast.makeText(this, "ファイル保存画面を開けませんでした", Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.launchImportStateBackup() {
    val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(android.content.Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
    }
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, MainActivity.IMPORT_STATE_REQ_CODE)
    } catch (_: Exception) {
        Toast.makeText(this, "ファイル選択画面を開けませんでした", Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.exportStateToUri(uri: Uri) {
    try {
        val json = state.toJson().toString(2)
        contentResolver.openOutputStream(uri)?.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("OutputStream unavailable")
        Toast.makeText(this, "バックアップを保存しました", Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(this, "バックアップの保存に失敗しました", Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.importStateFromUri(uri: Uri) {
    try {
        val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        val imported = raw?.let { BrowserState.fromJson(org.json.JSONObject(it)) }
        if (imported == null) {
            Toast.makeText(this, "バックアップファイルが不正です", Toast.LENGTH_SHORT).show()
            return
        }
        stopBackgroundMedia()
        webViewManager.destroyAll()
        state = imported
        saveState(immediate = true)
        applyDarkMode()
        val activeFav = state.activeFavorite()
        if (activeFav != null) {
            showFavoriteWebView(activeFav, quietInitialLoad = true)
        } else {
            val tab = space.activeTab() ?: TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE).also {
                space.tabs += it
                space.activeTabId = it.id
            }
            showTabWebView(tab, quietInitialLoad = true)
        }
        applyTextZoom()
        applyDesktopMode()
        refreshSidebarDynamic()
        syncSettingsSwitches()
        Toast.makeText(this, "バックアップを復元しました", Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(this, "バックアップの読み込みに失敗しました", Toast.LENGTH_SHORT).show()
    }
}
