package ai.muse.archproto

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Arch Android prototype v8.
 * A single system WebView with an Arc-style sidebar summoned by a rightward
 * horizontal swipe. Framework Views only, no libraries.
 * State (spaces / tabs / pins / favorites / folders) is persisted as one
 * JSON file in the app's private storage; only the active tab's page lives
 * in the one WebView.
 */
class MainActivity : Activity() {

    // Palette (anchor values from the mock v1)
    internal val sbBg = Color.rgb(0x22, 0x26, 0x4A)
    internal val sbBg2 = Color.rgb(0x1B, 0x1E, 0x3C)
    internal val tile = Color.rgb(0x36, 0x3C, 0x5F)
    internal val tileSel = Color.rgb(0x45, 0x4C, 0x74)
    internal val accent = Color.rgb(0x5B, 0x8C, 0xFF)
    internal val textMain = Color.rgb(0xEC, 0xEE, 0xF6)
    internal val muted = Color.rgb(0xA3, 0xA8, 0xC2)
    private val line = Color.rgb(0x45, 0x4A, 0x6E)

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    internal fun dpF(v: Int): Float = v * resources.displayMetrics.density

    internal fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpF(radiusDp)
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    // ---- State ------------------------------------------------------------
    internal lateinit var state: BrowserState
    private lateinit var faviconCache: FaviconCache
    internal val space: SpaceData get() = state.currentSpace()
    private val stateFile: File get() = File(filesDir, "arch-state.json")

    internal fun saveState() {
        try {
            // Write to a temp file and rename over the state file, so a
            // process death mid-write can never leave a truncated state
            // file behind (which the loader would have to discard whole).
            // The rename is atomic on the same filesystem; the previous
            // state survives until the new one is complete.
            val json = state.toJson().toString()
            val tmp = File(filesDir, "arch-state.json.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(stateFile)) {
                stateFile.writeText(json)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Persistence is best-effort; a failed write must not crash browsing.
        }
    }

    private var stateLoadedFromDisk = false

    private fun loadState(): BrowserState {
        stateLoadedFromDisk = false
        try {
            if (stateFile.exists()) {
                val parsed = BrowserState.fromJson(org.json.JSONObject(stateFile.readText()))
                if (parsed != null) {
                    stateLoadedFromDisk = true
                    return parsed
                }
                // Unparseable state: preserve the original before falling
                // back to the seed, otherwise the next saveState() would
                // silently overwrite (destroy) the only copy of the data.
                preserveCorruptState()
            }
        } catch (_: Exception) {
            // Corrupt state file: preserve it, then fall through to the seed.
            preserveCorruptState()
        }
        return if (intent?.getBooleanExtra(EXTRA_SEED_FOR_TEST, false) == true) {
            BrowserState.seedForTest()
        } else {
            BrowserState.defaults()
        }
    }

    private fun preserveCorruptState() {
        try {
            val dest = File(filesDir, "arch-state.corrupt.json")
            if (dest.exists()) dest.delete()
            stateFile.renameTo(dest)
        } catch (_: Exception) {
            // Best-effort; failing to preserve must not crash startup.
        }
    }

    // ---- Crash reporter (last resort, v12) ------------------------------
    // An uncaught exception anywhere writes its stack trace to a file
    // before the process dies, and the next launch shows that file
    // before building the normal UI (see onCreate). This exists because
    // a startup crash otherwise leaves the user with nothing but the
    // system's "this app has a bug" dialog and no way to read what
    // actually happened on the device itself. It cannot prevent the
    // crash it reports; it only makes the crash legible after the fact.
    private val crashFile: File get() = File(filesDir, "arch-crash.txt")
    private var crashReportShown = false

    private fun installCrashReporter() = CrashReporter.install(crashFile)

    private fun readPendingCrash(): String? = CrashReporter.readPending(crashFile)

    // Shown instead of the normal UI when a crash report is waiting.
    // Nothing of the app exists yet at this point (no state, no
    // WebView), so this screen is built from plain framework views
    // only. Continuing deletes the report and runs the normal startup;
    // leaving with Back keeps the file, so the report reappears on
    // the next launch.
    private fun showCrashReport(report: String, onContinue: () -> Unit) {
        crashReportShown = true
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(sbBg)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        page.addView(TextView(this).apply {
            text = "前回のクラッシュレポート"
            setTextColor(textMain)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        })
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            text = report
            setTextColor(muted)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        })
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(TextView(this).apply {
            text = "このまま起動する"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = rounded(accent, 22)
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener {
                try {
                    crashFile.delete()
                } catch (_: Exception) {
                    // If the delete fails the report will simply be
                    // shown once more on the next launch.
                }
                crashReportShown = false
                onContinue()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        setContentView(page)
    }

    // ---- Views ------------------------------------------------------------
    internal lateinit var root: FrameLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var pageProgressBar: View
    internal lateinit var webView: WebView
    internal val webViewPool = LinkedHashMap<Long, WebView>(8, 0.75f, true)
    private val maxPooledWebViews = 6
    private val suppressHistoryTabs = mutableSetOf<Long>()
    private lateinit var scrim: View
    internal lateinit var sidebar: LinearLayout
    private lateinit var addressEdit: EditText
    internal lateinit var favBox: LinearLayout
    internal lateinit var spaceContentBox: LinearLayout
    private lateinit var spaceHeaderBox: LinearLayout
    internal lateinit var pinnedBox: LinearLayout
    private lateinit var spaceIndicatorBox: LinearLayout
    internal lateinit var tabRecycler: RecyclerView
    private lateinit var tabAdapter: TabListAdapter
    private var fileChooserCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private val fileChooserReqCode = 1001
    internal var activeSheetOverlay: FrameLayout? = null
    internal var activeSheetCard: View? = null
    internal var activeSheetIsCentered = false
    internal var undoSnackbarView: View? = null
    internal var undoSnackbarRunnable: Runnable? = null
    internal var lastTopInset = 0
    internal var lastBottomInset = 0
    internal var lastImeInset = 0
    internal lateinit var settingsController: SettingsController
    internal lateinit var findInPageController: FindInPageController
    private val overlayPanels = mutableListOf<OverlayPanel>()
    internal lateinit var historyPage: LinearLayout
    internal lateinit var historyListBox: LinearLayout
    internal lateinit var historySearchEdit: EditText
    internal lateinit var histTabHistory: TextView
    internal lateinit var histTabArchive: TextView
    internal var historyQuery = ""
    internal var historyMode = HistoryTabMode.HISTORY
    internal var historyOpen = false
    internal lateinit var tabScrollWrap: FrameLayout
    private var openSwipeView: View? = null

    // Arc-style Command Bar overlay (shown for arch://newtab tabs)
    internal lateinit var commandBarOverlay: FrameLayout
    internal lateinit var commandBarCard: LinearLayout
    internal lateinit var commandBarInputRow: LinearLayout
    internal lateinit var commandBarInput: EditText
    internal lateinit var commandBarClearBtn: TextView
    internal lateinit var commandBarResultsBox: LinearLayout
    internal lateinit var commandBarScroll: ScrollView
    internal var commandBarResults: List<CommandResult> = emptyList()
    internal var commandBarSuggestions: List<String> = emptyList()
    internal var commandBarSuggestSeq = 0
    internal val commandBarSuggestHandler = android.os.Handler(android.os.Looper.getMainLooper())
    internal var commandBarSuggestRunnable: Runnable? = null
    internal val commandBarSuggestExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    internal var commandBarVisible = false
    internal var commandBarOriginSpaceId: Long = -1L
    internal var commandBarOriginTabId: Long = -1L

    // Lateinit readiness accessors for Kotlin extension files in this package
    internal fun isWebViewInitialized(): Boolean = ::webView.isInitialized
    internal fun isFindInPageInitialized(): Boolean = ::findInPageController.isInitialized
    internal fun isSettingsControllerInitialized(): Boolean = ::settingsController.isInitialized
    internal fun isHistoryPageInitialized(): Boolean = ::historyPage.isInitialized
    internal fun isHistoryListBoxInitialized(): Boolean = ::historyListBox.isInitialized
    internal fun isCommandBarOverlayInitialized(): Boolean = ::commandBarOverlay.isInitialized
    internal fun isCommandBarInputRowInitialized(): Boolean = ::commandBarInputRow.isInitialized
    internal fun isCommandBarResultsBoxInitialized(): Boolean = ::commandBarResultsBox.isInitialized
    internal fun isFavBoxInitialized(): Boolean = ::favBox.isInitialized
    internal fun isPinnedBoxInitialized(): Boolean = ::pinnedBox.isInitialized
    internal fun isTabRecyclerInitialized(): Boolean = ::tabRecycler.isInitialized
    internal fun isTabScrollWrapInitialized(): Boolean = ::tabScrollWrap.isInitialized

    internal val drag = DragDropState()

    // Row / folder-header view registries for drag & drop hit-testing,
    // refreshed as the sidebar lists are rebuilt.
    internal val tabRowWraps = mutableMapOf<Long, View>()
    internal val folderHeaderViews = mutableMapOf<Long, View>()
    internal var sidebarWidth = 0
    internal var sidebarOpen = false
    private var uiReady = false
    private var startupCheckedInCreate = false
    private var pendingViewIntent = false
    private var activeMediaTabId: Long = -1L
    private var activeMediaPlaying: Boolean = false
    private var notifPermissionRequested = false
    private var backInvokedCallback: Any? = null

    private inner class MediaJsBridge(private val tabId: Long) {
        @android.webkit.JavascriptInterface
        fun onMediaState(
            hasMedia: Boolean,
            playing: Boolean,
            title: String,
            artist: String,
            posSec: Long,
            durSec: Long
        ) {
            runOnUiThread {
                if (!::state.isInitialized || !state.backgroundPlayback) {
                    if (activeMediaTabId == tabId) stopBackgroundMedia()
                    return@runOnUiThread
                }
                if (hasMedia && playing) {
                    activeMediaTabId = tabId
                    activeMediaPlaying = true
                    ensureNotificationPermissionForMedia()
                    MediaPlaybackService.update(
                        this@MainActivity,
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
                            this@MainActivity,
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

    private fun ensureNotificationPermissionForMedia() {
        if (notifPermissionRequested || Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionRequested = true
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1002)
    }

    internal fun stopBackgroundMedia() {
        activeMediaTabId = -1L
        activeMediaPlaying = false
        MediaPlaybackService.stop(this)
    }

    private fun dispatchMediaCommand(cmd: String) {
        val safeCmd = when {
            cmd in setOf("play", "pause", "toggle", "stop") -> cmd
            cmd.startsWith("seek:") || cmd.startsWith("seekTo:") -> cmd.replace("'", "")
            else -> return
        }
        val targetWv = webViewPool[activeMediaTabId] ?: if (::webView.isInitialized) webView else null
        targetWv?.evaluateJavascript("window.__archMediaControl && window.__archMediaControl('$safeCmd');", null)
        if (safeCmd == "stop") stopBackgroundMedia()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback {
                if (!handleBackAction()) finish()
            }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        }
        installCrashReporter()
        // If a previous run died on an uncaught exception, its stack
        // trace is waiting in a file. Show it before building anything:
        // the fault may live in the normal startup path itself, and the
        // trace is the only evidence the device can offer. The normal
        // startup runs only when no report is waiting, or when the
        // user has read the report and chosen to continue.
        val pendingCrash = readPendingCrash()
        if (pendingCrash != null) {
            showCrashReport(pendingCrash) { startApp() }
            return
        }
        startApp()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startApp() {
        state = loadState()
        faviconCache = FaviconCache(this)
        MediaPlaybackService.commandListener = { cmd -> runOnUiThread { dispatchMediaCommand(cmd) } }

        root = FrameLayout(this).apply {
            setBackgroundColor(sbBg2)
        }

        webContainer = FrameLayout(this)
        root.addView(webContainer, FrameLayout.LayoutParams(-1, -1))
        pageProgressBar = View(this).apply {
            setBackgroundColor(accent)
            pivotX = 0f
            scaleX = 0f
            alpha = 0f
            elevation = dpF(4)
        }
        root.addView(pageProgressBar, FrameLayout.LayoutParams(-1, dp(3)))
        val initialTab = space.activeTab() ?: TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE).also {
            space.tabs += it
            space.activeTabId = it.id
        }
        webView = acquireWebViewForTab(initialTab.id)
        webView.visibility = View.VISIBLE

        overlayPanels.clear()
        commandBarOverlay = buildCommandBarOverlay()
        root.addView(commandBarOverlay, FrameLayout.LayoutParams(-1, -1))
        overlayPanels += object : OverlayPanel {
            override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
                updateCommandBarInsets(topInset, bottomInset, imeInset)
            }
            override fun applyTheme(palette: ThemePalette) {
                applyCommandBarTheme()
            }
        }

        findInPageController = FindInPageController(this)
        findInPageController.attachTo(root)
        overlayPanels += findInPageController

        // Scrim behind the sidebar
        scrim = View(this).apply {
            setBackgroundColor(Color.argb(0x8C, 10, 11, 26)) // page-dim from the mock
            visibility = View.GONE
            setOnClickListener { closeSidebar() }
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        sidebar = buildSidebar()
        sidebarWidth = computeSidebarWidth()
        root.addView(sidebar, FrameLayout.LayoutParams(sidebarWidth, -1))
        sidebar.translationX = -sidebarWidth.toFloat()

        // Settings are a standalone full-screen page (v6), opened from
        // the slider button built into the address pill. Added last so
        // it covers everything, sidebar included, while shown.
        settingsController = SettingsController(this)
        settingsController.attachTo(root)
        overlayPanels += settingsController

        // History / archive page, also standalone full-screen (v8),
        // opened by swiping the address pill left-to-right.
        historyPage = buildHistoryPage()
        root.addView(historyPage, FrameLayout.LayoutParams(-1, -1))
        overlayPanels += object : OverlayPanel {
            override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
                historyPage.setPadding(dp(16), dp(12) + topInset, dp(16), dp(10) + bottomInset)
            }
            override fun applyTheme(palette: ThemePalette) {
                historyPage.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(palette.sidebarTop, palette.sidebarBottom)
                )
            }
        }

        setContentView(root)
        setupEdgeToEdge()
        uiReady = true
        runAutoCloseTabs()
        applyDarkMode()
        val isViewIntent = intent?.action == android.content.Intent.ACTION_VIEW
        startupCheckedInCreate = true
        val hasPriorSession = stateLoadedFromDisk || state.lastPausedAt > 0L
        if (state.shouldOpenStartupNewTab(
                now = System.currentTimeMillis(),
                isViewIntent = isViewIntent,
                isColdStart = true,
                hasPriorSession = hasPriorSession
            )
        ) {
            openStartupNewTab()
        } else {
            showTabWebView(initialTab, quietInitialLoad = true)
        }
        handleIncomingIntent(intent)
        refreshSidebarDynamic()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == android.content.Intent.ACTION_VIEW) {
            pendingViewIntent = true
        }
        if (uiReady) handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: android.content.Intent?) {
        if (incoming?.action != android.content.Intent.ACTION_VIEW) return
        val url = incoming.dataString ?: return
        if (url.startsWith("http://") || url.startsWith("https://")) {
            addTabWithUrl(url, Uri.parse(url).host ?: url)
        }
    }

    private fun runAutoCloseTabs() {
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

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == fileChooserReqCode) {
            val cb = fileChooserCallback
            fileChooserCallback = null
            if (cb != null) {
                val results = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                cb.onReceiveValue(results)
            }
        }
    }

    internal fun copyTextToClipboard(label: String, text: String) {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        android.widget.Toast.makeText(this, "コピーしました", android.widget.Toast.LENGTH_SHORT).show()
    }

    internal fun shareUrl(url: String, title: String? = null) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, url)
            if (!title.isNullOrBlank()) putExtra(android.content.Intent.EXTRA_SUBJECT, title)
        }
        try {
            startActivity(android.content.Intent.createChooser(send, "共有"))
        } catch (_: Exception) {
        }
    }

    private fun handleExternalScheme(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("about:") || lower.startsWith("data:") || lower.startsWith("javascript:")
        ) {
            return false
        }
        return try {
            val intent = if (lower.startsWith("intent://")) {
                android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME)
            } else {
                android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
            }
            intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            try {
                startActivity(intent)
            } catch (_: Exception) {
                val fallback = intent.getStringExtra("browser_fallback_url")
                if (!fallback.isNullOrBlank()) {
                    webView.loadUrl(fallback)
                }
            }
            true
        } catch (_: Exception) {
            true
        }
    }

    private fun startDownload(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        if (url.startsWith("data:", ignoreCase = true)) {
            saveDataUrlToDownloads(url)
            return
        }
        try {
            val fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
            val req = android.app.DownloadManager.Request(Uri.parse(url)).apply {
                if (mimeType.isNotBlank() && mimeType != "image/*") setMimeType(mimeType)
                val cookies = android.webkit.CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                if (userAgent.isNotBlank()) addRequestHeader("User-Agent", userAgent)
                val referer = if (::webView.isInitialized) webView.url else null
                if (!referer.isNullOrBlank()) addRequestHeader("Referer", referer)
                setTitle(fileName)
                setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            val dm = getSystemService(android.app.DownloadManager::class.java)
            dm?.enqueue(req)
            android.widget.Toast.makeText(this, "ダウンロードを開始: $fileName", android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "ダウンロードを開始できませんでした", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveDataUrlToDownloads(dataUrl: String) {
        try {
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return
            val meta = dataUrl.substring(5, comma)
            val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
            val bytes = if (meta.contains(";base64", ignoreCase = true)) {
                android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
            } else {
                Uri.decode(dataUrl.substring(comma + 1)).toByteArray()
            }
            val fileName = "arch_${System.currentTimeMillis()}.$ext"
            if (Build.VERSION.SDK_INT >= 29) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    android.widget.Toast.makeText(this, "保存しました: $fileName", android.widget.Toast.LENGTH_SHORT).show()
                    return
                }
            }
            android.widget.Toast.makeText(this, "保存できませんでした", android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "保存できませんでした", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun addBackgroundTabWithUrl(url: String, title: String) {
        val tab = TabData(state.newId(), url, title)
        val activeIdx = space.tabs.indexOfFirst { it.id == space.activeTabId }
        if (activeIdx >= 0) {
            space.tabs.add(activeIdx + 1, tab)
        } else {
            space.tabs += tab
        }
        saveState()
        refreshSidebarDynamic()
        android.widget.Toast.makeText(this, "バックグラウンドで開きました", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun showLinkContextMenu(url: String, isImage: Boolean, imageUrl: String? = null) {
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
                val ua = if (::webView.isInitialized) webView.settings.userAgentString else ""
                startDownload(dlImage, ua, "", "image/*")
            }
        }
        actions += "URL をコピー" to { copyTextToClipboard("URL", url) }
        actions += "共有" to { shareUrl(url) }
        showDarkMenuDialog(display, actions.map { it.first }) { which ->
            actions[which].second()
        }
    }

    private fun exitFullscreenVideo() {
        val v = fullscreenView ?: return
        fullscreenView = null
        root.removeView(v)
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    private fun setupEdgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val topInset: Int
            val bottomInset: Int
            val imeInset: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                topInset = bars.top
                bottomInset = bars.bottom
                imeInset = ime.bottom
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottomInset = insets.systemWindowInsetBottom
                imeInset = 0
            }
            lastTopInset = topInset
            lastBottomInset = bottomInset
            lastImeInset = imeInset
            webContainer.setPadding(0, topInset, 0, bottomInset)
            (pageProgressBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = topInset
                pageProgressBar.layoutParams = lp
            }
            sidebar.setPadding(dp(16), dp(12) + topInset, dp(16), bottomInset)
            overlayPanels.forEach { it.applyInsets(topInset, bottomInset, imeInset) }
            if (activeSheetIsCentered) {
                activeSheetOverlay?.setPadding(0, topInset, 0, maxOf(bottomInset, imeInset))
            } else {
                activeSheetOverlay?.setPadding(0, 0, 0, 0)
                activeSheetCard?.setPadding(dp(20), dp(4), dp(20), dp(18) + maxOf(bottomInset, imeInset))
            }
            insets
        }
    }

    private fun updatePageProgress(progress: Int) {
        if (!::pageProgressBar.isInitialized) return
        val p = progress.coerceIn(0, 100)
        pageProgressBar.animate().cancel()
        if (p < 100) {
            pageProgressBar.alpha = 1f
            pageProgressBar.animate().scaleX((p / 100f).coerceAtLeast(0.08f)).setDuration(120).start()
        } else {
            pageProgressBar.animate().scaleX(1f).setDuration(100).withEndAction {
                pageProgressBar.animate().alpha(0f).setDuration(220).withEndAction {
                    pageProgressBar.scaleX = 0f
                }.start()
            }.start()
        }
    }

    @Suppress("DEPRECATION")
    internal fun hapticTick(v: View?) {
        if (Build.VERSION.SDK_INT >= 33) {
            v?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        } else {
            v?.performHapticFeedback(
                android.view.HapticFeedbackConstants.CLOCK_TICK,
                android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            )
        }
    }

    internal fun findTabById(tabId: Long): TabData? {
        for (s in state.spaces) {
            s.tabs.firstOrNull { it.id == tabId }?.let { return it }
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun acquireWebViewForTab(tabId: Long): WebView {
        webViewPool[tabId]?.let { return it }
        val wv = ArchWebView(this) { state.backgroundPlayback && activeMediaTabId == tabId }.apply {
            visibility = View.GONE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            addJavascriptInterface(MediaJsBridge(tabId), MediaBridge.JS_INTERFACE_NAME)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.textZoom = state.effectiveTextZoomForUrl(findTabById(tabId)?.url)
            if (state.desktopMode) {
                settings.userAgentString = DESKTOP_USER_AGENT
            }
            if (Build.VERSION.SDK_INT >= 33) {
                settings.isAlgorithmicDarkeningAllowed = state.darkMode
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.setWebAuthenticationSupport(
                    settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                )
            }
            setDownloadListener { url, ua, cd, mime, _ ->
                startDownload(url, ua, cd, mime)
            }
            setOnLongClickListener { view ->
                val wvTarget = view as WebView
                val hit = wvTarget.hitTestResult
                val extra = hit.extra
                when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        if (!extra.isNullOrBlank()) {
                            showLinkContextMenu(extra, isImage = false)
                            true
                        } else false
                    }
                    WebView.HitTestResult.IMAGE_TYPE -> {
                        if (!extra.isNullOrBlank()) {
                            showLinkContextMenu(extra, isImage = true, imageUrl = extra)
                            true
                        } else false
                    }
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        val msg = android.os.Message.obtain(
                            android.os.Handler(android.os.Looper.getMainLooper()) { m ->
                                val href = m.data.getString("url")?.takeIf { it.isNotBlank() } ?: extra
                                val src = m.data.getString("src")?.takeIf { it.isNotBlank() } ?: extra
                                if (!href.isNullOrBlank()) {
                                    showLinkContextMenu(href, isImage = true, imageUrl = src)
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
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    return handleExternalScheme(request.url.toString())
                }

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    if (state.adBlock && !request.isForMainFrame) {
                        val uri = request.url
                        if (AdBlocker.shouldBlockRequest(uri.toString(), uri.host, uri.path)) {
                            return WebResourceResponse(
                                "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }
                    return null
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    applyTextZoomForWebView(view, url)
                    if (state.adBlock && AdBlocker.isYouTubeHost(Uri.parse(url).host)) {
                        view.evaluateJavascript(AdBlocker.youtubeAdBlockScript, null)
                    }
                    if (state.backgroundPlayback) {
                        view.evaluateJavascript(MediaBridge.script, null)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    applyTextZoomForWebView(view, url)
                    if (state.adBlock && AdBlocker.isYouTubeHost(Uri.parse(url).host)) {
                        view.evaluateJavascript(AdBlocker.youtubeAdBlockScript, null)
                    }
                    if (state.backgroundPlayback) {
                        view.evaluateJavascript(MediaBridge.script, null)
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (isNewTabUrl(url)) return
                    applyTextZoomForWebView(view, url)
                    if (state.adBlock && AdBlocker.isYouTubeHost(Uri.parse(url).host)) {
                        view.evaluateJavascript(AdBlocker.youtubeAdBlockScript, null)
                    }
                    if (state.backgroundPlayback) {
                        view.evaluateJavascript(MediaBridge.script, null)
                    }
                    findTabById(tabId)?.let { t ->
                        if (t.id == swipeGuardId && url != swipeGuardUrl) {
                            swipeGuardId = -1L
                            swipeGuardUrl = null
                        }
                        t.url = url
                        if (!view.title.isNullOrBlank()) t.title = view.title!!
                    }
                    if (suppressHistoryTabs.remove(tabId) || suppressNextHistory) {
                        suppressNextHistory = false
                    } else {
                        val hTitle = view.title?.takeIf { it.isNotBlank() }
                            ?: (Uri.parse(url).host ?: url)
                        state.addHistory(hTitle, url, System.currentTimeMillis())
                    }
                    saveState()
                    if (space.activeTab()?.id == tabId) {
                        refreshSidebarDynamic()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    if (space.activeTab()?.id == tabId) {
                        updatePageProgress(newProgress)
                    }
                }

                override fun onReceivedTitle(view: WebView, title: String?) {
                    if (!title.isNullOrBlank()) {
                        findTabById(tabId)?.let { t ->
                            t.title = title
                            state.history.firstOrNull()?.let { h ->
                                if (h.url == t.url) h.title = title
                            }
                        }
                        saveState()
                        if (!dragInProgress && space.activeTab()?.id == tabId) {
                            rebuildPinned()
                            rebuildTabList()
                        }
                    }
                }

                override fun onReceivedIcon(view: WebView, icon: android.graphics.Bitmap?) {
                    val host = Uri.parse(view.url ?: "").host
                    if (host != null && icon != null) {
                        faviconCache.put(host, icon)
                        if (!dragInProgress) {
                            rebuildFavorites()
                            rebuildPinned()
                            rebuildTabList()
                        }
                    }
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val newTab = TabData(
                        state.newId(), "about:blank", "新しいタブ",
                        lastActiveTime = System.currentTimeMillis()
                    )
                    space.tabs += newTab
                    space.activeTabId = newTab.id
                    val childWv = acquireWebViewForTab(newTab.id)
                    val prev = if (::webView.isInitialized) webView else null
                    if (prev != null && prev !== childWv) {
                        prev.visibility = View.GONE
                        prev.onPause()
                    }
                    webView = childWv
                    childWv.visibility = View.VISIBLE
                    childWv.onResume()
                    transport.webView = childWv
                    resultMsg.sendToTarget()
                    saveState()
                    refreshSidebarDynamic()
                    return true
                }

                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: android.webkit.ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = filePathCallback
                    return try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(fileChooserParams.createIntent(), fileChooserReqCode)
                        true
                    } catch (_: Exception) {
                        fileChooserCallback = null
                        false
                    }
                }

                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    exitFullscreenVideo()
                    fullscreenView = view
                    fullscreenCallback = callback
                    view.setBackgroundColor(Color.BLACK)
                    view.elevation = dpF(30)
                    root.addView(view, FrameLayout.LayoutParams(-1, -1))
                }

                override fun onHideCustomView() {
                    exitFullscreenVideo()
                }
            }
        }
        installPageGestures(wv)
        webContainer.addView(wv, FrameLayout.LayoutParams(-1, -1))
        webViewPool[tabId] = wv
        evictOldWebViews(keepId = tabId)
        return wv
    }

    private fun evictOldWebViews(keepId: Long) {
        while (webViewPool.size > maxPooledWebViews) {
            val oldest = webViewPool.entries.firstOrNull {
                it.key != keepId && !(state.backgroundPlayback && it.key == activeMediaTabId && activeMediaPlaying)
            } ?: break
            webViewPool.remove(oldest.key)
            webContainer.removeView(oldest.value)
            oldest.value.onPause()
            oldest.value.destroy()
        }
    }

    internal fun destroyTabWebView(tabId: Long) {
        if (activeMediaTabId == tabId) stopBackgroundMedia()
        val wv = webViewPool.remove(tabId) ?: return
        suppressHistoryTabs.remove(tabId)
        webContainer.removeView(wv)
        wv.onPause()
        wv.destroy()
    }

    /** Switch visible WebView to [tab], keeping its loaded page, scroll
     *  position, and back/forward history intact when already pooled. */
    internal fun showTabWebView(tab: TabData, quietInitialLoad: Boolean = true) {
        if (isFindInPageShown()) hideFindInPage()
        tab.lastActiveTime = System.currentTimeMillis()
        if (isNewTabUrl(tab.url)) {
            if (::webView.isInitialized) {
                webView.visibility = View.GONE
                val prevId = webViewPool.entries.firstOrNull { it.value === webView }?.key
                if (!(state.backgroundPlayback && prevId == activeMediaTabId && activeMediaPlaying)) {
                    webView.onPause()
                }
            }
            showCommandBar(autoFocus = false)
            return
        }
        hideCommandBar()
        val alreadyPooled = webViewPool.containsKey(tab.id)
        val prev = if (::webView.isInitialized) webView else null
        val target = acquireWebViewForTab(tab.id)
        if (prev != null && prev !== target) {
            prev.visibility = View.GONE
            val prevId = webViewPool.entries.firstOrNull { it.value === prev }?.key
            if (!(state.backgroundPlayback && prevId == activeMediaTabId && activeMediaPlaying)) {
                prev.onPause()
            }
        }
        webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        target.translationX = 0f
        target.alpha = 1f
        applyTextZoomForWebView(target, target.url?.takeIf { it.isNotBlank() } ?: tab.url)
        if (!alreadyPooled || target.url.isNullOrBlank() || isNewTabUrl(target.url)) {
            if (quietInitialLoad) suppressHistoryTabs += tab.id
            target.loadUrl(tab.url)
        }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) {
            (backInvokedCallback as? android.window.OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
            backInvokedCallback = null
        }
        MediaPlaybackService.commandListener = null
        MediaPlaybackService.stop(this)
        commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
        commandBarSuggestExecutor.shutdownNow()
        for (wv in webViewPool.values) {
            webContainer.removeView(wv)
            wv.destroy()
        }
        webViewPool.clear()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!uiReady || !::state.isInitialized) return
        if (startupCheckedInCreate) {
            startupCheckedInCreate = false
            return
        }
        if (pendingViewIntent) {
            pendingViewIntent = false
            return
        }
        if (fileChooserCallback != null) return
        if (state.shouldOpenStartupNewTab(System.currentTimeMillis(), isViewIntent = false)) {
            if (sidebarOpen) closeSidebar()
            openStartupNewTab()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::state.isInitialized) {
            state.lastPausedAt = System.currentTimeMillis()
            saveState()
        }
    }

    // 84% of the current width, capped so the unfolded Fold does not get
    // a sidebar wider than the PC one it imitates.
    private fun computeSidebarWidth(): Int {
        val screenW = resources.displayMetrics.widthPixels
        return minOf((screenW * 0.84).toInt(), dp(420))
    }

    // Fold open/close and rotation arrive here (configChanges covers them),
    // so tab state survives; only the sidebar width follows the new size.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // While the crash report screen is up, the sidebar does not
        // exist yet; the normal startup builds it at the right size.
        if (!::sidebar.isInitialized) return
        sidebarWidth = computeSidebarWidth()
        sidebar.layoutParams = FrameLayout.LayoutParams(sidebarWidth, -1)
        if (!sidebarOpen) sidebar.translationX = -sidebarWidth.toFloat()
    }

    // ---- Page swipe gestures ----------------------------------------------
    // Two swipes on the page, judged from raw screen coordinates (the
    // WebView itself moves during the left one, which would shift
    // view-local coordinates mid-gesture). Touches are only observed,
    // never consumed, so page interaction itself is untouched:
    // - rightward: summon the sidebar. Fires once past ~80dp, as before.
    // - leftward: a new page pushes in, following the finger (v8). The
    //   current page slides left with the finger while a preview of
    //   the new page enters from the right edge; letting go past the
    //   threshold commits — the tab is created only then, and the rest
    //   of the slide plays out — while letting go before it cancels
    //   and both views slide back. A cancelled swipe leaves no trace.
    // Anti-repeat: while a commit/cancel animation runs, further
    // swipes are ignored; and the tab a swipe just created refuses to
    // spawn another by swipe until it has been navigated somewhere
    // (swipeGuardId, lifted in onPageFinished). Repeated left swipes
    // therefore cannot pile up blank tabs.
    // Both swipes knowingly compete with the page's own horizontal
    // scrolling (carousels etc.); that is accepted for this prototype.
    internal var newPagePreview: View? = null
    internal var pageAnimBusy = false
    internal var swipeGuardId = -1L
    internal var swipeGuardUrl: String? = null
    private var suppressNextHistory = false

    private fun installPageGestures(targetWebView: WebView) {
        var downRawX = 0f
        var downRawY = 0f
        var mode = PageSwipeMode.UNDECIDED
        var fired = false
        targetWebView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    mode = if (pageAnimBusy) PageSwipeMode.IGNORED else PageSwipeMode.UNDECIDED
                    fired = false
                }
                // A second finger means pinch zoom (or another
                // multi-touch page gesture), not a swipe: abort any
                // tracking and stay dead until every finger lifts and
                // a fresh ACTION_DOWN arrives.
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (mode == PageSwipeMode.NEW_PAGE_DRAG) abortNewPageDrag()
                    mode = PageSwipeMode.IGNORED
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode != PageSwipeMode.IGNORED && !sidebarOpen) {
                        val dx = ev.rawX - downRawX
                        val dy = ev.rawY - downRawY
                        if (mode == PageSwipeMode.UNDECIDED) {
                            if (abs(dx) > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                                abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                            ) {
                                when {
                                    dx > 0 -> mode = PageSwipeMode.OPEN_SIDEBAR
                                    // The swipe-created tab itself does
                                    // not chain-spawn further tabs.
                                    space.activeTab()?.id == swipeGuardId -> mode = PageSwipeMode.IGNORED
                                    else -> {
                                        mode = PageSwipeMode.NEW_PAGE_DRAG
                                        beginNewPageDrag()
                                    }
                                }
                            } else if (abs(dy) > dpF(GestureThresholds.SWIPE_SLOP_DP)) {
                                mode = PageSwipeMode.IGNORED // vertical: the page's own scroll
                            }
                        }
                        when (mode) {
                            PageSwipeMode.OPEN_SIDEBAR -> if (!fired && dx > dpF(GestureThresholds.PAGE_SIDEBAR_TRIGGER_DP)) {
                                fired = true
                                openSidebar()
                            }
                            PageSwipeMode.NEW_PAGE_DRAG -> applyNewPageDrag(dx)
                            PageSwipeMode.UNDECIDED, PageSwipeMode.IGNORED -> Unit
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (mode == PageSwipeMode.NEW_PAGE_DRAG) {
                        if (ev.actionMasked == MotionEvent.ACTION_UP) {
                            finishNewPageDrag(ev.rawX - downRawX)
                        } else {
                            cancelNewPageDrag()
                        }
                    }
                    mode = PageSwipeMode.UNDECIDED
                }
            }
            false
        }
    }

    internal fun pageWidth(): Int =
        if (webView.width > 0) webView.width else resources.displayMetrics.widthPixels

    private fun beginNewPageDrag() {
        webView.animate().cancel()
        webView.alpha = 1f
        commandBarOverlay.animate().cancel()
        applyCommandBarTheme()
        commandBarSuggestions = emptyList()
        if (commandBarInput.text?.isNotEmpty() == true) {
            commandBarInput.setText("")
        }
        commandBarClearBtn.visibility = View.GONE
        refreshCommandBarResults(excludeActiveTab = false)
        commandBarVisible = true
        commandBarOverlay.visibility = View.VISIBLE
        commandBarOverlay.alpha = 1f
        commandBarOverlay.translationX = pageWidth().toFloat()
        newPagePreview = commandBarOverlay
    }

    private fun applyNewPageDrag(dx: Float) {
        val preview = newPagePreview ?: return
        val w = pageWidth().toFloat()
        val m = (-dx).coerceIn(0f, w)
        webView.translationX = -m
        preview.translationX = w - m
    }

    private fun finishNewPageDrag(dx: Float) {
        val threshold = minOf(pageWidth() * 0.35f, dpF(260))
        if (-dx >= threshold) commitNewPage() else cancelNewPageDrag()
    }

    private fun commitNewPage() {
        val preview = newPagePreview ?: return
        pageAnimBusy = true
        val w = pageWidth().toFloat()
        preview.animate().translationX(0f).setDuration(160).start()
        webView.animate().translationX(-w).setDuration(160)
            .withEndAction {
                // Swap under the already-visible command bar: create the tab
                // for real only now, point the active state at it, and focus
                // the input without rebuilding a different screen.
                val originSpaceId = space.id
                val originTabId = space.activeTab()?.id ?: -1L
                val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
                space.tabs += tab
                space.activeTabId = tab.id
                commandBarOriginSpaceId = originSpaceId
                commandBarOriginTabId = originTabId
                swipeGuardId = tab.id
                swipeGuardUrl = tab.url
                webView.translationX = 0f
                webView.alpha = 1f
                preview.translationX = 0f
                showTabWebView(tab, quietInitialLoad = true)
                showKeyboard(commandBarInput)
                saveState()
                refreshSidebarDynamic()
                if (newPagePreview === preview) newPagePreview = null
                pageAnimBusy = false
            }
            .start()
    }

    private fun cancelNewPageDrag() {
        val preview = newPagePreview ?: run {
            webView.translationX = 0f
            return
        }
        pageAnimBusy = true
        val w = pageWidth().toFloat()
        preview.animate().translationX(w).setDuration(160).start()
        webView.animate().translationX(0f).setDuration(160)
            .withEndAction {
                preview.translationX = 0f
                if (preview === commandBarOverlay) {
                    hideCommandBar()
                } else {
                    root.removeView(preview)
                }
                if (newPagePreview === preview) newPagePreview = null
                pageAnimBusy = false
            }
            .start()
    }

    /** Pinch or interruption mid-drag: snap back with no tab created. */
    private fun abortNewPageDrag() {
        val preview = newPagePreview ?: return
        preview.animate().cancel()
        webView.animate().cancel()
        webView.translationX = 0f
        preview.translationX = 0f
        if (preview === commandBarOverlay) {
            hideCommandBar()
        } else {
            root.removeView(preview)
        }
        newPagePreview = null
    }

    internal fun openSidebar() {
        if (sidebarOpen) return
        sidebarOpen = true
        scrim.visibility = View.VISIBLE
        sidebar.animate().translationX(0f).setDuration(220).start()
        refreshSidebarDynamic()
    }

    internal fun closeSidebar() {
        if (!sidebarOpen) return
        sidebarOpen = false
        hideSettingsPage()
        hideHistoryPage()
        scrim.visibility = View.GONE
        sidebar.animate().translationX(-sidebarWidth.toFloat()).setDuration(200).start()
        hideKeyboard()
    }

    internal fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        val token = currentFocus?.windowToken ?: window.decorView.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
        if (::addressEdit.isInitialized) addressEdit.clearFocus()
    }

    internal fun showKeyboard(target: View) {
        target.requestFocus()
        target.post {
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun handleBackAction(): Boolean {
        if (crashReportShown) return false
        return when {
            fullscreenView != null -> { exitFullscreenVideo(); true }
            activeSheetOverlay != null -> { dismissActiveSheet(); true }
            isSettingsPageShown() -> { hideSettingsPage(); true }
            isHistoryPageShown() -> { hideHistoryPage(); true }
            isFindInPageShown() -> { hideFindInPage(); true }
            sidebarOpen -> { closeSidebar(); true }
            commandBarVisible && commandBarInput.text.isNotEmpty() -> {
                commandBarInput.setText("")
                true
            }
            !commandBarVisible && webView.canGoBack() -> { goBackAnimated(); true }
            else -> false
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (Build.VERSION.SDK_INT < 33 &&
            keyCode == KeyEvent.KEYCODE_BACK &&
            event.isTracking &&
            !event.isCanceled
        ) {
            if (handleBackAction()) return true
            finish()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ---- Sidebar construction ---------------------------------------------
    internal fun navButton(glyph: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = glyph
            textSize = 22f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener { onClick() }
        }

    private fun buildSidebar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sbBg, sbBg2)
            )
            setPadding(dp(16), dp(16), dp(16), dp(12))
            elevation = dpF(10)
        }
        // Axis-A horizontal swipe on the sidebar background itself:
        // [History/Archive] <-> [Space 0] <-> [Space 1] ... <-> [Close].
        // consumeDown = true keeps taps on empty sidebar background from
        // falling through to the scrim behind it.
        installSidebarHorizontalSwipe(bar, consumeDown = true)

        // Address pill at the very top of the sidebar (no redundant nav row).
        // The Site Control Center slider icon sits inside the pill's right end.
        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(tile, 13)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(4)
                bottomMargin = dp(14)
            }
        }
        addressEdit = EditText(this).apply {
            textSize = 15f
            setTextColor(textMain)
            setHintTextColor(muted)
            hint = "Search or enter URL..."
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            background = null
            setPadding(dp(15), dp(11), dp(4), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, actionId, ev ->
                val enter = actionId == EditorInfo.IME_ACTION_GO ||
                    (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                if (enter) {
                    navigateFromAddress()
                    true
                } else false
            }
        }
        addressRow.addView(addressEdit)
        addressRow.addView(SliderIconView(this, tile).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                rightMargin = dp(8)
            }
            setOnClickListener { showSettingsPage() }
        })
        bar.addView(addressRow)
        // Swiping the pill left-to-right opens the history page (v8).
        // The detector sits on the EditText (which owns most of the
        // pill's surface) and on the row itself for its padding areas.
        installPillSwipe(addressEdit)
        installPillSwipe(addressRow)

        // Favorites grid (rebuilt from state)
        favBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }
        }
        bar.addView(favBox)

        // Space content container: header + shelf + Clear + New Tab + flow.
        // Sits below the fixed address pill and favorites grid so switching
        // spaces slides only the space content, matching desktop Arc.
        bar.clipChildren = false
        spaceContentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        // Space header (rebuilt from state)
        spaceHeaderBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        spaceContentBox.addView(spaceHeaderBox)

        // Pinned rows (rebuilt from state)
        pinnedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        spaceContentBox.addView(pinnedBox)

        // Divider with "Clear"
        val divider = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        divider.addView(View(this).apply {
            setBackgroundColor(line)
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
        })
        divider.addView(TextView(this).apply {
            text = "Clear"
            textSize = 14f
            setTextColor(muted)
            setPadding(dp(10), 0, 0, 0)
            setOnClickListener { clearUnpinnedTabs() }
        })
        spaceContentBox.addView(divider)

        // Desktop Arc-style "+ New Tab" row directly under the Clear divider,
        // replacing the old floating blue button.
        val newTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(6), dp(10))
            setOnClickListener { addTab() }
        }
        newTabRow.addView(TextView(this).apply {
            text = "+"
            textSize = 20f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        })
        newTabRow.addView(TextView(this).apply {
            text = "New Tab"
            textSize = 15f
            setTextColor(muted)
            setPadding(dp(11), 0, 0, 0)
        })
        spaceContentBox.addView(newTabRow)

        tabRecycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
        }
        tabAdapter = TabListAdapter()
        tabRecycler.adapter = tabAdapter
        tabScrollWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            clipChildren = false
            addView(tabRecycler, FrameLayout.LayoutParams(-1, -1))
        }
        spaceContentBox.addView(tabScrollWrap)
        bar.addView(spaceContentBox)

        // Attach the same Axis-A horizontal swipe to empty areas inside
        // the list, divider, new-tab row, and footer so swiping any empty
        // space on the sidebar drives [History <-> Spaces <-> Close].
        installSidebarHorizontalSwipe(tabRecycler, consumeDown = false)
        installSidebarHorizontalSwipe(divider, consumeDown = false)
        installSidebarHorizontalSwipe(newTabRow, consumeDown = false)

        // Minimal desktop-Arc sidebar footer:
        // left = archive box, center = space indicators (hidden when only 1 space),
        // right = "+" to add a new space.
        val footer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(40)).apply {
                topMargin = dp(4)
            }
        }
        installSidebarHorizontalSwipe(footer, consumeDown = false)
        footer.addView(ArchiveBoxIconView(this, muted).apply {
            contentDescription = "履歴とアーカイブ"
            setOnClickListener { openHistoryPageAnimated() }
        }, FrameLayout.LayoutParams(dp(36), dp(36)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        })
        spaceIndicatorBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        footer.addView(spaceIndicatorBox, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER
        })
        footer.addView(TextView(this).apply {
            text = "+"
            textSize = 22f
            setTextColor(muted)
            gravity = Gravity.CENTER
            contentDescription = "スペースを追加"
            setOnClickListener { promptNewSpace() }
        }, FrameLayout.LayoutParams(dp(36), dp(36)).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        })
        bar.addView(footer)
        return bar
    }

    // ---- Favorites ---------------------------------------------------------
    private fun rebuildFavorites() {
        if (!uiReady) return
        favBox.removeAllViews()
        val favs = state.favorites
        // At least the 2x2 grid of the mock; extra favorites wrap to more rows.
        val slots = if (favs.size <= 4) 4 else favs.size + (favs.size % 2)
        var i = 0
        while (i < slots) {
            val rowBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
                if (i + 2 < slots || favs.size > 4) {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(11) }
                }
            }
            for (col in 0 until 2) {
                val idx = i + col
                val fav = favs.getOrNull(idx)
                val tileView = if (fav != null) favoriteTile(fav) else emptyTile()
                tileView.layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                    if (col == 0) rightMargin = dp(11)
                }
                rowBox.addView(tileView)
            }
            favBox.addView(rowBox)
            i += 2
        }
    }

    internal val themePalette: ThemePalette
        get() = ThemePaletteFactory.fromSpaceColor(space.color)

    private fun favoriteTile(fav: FavoriteData): View {
        val host = Uri.parse(fav.url).host ?: ""
        val sel = urlMatchesFavorite(space.activeTab()?.url ?: "", fav.url)
        val palette = themePalette
        val brandTint = ThemePaletteFactory.favoriteBrandTint(host)
        val baseTileColor = if (brandTint != null) {
            ThemePaletteFactory.blendArgb(palette.tileBg, brandTint, 0.14f)
        } else {
            palette.tileBg
        }
        val selTileColor = if (brandTint != null) {
            ThemePaletteFactory.blendArgb(palette.tileSelectedBg, brandTint, 0.16f)
        } else {
            palette.tileSelectedBg
        }
        val tileView = FrameLayout(this).apply {
            tag = fav
            contentDescription = fav.name
            background = if (sel) {
                rounded(selTileColor, 15, palette.tileSelectedBorder, 2)
            } else {
                rounded(baseTileColor, 15, palette.tileBorder, 1)
            }
            val inner = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            }
            inner.addView(favoriteGlyph(fav))
            addView(inner)
            setOnClickListener { openInActiveTab(fav.url) }
            // installFavDrag arms the drag from the framework
            // long-press listener (v11) and turns the press into a
            // drag (or the remove menu, on a stationary release).
        }
        installFavDrag(tileView, fav)
        return tileView
    }

    /** Real site favicon when available, falling back to a crisp brand glyph or letter disc. */
    internal fun favoriteGlyph(fav: FavoriteData): View {
        val host = Uri.parse(fav.url).host ?: ""
        val fallback = favoriteFallbackGlyph(fav, host.removePrefix("www."))
        val box = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(28))
        }
        val img = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, dpF(6))
                }
            }
            clipToOutline = true
            visibility = View.GONE
        }
        box.addView(fallback, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        box.addView(img, FrameLayout.LayoutParams(dp(26), dp(26)).apply { gravity = Gravity.CENTER })
        val cached = if (::faviconCache.isInitialized) faviconCache.getCached(host) else null
        if (cached != null) {
            img.setImageBitmap(cached)
            img.visibility = View.VISIBLE
            fallback.visibility = View.GONE
        } else if (::faviconCache.isInitialized && host.isNotBlank()) {
            faviconCache.fetch(host) { bmp ->
                img.setImageBitmap(bmp)
                img.visibility = View.VISIBLE
                fallback.visibility = View.GONE
            }
        }
        return box
    }

    private fun favoriteFallbackGlyph(fav: FavoriteData, host: String): View {
        return when {
            host.contains("youtube.") -> TextView(this).apply {
                text = "▶"
                textSize = 18f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = rounded(Color.rgb(0xFF, 0x2E, 0x2E), 6)
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(24))
            }
            host.contains("mail.google.") || fav.name.equals("Gmail", true) -> TextView(this).apply {
                text = "M"
                textSize = 24f
                setTextColor(Color.rgb(0xEA, 0x43, 0x35))
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }
            host.contains("gemini.") -> TextView(this).apply {
                text = "✦"
                textSize = 22f
                setTextColor(accent)
                gravity = Gravity.CENTER
            }
            host.contains("claude.") || host.contains("anthropic.") -> TextView(this).apply {
                text = "∿∿"
                textSize = 18f
                setTextColor(Color.rgb(0x7A, 0xA2, 0xFF))
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
                gravity = Gravity.CENTER
            }
            else -> letterBadge(fav.url, 24)
        }
    }

    private fun emptyTile(): View =
        FrameLayout(this).apply {
            background = rounded(Color.argb(0x59, 0x36, 0x3C, 0x5F), 15)
            addView(TextView(this@MainActivity).apply {
                text = "＋"
                textSize = 16f
                setTextColor(Color.argb(0x66, 0xA3, 0xA8, 0xC2))
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            })
            // No tap action and no explanatory dialog (v8): an empty
            // slot is a placeholder, not a place for instructions.
        }

    private fun showFavoriteMenu(fav: FavoriteData) {
        showDarkMenuDialog(fav.name, listOf("グリッドから外す")) {
            state.favorites.remove(fav)
            saveState()
            rebuildFavorites()
        }
    }

    private var spaceChevronView: ChevronIconView? = null
    private var stockExpanded = true

    private fun toggleStockSection() {
        stockExpanded = !stockExpanded
        spaceChevronView?.animate()
            ?.rotation(if (stockExpanded) 0f else 90f)
            ?.setDuration(180)
            ?.start()
        if (!::pinnedBox.isInitialized) return
        pinnedBox.animate().cancel()
        if (stockExpanded) {
            pinnedBox.visibility = View.VISIBLE
            pinnedBox.alpha = 0f
            pinnedBox.measure(
                View.MeasureSpec.makeMeasureSpec(
                    (pinnedBox.parent as? View)?.width ?: resources.displayMetrics.widthPixels,
                    View.MeasureSpec.AT_MOST
                ),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val targetH = pinnedBox.measuredHeight
            val lp = pinnedBox.layoutParams
            lp.height = 0
            pinnedBox.layoutParams = lp
            android.animation.ValueAnimator.ofInt(0, targetH).apply {
                duration = 180
                addUpdateListener { anim ->
                    val p = pinnedBox.layoutParams
                    p.height = anim.animatedValue as Int
                    pinnedBox.layoutParams = p
                    pinnedBox.alpha = anim.animatedFraction
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        val p = pinnedBox.layoutParams
                        p.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        pinnedBox.layoutParams = p
                        pinnedBox.alpha = 1f
                    }
                })
                start()
            }
        } else {
            val startH = pinnedBox.height
            if (startH <= 0) {
                pinnedBox.visibility = View.GONE
                return
            }
            android.animation.ValueAnimator.ofInt(startH, 0).apply {
                duration = 180
                addUpdateListener { anim ->
                    val p = pinnedBox.layoutParams
                    p.height = anim.animatedValue as Int
                    pinnedBox.layoutParams = p
                    pinnedBox.alpha = 1f - anim.animatedFraction
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        pinnedBox.visibility = View.GONE
                        val p = pinnedBox.layoutParams
                        p.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        pinnedBox.layoutParams = p
                        pinnedBox.alpha = 1f
                    }
                })
                start()
            }
        }
    }

    private fun applySpaceThemeBackground() {
        val palette = themePalette
        if (::sidebar.isInitialized) {
            sidebar.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(palette.sidebarTop, palette.sidebarBottom)
            )
        }
        if (::pageProgressBar.isInitialized) {
            pageProgressBar.setBackgroundColor(palette.progressBarColor)
        }
        overlayPanels.forEach { it.applyTheme(palette) }
    }

    private fun rebuildSpaceIndicators() {
        if (!::spaceIndicatorBox.isInitialized) return
        spaceIndicatorBox.removeAllViews()
        if (state.spaces.size <= 1) {
            spaceIndicatorBox.visibility = View.GONE
            return
        }
        spaceIndicatorBox.visibility = View.VISIBLE
        val curId = state.currentSpaceId
        val curIdx = state.spaces.indexOfFirst { it.id == curId }.coerceAtLeast(0)
        state.spaces.forEachIndexed { idx, sp ->
            val active = sp.id == curId
            val pill = View(this).apply {
                background = rounded(
                    if (active) Color.argb(0xDC, 0xEC, 0xEE, 0xF6)
                    else Color.argb(0x55, 0xA3, 0xA8, 0xC2),
                    4
                )
                layoutParams = LinearLayout.LayoutParams(
                    if (active) dp(22) else dp(7),
                    dp(7)
                ).apply {
                    leftMargin = dp(4)
                    rightMargin = dp(4)
                }
                contentDescription = sp.name
                setOnClickListener {
                    if (sp.id != state.currentSpaceId) {
                        val dir = if (idx > curIdx) 1 else -1
                        switchSpaceAnimated(sp, dir)
                    }
                }
            }
            spaceIndicatorBox.addView(pill)
        }
    }

    internal fun switchSpaceAnimated(target: SpaceData, direction: Int) {
        if (target.id == state.currentSpaceId) return
        hapticTick(sidebar)
        val w = (if (::spaceContentBox.isInitialized && spaceContentBox.width > 0) {
            spaceContentBox.width
        } else sidebarWidth).toFloat().coerceAtLeast(dpF(240))
        val outX = if (direction >= 0) -w * 0.35f else w * 0.35f
        val inX = if (direction >= 0) w * 0.35f else -w * 0.35f
        spaceContentBox.animate().cancel()
        spaceContentBox.animate().translationX(outX).alpha(0f).setDuration(120)
            .withEndAction {
                state.currentSpaceId = target.id
                target.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
                saveState()
                refreshSidebarDynamic()
                spaceContentBox.translationX = inX
                spaceContentBox.alpha = 0f
                spaceContentBox.animate().translationX(0f).alpha(1f).setDuration(170).start()
            }
            .start()
    }

    private fun openHistoryPageAnimated() {
        historyPage.animate().cancel()
        refreshHistoryPage()
        historyPage.visibility = View.VISIBLE
        hideKeyboard()
        historyPage.translationX = -historyPageWidth()
        historyOpen = true
        historyPage.animate().translationX(0f).setDuration(200).start()
    }

    // ---- Space header -------------------------------------------------------
    private fun rebuildSpaceHeader() {
        if (!uiReady) return
        spaceHeaderBox.removeAllViews()
        spaceHeaderBox.setPadding(0, dp(2), 0, dp(8))
        spaceHeaderBox.setOnClickListener { toggleStockSection() }
        spaceHeaderBox.setOnLongClickListener {
            showSpaceManageMenu()
            true
        }
        spaceHeaderBox.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(space.color)
            }
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
        })
        spaceHeaderBox.addView(TextView(this).apply {
            text = space.name
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            setPadding(dp(9), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        // Capsule (+folder) button immediately to the left of the chevron.
        spaceHeaderBox.addView(AddFolderIconView(this, muted).apply {
            background = rounded(Color.argb(0x66, 0x36, 0x3C, 0x5F), 14, Color.argb(0x40, 0xA3, 0xA8, 0xC2), 1)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(26)).apply {
                rightMargin = dp(6)
            }
            contentDescription = "フォルダを作成"
            setOnClickListener { promptNewFolder() }
        })
        val chevron = ChevronIconView(this, muted).apply {
            rotation = if (stockExpanded) 0f else 90f
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            contentDescription = if (stockExpanded) "ストックを閉じる" else "ストックを開く"
        }
        spaceChevronView = chevron
        spaceHeaderBox.addView(chevron)
    }

    // ---- Tab rows -------------------------------------------------------------
    private fun letterBadge(url: String, sizeDp: Int = 22): TextView {
        val host = (Uri.parse(url).host ?: "?").removePrefix("www.")
        val hue = (host.hashCode() and 0xFFFFFF) % 360
        val bg = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f))
        return TextView(this).apply {
            text = host.firstOrNull()?.uppercase() ?: "?"
            textSize = 12f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(bg, sizeDp / 2)
            layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
    }

    internal fun faviconDot(url: String, sizeDp: Int = 22): View {
        val host = Uri.parse(url).host ?: ""
        val wrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
        val fallback = letterBadge(url, sizeDp)
        val img = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, dpF(5))
                }
            }
            clipToOutline = true
            visibility = View.GONE
        }
        wrap.addView(fallback, FrameLayout.LayoutParams(-1, -1))
        wrap.addView(img, FrameLayout.LayoutParams(-1, -1))
        val cached = if (::faviconCache.isInitialized) faviconCache.getCached(host) else null
        if (cached != null) {
            img.setImageBitmap(cached)
            img.visibility = View.VISIBLE
            fallback.visibility = View.GONE
        } else if (::faviconCache.isInitialized && host.isNotBlank()) {
            faviconCache.fetch(host) { bmp ->
                img.setImageBitmap(bmp)
                img.visibility = View.VISIBLE
                fallback.visibility = View.GONE
            }
        }
        return wrap
    }

    // Flat mid-gradient tone for a swipe row's face. The sidebar behind
    // is a subtle vertical gradient; an opaque flat face is what keeps
    // the action buttons underneath hidden while the row is closed.
    internal val rowFace = Color.rgb(0x1E, 0x22, 0x43)
    private fun roundedSide(color: Int, tl: Int, tr: Int, br: Int, bl: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadii = floatArrayOf(
                dpF(tl), dpF(tl),
                dpF(tr), dpF(tr),
                dpF(br), dpF(br),
                dpF(bl), dpF(bl)
            )
        }

    internal val archiveRed = Color.rgb(0xE5, 0x48, 0x4D)
    private val renameSlate = Color.rgb(0x5F, 0x6B, 0x7A)
    private val pinBlue = Color.rgb(0x4A, 0x7C, 0xE8)
    internal val favGold = Color.rgb(0xE0, 0x9F, 0x3E)

    // The one and only height of a swipe row. EVERY layer of the row —
    // the wrap, the face, the action layer, each action button, the
    // delete zone — takes this exact value as its LayoutParams height.
    // v5 instead gave the under-layers MATCH_PARENT heights inside a
    // wrap-content FrameLayout sitting under a ScrollView, and the
    // action layer was stretched to the sidebar's full remaining
    // height (the giant columns in the user's screenshot). With a
    // single literal height everywhere there is nothing left for a
    // parent's measurement pass to stretch, so the buttons' height
    // equals the row's height by construction.
    internal val tabRowH: Int get() = dp(TAB_ROW_HEIGHT_DP)

    /**
     * A tab row with swipe actions (v5; left side changed in v8):
     * - swipe right: the row slides aside and two buttons are revealed
     *   underneath (pin toggle, favorite toggle — same actions as the
     *   long-press menu). Swipe back, tap elsewhere, or use a button
     *   to close it.
     * - swipe left: the row slides aside and two buttons are revealed
     *   underneath (archive on the left, rename on the right).
     *   Archiving closes the tab but keeps a record on the history
     *   page, from which it can be reopened as a tab. Closing for
     *   real is the ✕ button's job; the two never mix.
     * Only horizontal-dominant drags are treated as swipes, so the
     * list's vertical scrolling is untouched. Applies to the tab list,
     * folder children, and the pinned/stocked rows.
     * Every layer is exactly tabRowH tall (v6; see tabRowH) and a row
     * is always built closed, translationX = 0.
     */
    private fun tabRow(tab: TabData, indent: Int = 0): View {
        val isActive = space.activeTab()?.id == tab.id
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4 + indent * 14), 0, dp(4), 0)
            background = if (isActive) rounded(tileSel, 10) else null
            tag = tab
            translationX = 0f
            setOnClickListener { v ->
                if (v.translationX != 0f) closeSwipeRow(v) else selectTab(tab)
            }
        }
        row.addView(faviconDot(tab.url))
        row.addView(TextView(this).apply {
            text = tab.displayTitle
            textSize = 15.5f
            setTextColor(if (isActive) textMain else muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(11), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (!tab.pinned) {
            row.addView(TextView(this).apply {
                text = "✕"
                textSize = 13f
                setTextColor(muted)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                setOnClickListener { closeTab(tab) }
            })
        }

        val wrap = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(-1, tabRowH)
        }
        val rightActions = buildRightSwipeActions(
            onArchive = { archiveTab(tab) },
            onRename = {
                closeSwipeRow(row)
                promptRenameTab(tab)
            }
        )
        wrap.addView(rightActions, FrameLayout.LayoutParams(dp(SWIPE_ACTIONS_WIDTH_DP), tabRowH).apply {
            gravity = Gravity.END
        })
        val isFav = state.favorites.any { it.url == tab.url }
        val actions = buildLeftSwipeActions(
            isPinned = tab.pinned,
            isFav = isFav,
            onPin = { togglePin(tab) },
            onFav = { toggleFavorite(tab) }
        )
        wrap.addView(actions, FrameLayout.LayoutParams(dp(SWIPE_ACTIONS_WIDTH_DP), tabRowH).apply {
            gravity = Gravity.START
        })
        wrap.addView(row, FrameLayout.LayoutParams(-1, tabRowH))
        installRowSwipe(row, tab, dp(SWIPE_REVEAL_OFFSET_DP))
        tabRowWraps[tab.id] = wrap
        return wrap
    }

    private fun buildRightSwipeActions(
        onArchive: () -> Unit,
        onRename: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = View.INVISIBLE
        addView(swipeActionButton(
            ArchiveBoxIconView(this@MainActivity, Color.WHITE),
            roundedSide(archiveRed, 12, 0, 0, 12),
            SWIPE_DESC_ARCHIVE,
            rightMarginDp = SWIPE_ACTION_GAP_DP,
            onClick = onArchive
        ))
        addView(swipeActionButton(
            PencilIconView(this@MainActivity, Color.WHITE),
            roundedSide(renameSlate, 0, 12, 12, 0),
            SWIPE_DESC_RENAME,
            onClick = onRename
        ))
    }

    private fun buildLeftSwipeActions(
        isPinned: Boolean,
        isFav: Boolean,
        onPin: () -> Unit,
        onFav: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = View.INVISIBLE
        addView(swipeActionButton(
            BookmarkIconView(this@MainActivity, Color.WHITE, isPinned),
            roundedSide(pinBlue, 12, 0, 0, 12),
            if (isPinned) SWIPE_DESC_UNSTOCK else SWIPE_DESC_STOCK,
            rightMarginDp = SWIPE_ACTION_GAP_DP,
            onClick = onPin
        ))
        addView(swipeActionButton(
            Grid2x2IconView(this@MainActivity, Color.WHITE, isFav),
            roundedSide(favGold, 0, 12, 12, 0),
            if (isFav) SWIPE_DESC_UNGRID else SWIPE_DESC_GRID,
            onClick = onFav
        ))
    }

    private fun swipeActionButton(
        icon: View,
        bg: GradientDrawable,
        description: String,
        rightMarginDp: Int = 0,
        onClick: () -> Unit
    ): View {
        val box = FrameLayout(this).apply {
            background = bg
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(dp(SWIPE_ACTION_BUTTON_WIDTH_DP), tabRowH).apply {
                if (rightMarginDp > 0) rightMargin = dp(rightMarginDp)
            }
            setOnClickListener { onClick() }
        }
        box.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER
        })
        return box
    }

    private fun rowOpaqueSwipeColor(): Int = blendColors(sbBg2, space.color, 0.11f)

    private fun isFaceActiveTab(face: View): Boolean {
        val tab = (face.tag as? TabData)
            ?: ((face.parent as? View)?.tag as? TabRowHolder)?.tab
        return tab != null && space.activeTab()?.id == tab.id
    }

    /** Show/hide the swipe action layers behind [face]. Keeping them
     *  INVISIBLE while closed lets inactive rows stay completely
     *  transparent so no dark box shows against the themed sidebar. */
    private fun setRowSwipeLayersVisible(face: View, visible: Boolean) {
        val wrap = face.parent as? ViewGroup
        if (wrap != null) {
            for (i in 0 until wrap.childCount) {
                val child = wrap.getChildAt(i)
                if (child !== face) {
                    child.visibility = if (visible) View.VISIBLE else View.INVISIBLE
                }
            }
        }
        val active = isFaceActiveTab(face)
        face.background = when {
            active -> rounded(tileSel, 10)
            visible -> rounded(rowOpaqueSwipeColor(), 10)
            else -> null
        }
    }

    private fun closeSwipeRow(v: View) {
        v.animate().translationX(0f).setDuration(SWIPE_ANIM_DURATION_MS)
            .withEndAction { setRowSwipeLayersVisible(v, false) }
            .start()
        if (openSwipeView === v) openSwipeView = null
    }

    private fun settleSwipeRow(face: View, revealW: Int, archiveW: Int) {
        val tx = face.translationX
        when {
            tx > revealW * SWIPE_SNAP_THRESHOLD_RATIO -> {
                face.animate().translationX(revealW.toFloat()).setDuration(SWIPE_ANIM_DURATION_MS).start()
                openSwipeView = face
            }
            tx < -archiveW * SWIPE_SNAP_THRESHOLD_RATIO -> {
                face.animate().translationX(-archiveW.toFloat()).setDuration(SWIPE_ANIM_DURATION_MS).start()
                openSwipeView = face
            }
            else -> closeSwipeRow(face)
        }
    }

    /**
     * Touch handling for one pinned tab row: the horizontal swipes
     * (right = reveal the pin/favorite buttons, left = reveal the
     * archive button), plus the long-press drag. Arming is the
     * framework's long-press listener (v11), whose own drift
     * tolerance judges the press, so a natural hold — which always
     * drifts a few millimetres — still arms. The hand-rolled timer
     * that used to decide this cancelled itself on any drift past
     * ±10dp, and for vertical drift there was not even a fallback:
     * these rows sit directly in the sidebar, not in a scroll
     * container, so the press died silently. Once armed, moving
     * starts a drag (see the drag controller); releasing in place
     * opens the tab menu the long-press used to open directly.
     */
    private fun installRowSwipe(content: View, tab: TabData, revealW: Int) {
        val archiveW = dp(SWIPE_REVEAL_OFFSET_DP)
        var downRawX = 0f
        var downRawY = 0f
        var startTx = 0f
        var decided = false
        var horizontal = false
        var armed = false
        var dragging = false

        fun disarm() {
            if (armed && !dragging) {
                (content.parent as? View)?.let { it.scaleX = 1f; it.scaleY = 1f }
            }
            armed = false
        }
        fun swipeEnd() = settleSwipeRow(content, revealW, archiveW)

        content.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Only one row open at a time.
                    openSwipeView?.let { if (it !== v) closeSwipeRow(it) }
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startTx = v.translationX
                    decided = false; horizontal = false
                    armed = false; dragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when {
                        dragging -> {
                            dragMove(ev.rawX, ev.rawY)
                            true
                        }
                        armed && (abs(dx) > dpF(6) || abs(dy) > dpF(6)) -> {
                            dragging = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            beginTabDrag(v, tab, downRawX, downRawY)
                            dragMove(ev.rawX, ev.rawY)
                            true
                        }
                        // Vertical travel starts the drag on the same 6dp
                        // movement threshold across shelf, flow, and grid.
                        !decided && abs(dy) > dpF(6) && abs(dy) > abs(dx) -> {
                            decided = true
                            dragging = true
                            v.cancelLongPress()
                            if (v.translationX != 0f) {
                                v.translationX = 0f
                                setRowSwipeLayersVisible(v, false)
                                if (openSwipeView === v) openSwipeView = null
                            }
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            beginTabDrag(v, tab, downRawX, downRawY)
                            dragMove(ev.rawX, ev.rawY)
                            true
                        }
                        else -> {
                            if (!decided) {
                                if (abs(dx) > dpF(6) && abs(dx) >= abs(dy)) {
                                    decided = true; horizontal = true
                                    v.cancelLongPress()
                                    v.parent?.requestDisallowInterceptTouchEvent(true)
                                    setRowSwipeLayersVisible(v, true)
                                }
                            }
                            if (horizontal) {
                                v.translationX = (startTx + dx).coerceIn(-archiveW.toFloat(), revealW.toFloat())
                                true
                            } else {
                                false
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    when {
                        dragging -> {
                            dragging = false; armed = false
                            endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                            true
                        }
                        armed -> {
                            disarm()
                            true
                        }
                        horizontal -> {
                            swipeEnd()
                            true
                        }
                        else -> false
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    when {
                        dragging -> {
                            dragging = false; armed = false
                            cancelDrag()
                            true
                        }
                        else -> {
                            disarm()
                            if (horizontal) {
                                swipeEnd()
                                true
                            } else {
                                false
                            }
                        }
                    }
                }
                else -> false
            }
        }
    }

    private fun rebuildPinned() {
        if (!uiReady) return
        pinnedBox.removeAllViews()
        space.tabs.filter { it.pinned && !state.isFavoriteUrl(it.url) }.forEach { pinnedBox.addView(tabRow(it)) }
        pinnedBox.visibility = if (stockExpanded) View.VISIBLE else View.GONE
    }

    /** The tab list's data is the adapter's flattened item list
     *  (v10): folder headers with their visible children, then the
     *  unfiled tabs, then the create-folder footer. Rebuilding means
     *  re-deriving that list from state and handing it over. */
    private fun rebuildTabList() {
        if (!uiReady) return
        tabAdapter.submit(buildTabListItems())
    }

    private fun buildTabListItems(): MutableList<TabListItem> {
        val items = mutableListOf<TabListItem>()
        val sp = space
        for (folder in sp.folders) {
            items += TabListItem.FolderItem(folder)
            if (folder.expanded) {
                sp.tabs.filter { !it.pinned && it.folderId == folder.id && !state.isFavoriteUrl(it.url) }
                    .forEach { items += TabListItem.TabItem(it, indent = 1) }
            }
        }
        sp.tabs.filter { !it.pinned && it.folderId == null && !state.isFavoriteUrl(it.url) }
            .forEach { items += TabListItem.TabItem(it, indent = 0) }
        return items
    }

    // ---- Tab list on RecyclerView (v10) --------------------------------------
    // The list used to be hand-stacked Views with a fully custom touch
    // and drag implementation. It now rides on RecyclerView +
    // ItemTouchHelper, which is where the drag's make-room animation
    // and edge auto-scroll come from — the two things the custom code
    // could not do well. The division of labour:
    // - ItemTouchHelper owns the drag itself, started by its own
    //   standard long-press handling (v11; the row-side timer that
    //   used to arm it lost its race against the list's scrolling —
    //   see installTabRowTouch). Swipe directions are disabled in
    //   the helper: the button-reveal swipe (right = stock / grid,
    //   left = archive) does not map onto ItemTouchHelper's dismiss
    //   model, so the rows keep a slim custom horizontal handler for
    //   that, as before.
    // - Dropping a dragged row on the grid registers a tile, and on
    //   the shelf stocks the tab: the verdicts are hit-tested from
    //   the finger during the helper's draw passes, latched at
    //   finger-release, and carried out in clearView.
    // - What the user SEES being carried is not the row but a
    //   MorphGhost (v16): at selection the row goes invisible and
    //   the ghost — anchored to the finger's raw coordinates, and
    //   morphing toward the tile shape near the grid — travels in
    //   its place. The helper's swap bookkeeping is untouched.
    // The shelf rows above the list keep the previous custom
    // implementation (tabRow / installRowSwipe); they are few, fixed
    // in place, and were not the rough part.

    internal sealed class TabListItem {
        class FolderItem(val folder: FolderData) : TabListItem()
        class TabItem(val tab: TabData, val indent: Int) : TabListItem()
        object CreateFolderItem : TabListItem()
    }

    private inner class TabListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: MutableList<TabListItem> = mutableListOf()

        fun submit(newItems: MutableList<TabListItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        fun moveItem(from: Int, to: Int) {
            val item = items.removeAt(from)
            items.add(to, item)
            notifyItemMoved(from, to)
        }

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is TabListItem.FolderItem -> 0
            is TabListItem.TabItem -> 1
            TabListItem.CreateFolderItem -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> {
                    val row = createFolderRowView()
                    FolderRowHolder(row).also { row.tag = it }
                }
                2 -> CreateFolderHolder(createCreateFolderRowView())
                else -> {
                    val wrap = createTabRowView()
                    TabRowHolder(wrap).also { wrap.tag = it }
                }
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is TabListItem.FolderItem -> (holder as FolderRowHolder).bind(item.folder)
                is TabListItem.TabItem -> (holder as TabRowHolder).bind(item)
                TabListItem.CreateFolderItem -> Unit
            }
        }
    }

    private inner class FolderRowHolder(val row: LinearLayout) :
        RecyclerView.ViewHolder(row) {
        val chevron: TextView = row.getChildAt(0) as TextView
        val nameText: TextView = row.getChildAt(1) as TextView
        val countText: TextView = row.getChildAt(2) as TextView
        var folder: FolderData? = null

        fun bind(f: FolderData) {
            folder = f
            chevron.text = if (f.expanded) "▾" else "▸"
            nameText.text = f.name
            countText.text =
                space.tabs.count { !it.pinned && it.folderId == f.id }.toString()
            folderHeaderViews[f.id] = row
        }
    }

    private fun createFolderRowView(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(9), dp(4), dp(9))
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        row.addView(TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        })
        row.addView(TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(TextView(this).apply {
            textSize = 12.5f
            setTextColor(muted)
            setPadding(dp(4), 0, dp(4), 0)
        })
        row.setOnClickListener {
            val f = (row.tag as? FolderRowHolder)?.folder ?: return@setOnClickListener
            f.expanded = !f.expanded
            saveState()
            rebuildTabList()
        }
        row.setOnLongClickListener {
            val f = (row.tag as? FolderRowHolder)?.folder ?: return@setOnLongClickListener false
            showFolderMenu(f)
            true
        }
        return row
    }

    private inner class CreateFolderHolder(view: View) : RecyclerView.ViewHolder(view)

    private fun createCreateFolderRowView(): TextView = TextView(this).apply {
        text = "＋  フォルダを作成"
        textSize = 14.5f
        setTextColor(muted)
        setPadding(dp(4), dp(10), dp(4), dp(10))
        layoutParams = RecyclerView.LayoutParams(-1, -2)
        setOnClickListener { promptNewFolder() }
    }

    internal inner class TabRowHolder(val wrap: FrameLayout) :
        RecyclerView.ViewHolder(wrap) {
        val face: LinearLayout = wrap.getChildAt(2) as LinearLayout
        val titleText: TextView = face.getChildAt(1) as TextView
        val favIcon: Grid2x2IconView =
            ((wrap.getChildAt(1) as LinearLayout).getChildAt(1) as FrameLayout)
                .getChildAt(0) as Grid2x2IconView
        var tab: TabData? = null
        var item: TabListItem.TabItem? = null

        fun bind(it: TabListItem.TabItem) {
            val t = it.tab
            val indent = it.indent
            tab = t
            item = it
            // A recycled row starts closed and unswiped, whatever the
            // previous occupant was doing.
            if (openSwipeView === face) openSwipeView = null
            face.translationX = 0f
            val isActive = space.activeTab()?.id == t.id
            face.background = if (isActive) rounded(tileSel, 10) else null
            setRowSwipeLayersVisible(face, false)
            face.setPadding(dp(4 + indent * 14), 0, dp(4), 0)
            titleText.text = t.displayTitle
            titleText.setTextColor(if (isActive) textMain else muted)
            face.removeViewAt(0)
            face.addView(faviconDot(t.url), 0)
            favIcon.filled = state.favorites.any { it.url == t.url }
        }
    }

    /** Build one list row's structure (the unpinned variant of
     *  tabRow: archive layer, pin/favorite layer, face). All actions
     *  delegate to the holder currently bound to the row, reached
     *  through the wrap's tag, so recycling needs no rewiring. */
    private fun createTabRowView(): FrameLayout {
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = RecyclerView.LayoutParams(-1, tabRowH)
        }
        fun holder(): TabRowHolder? = wrap.tag as? TabRowHolder

        val rightActions = buildRightSwipeActions(
            onArchive = { holder()?.tab?.let { archiveTab(it) } },
            onRename = {
                val h = holder() ?: return@buildRightSwipeActions
                val t = h.tab ?: return@buildRightSwipeActions
                closeSwipeRow(h.face)
                promptRenameTab(t)
            }
        )
        wrap.addView(rightActions, FrameLayout.LayoutParams(dp(SWIPE_ACTIONS_WIDTH_DP), tabRowH).apply {
            gravity = Gravity.END
        })

        val actions = buildLeftSwipeActions(
            isPinned = false,
            isFav = false,
            onPin = { holder()?.tab?.let { togglePin(it) } },
            onFav = { holder()?.tab?.let { toggleFavorite(it) } }
        )
        wrap.addView(actions, FrameLayout.LayoutParams(dp(SWIPE_ACTIONS_WIDTH_DP), tabRowH).apply {
            gravity = Gravity.START
        })

        val face = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            translationX = 0f
            setOnClickListener { v ->
                if (v.translationX != 0f) closeSwipeRow(v)
                else holder()?.tab?.let { selectTab(it) }
            }
        }
        face.addView(View(this), LinearLayout.LayoutParams(dp(24), dp(24))) // favicon slot
        face.addView(TextView(this).apply {
            textSize = 15.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(11), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        face.addView(TextView(this).apply {
            text = "✕"
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { holder()?.tab?.let { closeTab(it) } }
        })
        wrap.addView(face, FrameLayout.LayoutParams(-1, tabRowH))
        installTabRowTouch(face)
        return wrap
    }

    /**
     * Touch handling for a RecyclerView tab row: only the horizontal
     * button-reveal swipes live here (right = pin / favorite, left =
     * archive, as in installRowSwipe). Dragging is the framework's
     * own long-press drag (v11, see the helper's
     * isLongPressDragEnabled): its detection sits in the
     * RecyclerView's interception, ahead of the scroll decision, so
     * it cannot lose the race the hand-rolled timer that used to arm
     * it here kept losing — the timer needed the finger to stay
     * within ±10dp for the whole long-press timeout, while the
     * RecyclerView claimed the stream for scrolling after ~8dp of
     * vertical drift and cancelled the press before it could arm.
     * A stationary long-press therefore no longer opens the tab menu
     * on list rows; the menu was retired with the timer because
     * every item it offered has another route (pin / favorite = the
     * swipe buttons, folder move = the drag itself, close = the ✕
     * button). Vertical movement is left to the RecyclerView's
     * scrolling; its interception cancels this listener, which then
     * just settles the swipe state.
     */
    private fun installTabRowTouch(face: View) {
        val archiveW = dp(SWIPE_REVEAL_OFFSET_DP)
        val revealW = dp(SWIPE_REVEAL_OFFSET_DP)
        var downRawX = 0f
        var downRawY = 0f
        var startTx = 0f
        var decided = false
        var horizontal = false
        var dragging = false

        fun swipeEnd() = settleSwipeRow(face, revealW, archiveW)

        face.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    openSwipeView?.let { if (it !== v) closeSwipeRow(it) }
                    downRawX = ev.rawX; downRawY = ev.rawY
                    lastTouchRawX = ev.rawX; lastTouchRawY = ev.rawY
                    startTx = v.translationX
                    decided = false; horizontal = false; dragging = false
                    // Claim the touch stream from RecyclerView up front so
                    // vertical drags never lose the race to RecyclerView's
                    // 8dp scroll touchSlop on a fast move step.
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    lastTouchRawX = ev.rawX; lastTouchRawY = ev.rawY
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when {
                        dragging -> {
                            dragMove(ev.rawX, ev.rawY)
                            true
                        }
                        !decided && abs(dy) > dpF(6) && abs(dy) > abs(dx) -> {
                            val tab = ((v.parent as? View)?.tag as? TabRowHolder)?.tab
                            if (tab != null) {
                                decided = true
                                dragging = true
                                v.cancelLongPress()
                                if (v.translationX != 0f) {
                                    v.translationX = 0f
                                    if (openSwipeView === v) openSwipeView = null
                                }
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                beginTabDrag(v, tab, downRawX, downRawY)
                                dragMove(ev.rawX, ev.rawY)
                                true
                            } else false
                        }
                        else -> {
                            if (!decided && abs(dx) > dpF(6) && abs(dx) >= abs(dy)) {
                                decided = true; horizontal = true
                                v.cancelLongPress()
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                setRowSwipeLayersVisible(v, true)
                            }
                            if (horizontal) {
                                v.translationX =
                                    (startTx + dx).coerceIn(-archiveW.toFloat(), revealW.toFloat())
                                true
                            } else {
                                false
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    when {
                        dragging -> {
                            dragging = false
                            endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                            true
                        }
                        horizontal -> {
                            swipeEnd()
                            true
                        }
                        else -> false
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    when {
                        dragging -> {
                            dragging = false
                            cancelDrag()
                            true
                        }
                        horizontal -> {
                            swipeEnd()
                            true
                        }
                        else -> false
                    }
                }
                else -> false
            }
        }
    }

    private var dragTabItem: TabListItem.TabItem? = null
    private var dragOverFav = false
    private var dragOverShelf = false

    // Drag bookkeeping (v11). listDragActive spans an ItemTouchHelper
    // drag from selection to clearView; favDropLatched freezes the
    // favorites-grid verdict at the moment the finger is released
    // (see onSelectedChanged); dragStartIndex lets the drop handler
    // tell a real move from a stationary long-press.
    private var listDragActive = false
    private var favDropLatched = false
    private var dragStartIndex = -1

    // The list drag's carried element (v16): at selection the helper
    // hands the drag to a MorphGhost (the same single ghost the
    // shelf / tile drags carry) and the row itself goes invisible.
    // The helper still owns the gesture — swap detection, make-room,
    // auto-scroll — but the ghost is glued to the finger's raw
    // coordinates on every draw pass, anchored by the grab fraction,
    // so the layout recomputation at each item swap can no longer
    // teleport what the user sees (the pre-v16 warp). shelfDropLatched
    // is the shelf verdict, frozen at finger-release like the grid's.
    private var listGhost: MorphGhost? = null
    private var shelfDropLatched = false
    private var listGrabFracX = 0.5f
    private var listGrabFracY = 0.5f

    // The latest raw touch point, recorded by observation only (the
    // row faces on the way down, the RecyclerView itself once it has
    // intercepted the stream for the helper). The ghost's position
    // and the area verdicts are computed from the finger itself, not
    // from the dragged row's centre (v16).
    private var lastTouchRawX = 0f
    private var lastTouchRawY = 0f

    /** True while either drag system holds a gesture: the
     *  ItemTouchHelper list drag or the hand-rolled ghost drag
     *  (pinned rows / favorite tiles, see the drag controller below).
     *  Sidebar rebuilds are suspended for the duration, because a
     *  rebuild detaches the views the drag is holding. */
    internal val dragInProgress: Boolean get() = listDragActive || drag.ghostDragActive

    private val tabTouchHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun getMovementFlags(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder
        ): Int {
            val drag = if (viewHolder is TabRowHolder) {
                ItemTouchHelper.UP or ItemTouchHelper.DOWN
            } else {
                0
            }
            return makeMovementFlags(drag, 0)
        }

        // Unified press-and-move drag: flow starts on the same 10dp
        // movement threshold as shelf and grid (see installTabRowTouch),
        // never on a long-press wait.
        override fun isLongPressDragEnabled(): Boolean = false
        override fun isItemViewSwipeEnabled(): Boolean = false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) {
                return false
            }
            tabAdapter.moveItem(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(
            viewHolder: RecyclerView.ViewHolder?,
            actionState: Int
        ) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG &&
                viewHolder is TabRowHolder
            ) {
                listDragActive = true
                favDropLatched = false
                shelfDropLatched = false
                dragOverFav = false
                dragOverShelf = false
                dragTabItem = viewHolder.item
                dragStartIndex = viewHolder.bindingAdapterPosition
                // A row picked up while swiped open starts closed.
                if (viewHolder.face.translationX != 0f) {
                    viewHolder.face.translationX = 0f
                    if (openSwipeView === viewHolder.face) openSwipeView = null
                }
                // Hand the carried element to the ghost (v16): the
                // row goes invisible (its layout slot still takes
                // part in the helper's make-room), and the ghost —
                // created at the row's exact size and place, anchored
                // by where the finger actually grabbed it — is what
                // travels from here on.
                val itemView = viewHolder.itemView
                val rootLoc = IntArray(2)
                root.getLocationOnScreen(rootLoc)
                drag.dragRootX = rootLoc[0]; drag.dragRootY = rootLoc[1]
                val r = screenRect(itemView)
                listGrabFracX = if (r.width() > 0) {
                    ((lastTouchRawX - r.left) / r.width()).coerceIn(0f, 1f)
                } else 0.5f
                listGrabFracY = if (r.height() > 0) {
                    ((lastTouchRawY - r.top) / r.height()).coerceIn(0f, 1f)
                } else 0.5f
                val tab = viewHolder.item?.tab ?: return
                val ghost = buildMorphGhostForTab(tab, itemView.width)
                listGhost = ghost
                root.addView(ghost, FrameLayout.LayoutParams(itemView.width, tabRowH))
                captureFavSlots(null)
                captureShelfSlots(null)
                positionListGhost(lastTouchRawX, lastTouchRawY)
                itemView.alpha = 0f
            } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE &&
                viewHolder == null && listDragActive
            ) {
                // The finger has just been released (this fires
                // before the settle animation runs). Latch the area
                // verdicts from the last actively tracked position
                // now: during the settle the draw passes report the
                // row travelling back to its slot, which is not where
                // the user dropped it (v11).
                favDropLatched = dragOverFav
                shelfDropLatched = dragOverShelf
            }
        }

        override fun onChildDraw(
            c: Canvas,
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            dX: Float,
            dY: Float,
            actionState: Int,
            isCurrentlyActive: Boolean
        ) {
            // The helper's own drawing is NOT called (v16): it would
            // translate the dragged row, which is invisible — the
            // ghost is the carried element now. While the finger
            // drives, the ghost is anchored to the finger's raw
            // coordinates. During the settle (finger up) it follows
            // the helper's own geometry (the row's layout position
            // plus dX/dY) back to the slot, so the hand-back at
            // clearView is seamless.
            if (actionState != ItemTouchHelper.ACTION_STATE_DRAG) return
            val ghost = listGhost ?: return
            if (isCurrentlyActive) {
                positionListGhost(lastTouchRawX, lastTouchRawY)
            } else {
                val rvLoc = IntArray(2)
                recyclerView.getLocationOnScreen(rvLoc)
                ghost.x = (rvLoc[0] + viewHolder.itemView.left + dX - drag.dragRootX)
                ghost.y = (rvLoc[1] + viewHolder.itemView.top + dY - drag.dragRootY)
            }
        }

        override fun clearView(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder
        ) {
            super.clearView(recyclerView, viewHolder)
            // Hand the element back: ghost out, row visible again.
            listGhost?.let { root.removeView(it) }
            listGhost = null
            viewHolder.itemView.alpha = 1f
            // The drag is over: drop the guard flag first so the
            // drop handler's rebuild is not suspended by it.
            listDragActive = false
            finishTabListDrag()
        }
    })

    /** Position the list drag's ghost for the current finger point:
     *  morph by the finger's distance to the grid, anchor by the
     *  grab fraction, and refresh the area verdicts (grid / shelf)
     *  from the finger itself. */
    private fun positionListGhost(rawX: Float, rawY: Float) {
        val ghost = listGhost ?: return
        ghost.applyMorph(morphForPoint(rawX, rawY))
        ghost.x = rawX - drag.dragRootX - listGrabFracX * ghost.morphW
        ghost.y = rawY - drag.dragRootY - listGrabFracY * ghost.morphH
        updateDragFavHover(rawX, rawY)
        updateDragShelfHover(rawX, rawY)
        updateCrossAreaDisplacement(rawX, rawY)
    }

    /** While a row is dragged, highlight the grid when the finger is
     *  over it — a drop target the helper itself cannot know about.
     *  Judged by the finger, not the row's centre (v16). */
    private fun updateDragFavHover(rawX: Float, rawY: Float) {
        if (!::favBox.isInitialized || !favBox.isAttachedToWindow) return
        val over = screenRect(favBox).contains(rawX.toInt(), rawY.toInt())
        if (over == dragOverFav) return
        dragOverFav = over
    }

    /** The shelf as a drop target (v16): highlight it while the
     *  finger is over it. An empty shelf has no height of its own,
     *  so its rect is extended by one row — the place the first
     *  stocked row would appear, directly under the space header. */
    private fun updateDragShelfHover(rawX: Float, rawY: Float) {
        if (!::pinnedBox.isInitialized || !pinnedBox.isAttachedToWindow) return
        val r = screenRect(pinnedBox)
        if (r.height() == 0) r.bottom = r.top + tabRowH
        val over = r.contains(rawX.toInt(), rawY.toInt())
        if (over == dragOverShelf) return
        dragOverShelf = over
        pinnedBox.background = if (over && drag.shelfSlotViews.isEmpty()) rounded(tileSel, 10, accent, 2) else null
    }

    /** Drop handling for a tab-list drag. Over the grid — judged by
     *  the verdict latched at finger-release, not by where the
     *  settle animation left the row (v11) — the tab is registered
     *  as a tile and the drag's reordering is discarded (the v8
     *  rule). Over the shelf (v16, likewise latched) the tab is
     *  stocked. Anywhere else, the adapter's final
     *  visual order becomes the tab order; the dragged tab alone
     *  changes folders, taking the folder of whatever ended up
     *  directly above it — a folder header means that folder, a tab
     *  means that tab's folder, the very top means unfiled (the v8
     *  drop-on-a-row rule, generalised). The folder inheritance only
     *  applies when the row actually moved: with the framework's
     *  long-press drag (v11) a stationary press also runs this
     *  handler, and the flattened list places the unfiled tabs below
     *  every folder, so reading the neighbour above an unmoved first
     *  unfiled tab would file it into a folder it never entered. */
    private fun finishTabListDrag() {
        val dragged = dragTabItem
        dragTabItem = null
        val overFav = favDropLatched
        favDropLatched = false
        dragOverFav = false
        favBox.background = null
        val overShelf = shelfDropLatched
        shelfDropLatched = false
        dragOverShelf = false
        if (::pinnedBox.isInitialized) pinnedBox.background = null
        if (dragged == null) return
        val tab = dragged.tab
        if (overFav) {
            val insertAt = drag.favInsertIdx
            resetAllDisplacements()
            if (state.favorites.none { it.url == tab.url }) {
                val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
                val entry = FavoriteData(tab.title.ifBlank { host }, tab.url)
                val pos = (insertAt ?: state.favorites.size).coerceIn(0, state.favorites.size)
                state.favorites.add(pos, entry)
            }
            saveState()
            refreshSidebarDynamic()
            return
        }
        if (overShelf) {
            // Stocked (v16): the tab leaves the list for the shelf,
            // landing at the slot that opened under the finger. The
            // list's reordering is discarded, as with the grid drop.
            val insertAt = drag.shelfInsertIdx
            resetAllDisplacements()
            tab.pinned = true
            tab.folderId = null
            val listed = tabAdapter.items.filterIsInstance<TabListItem.TabItem>()
                .map { it.tab.id }.toHashSet()
            val pinnedNow = space.tabs.filter { it.pinned && it.id != tab.id }.toMutableList()
            val pos = (insertAt ?: pinnedNow.size).coerceIn(0, pinnedNow.size)
            pinnedNow.add(pos, tab)
            val newTabs = mutableListOf<TabData>()
            newTabs += pinnedNow
            newTabs += tabAdapter.items.filterIsInstance<TabListItem.TabItem>()
                .map { it.tab }.filter { it.id != tab.id }
            newTabs += space.tabs.filter { !it.pinned && it.id !in listed && it.id != tab.id }
            space.tabs.clear()
            space.tabs.addAll(newTabs)
            saveState()
            refreshSidebarDynamic()
            return
        }
        resetAllDisplacements()
        val items = tabAdapter.items
        val idx = items.indexOf(dragged)
        if (idx >= 0 && idx != dragStartIndex) {
            tab.folderId = when (val above = items.getOrNull(idx - 1)) {
                is TabListItem.FolderItem -> above.folder.id
                is TabListItem.TabItem -> above.tab.folderId
                else -> null
            }
        }
        dragStartIndex = -1
        val inList = items.filterIsInstance<TabListItem.TabItem>()
            .map { it.tab.id }.toHashSet()
        val newTabs = mutableListOf<TabData>()
        newTabs += space.tabs.filter { it.pinned }
        newTabs += items.filterIsInstance<TabListItem.TabItem>().map { it.tab }
        newTabs += space.tabs.filter { !it.pinned && it.id !in inList }
        space.tabs.clear()
        space.tabs.addAll(newTabs)
        saveState()
        refreshSidebarDynamic()
    }

    private fun showFolderMenu(folder: FolderData) {
        showDarkMenuDialog(folder.name, listOf("このフォルダに新しいタブ", "フォルダを削除（タブは外に出ます）")) { which ->
            when (which) {
                0 -> addTab(folder.id)
                1 -> {
                    space.tabs.forEach { if (it.folderId == folder.id) it.folderId = null }
                    space.folders.remove(folder)
                    saveState()
                    refreshSidebarDynamic()
                }
            }
        }
    }

    /** Name-input popup for a new folder; returns the created folder via callback. */
    private fun promptNewFolder(onCreated: ((FolderData) -> Unit)? = null) {
        showDarkCenterInputDialog(
            title = "フォルダを作成",
            hintText = "フォルダ名",
            positiveLabel = "作成"
        ) { name ->
            if (name.isNotEmpty()) {
                val folder = FolderData(state.newId(), name)
                space.folders += folder
                saveState()
                refreshSidebarDynamic()
                onCreated?.invoke(folder)
            }
        }
    }

    internal fun refreshSidebarDynamic() {
        if (!uiReady) return
        // During a drag the sidebar is the drag's stage: rebuilding
        // it would detach the dragged row / tile and recycle the list
        // under the finger, killing the gesture (v11). Every drop
        // path clears its drag flag before calling this, so the
        // settled state is still rendered in full.
        if (dragInProgress) return
        openSwipeView = null // rows are rebuilt below; any open swipe row is gone
        // A space with zero tabs must still rebuild the sidebar (empty
        // lists, current space header); returning early here left the
        // previous space's rows on screen. Only the address text needs
        // an active tab.
        val cur = space.activeTab()
        if (cur != null && !addressEdit.hasFocus()) {
            val display = if (isNewTabUrl(cur.url)) "" else (Uri.parse(cur.url).host ?: cur.url)
            addressEdit.setText(display)
        }
        applySpaceThemeBackground()
        if (commandBarVisible) {
            applyCommandBarTheme()
            refreshCommandBarResults()
        }
        rebuildFavorites()
        rebuildSpaceHeader()
        rebuildPinned()
        rebuildTabList()
        rebuildSpaceIndicators()
        syncSettingsSwitches()
    }

    // ---- Tab pin / favorite toggles (long-press menu and swipe buttons) --------
    private fun togglePin(tab: TabData) {
        if (tab.pinned) {
            tab.pinned = false
        } else {
            tab.pinned = true
            tab.folderId = null
        }
        saveState()
        refreshSidebarDynamic()
    }

    private fun toggleFavorite(tab: TabData) {
        if (state.favorites.any { it.url == tab.url }) {
            state.favorites.removeAll { it.url == tab.url }
        } else {
            val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
            state.favorites += FavoriteData(tab.title.ifBlank { host }, tab.url)
        }
        saveState()
        refreshSidebarDynamic()
    }

    private fun promptRenameTab(tab: TabData) {
        showDarkCenterInputDialog(
            title = "タブ名を変更",
            hintText = "タブ名（空欄で元のタイトルに戻す）",
            initial = tab.displayTitle,
            positiveLabel = "保存",
            selectAllOnFocus = true
        ) { name ->
            tab.customTitle = name.takeIf { it.isNotEmpty() }
            saveState()
            refreshSidebarDynamic()
        }
    }

    // ---- Tab long-press menu ---------------------------------------------------
    private fun showTabMenu(tab: TabData) {
        val isFav = state.favorites.any { it.url == tab.url }
        val items = mutableListOf<String>()
        items += if (tab.pinned) "ストックを外す" else "ストックする"
        items += if (isFav) "グリッドから外す" else "グリッドに追加"
        if (!tab.pinned) items += "フォルダへ移動"
        if (!tab.pinned) items += "タブを閉じる"
        showDarkMenuDialog(tab.displayTitle, items) { which ->
            when (items[which]) {
                "ストックする", "ストックを外す" -> togglePin(tab)
                "グリッドに追加", "グリッドから外す" -> toggleFavorite(tab)
                "フォルダへ移動" -> showMoveToFolder(tab)
                "タブを閉じる" -> closeTab(tab)
            }
            saveState()
            refreshSidebarDynamic()
        }
    }

    private fun showMoveToFolder(tab: TabData) {
        val sp = space
        val labels = mutableListOf<String>()
        labels += "フォルダなし"
        sp.folders.forEach { labels += it.name }
        labels += "新しいフォルダ…"
        showDarkMenuDialog("フォルダへ移動", labels) { which ->
            when {
                which == 0 -> tab.folderId = null
                which == labels.lastIndex -> {
                    promptNewFolder { created ->
                        tab.folderId = created.id
                        saveState()
                        refreshSidebarDynamic()
                    }
                    return@showDarkMenuDialog
                }
                else -> tab.folderId = sp.folders[which - 1].id
            }
            saveState()
            refreshSidebarDynamic()
        }
    }

    /** Algorithmic darkening only (API 33+); no CSS-filter inversion. */
    internal fun applyDarkMode() {
        if (Build.VERSION.SDK_INT >= 33) {
            for (wv in webViewPool.values) {
                wv.settings.isAlgorithmicDarkeningAllowed = state.darkMode
            }
        }
    }

    // ---- Tab operations -----------------------------------------------------------
    /**
     * Entrance for page changes other than the left swipe — a new tab
     * from the float button and tab switches alike: a plain short
     * fade, no sideways motion. Only the swipe path slides (via the
     * finger-tracked preview in the page gestures), because only
     * there does the finger's movement give the motion a meaning.
     */
    internal fun animatePageFade() {
        webView.animate().cancel()
        webView.translationX = 0f
        webView.alpha = 0f
        webView.animate().alpha(1f).setDuration(200).start()
    }

    /**
     * Safari-style back / forward transition: captures the outgoing
     * page into a temporary ImageView snapshot so the two layers
     * slide independently with a parallax reveal and soft edge shadow
     * instead of translating a single fading WebView.
     * - back: the snapshot slides out to the right while the WebView
     *   (destination) slides in from slightly left (-28%) underneath.
     * - forward: the snapshot slides slightly left (-28%) underneath
     *   while the WebView (destination) slides in from the right.
     */
    private var navSnapshotView: android.widget.ImageView? = null

    private fun captureWebViewSnapshot(): android.graphics.Bitmap? {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) return null
        return try {
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            webView.draw(canvas)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun animateNavSlide(backward: Boolean, snapshot: android.graphics.Bitmap?) {
        val w = pageWidth().toFloat()
        webView.animate().cancel()
        navSnapshotView?.let { old ->
            old.animate().cancel()
            root.removeView(old)
            navSnapshotView = null
        }
        if (snapshot == null) {
            val dist = w * 0.35f
            webView.translationX = if (backward) -dist else dist
            webView.alpha = 0.55f
            webView.animate().translationX(0f).alpha(1f).setDuration(220)
                .withEndAction {
                    webView.translationX = 0f
                    webView.alpha = 1f
                }
                .start()
            return
        }
        val overlay = android.widget.ImageView(this).apply {
            setImageBitmap(snapshot)
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
            elevation = if (backward) dpF(6) else 0f
            isClickable = false
        }
        navSnapshotView = overlay
        val webIndex = root.indexOfChild(webContainer).coerceAtLeast(0)
        // Back: snapshot ABOVE webContainer so outgoing page slides off to reveal destination.
        // Forward: snapshot BELOW webContainer so incoming page slides over the outgoing page.
        val insertIndex = if (backward) webIndex + 1 else webIndex
        root.addView(overlay, insertIndex, FrameLayout.LayoutParams(-1, -1))

        val parallax = w * 0.28f
        val duration = 260L
        val interp = android.view.animation.DecelerateInterpolator()

        if (backward) {
            overlay.translationX = 0f
            webView.translationX = -parallax
            webView.alpha = 1f
            overlay.animate().translationX(w).setDuration(duration).setInterpolator(interp).start()
            webView.animate().translationX(0f).setDuration(duration).setInterpolator(interp)
                .withEndAction {
                    root.removeView(overlay)
                    if (navSnapshotView === overlay) navSnapshotView = null
                    snapshot.recycle()
                }
                .start()
        } else {
            overlay.translationX = 0f
            webView.translationX = w
            webView.alpha = 1f
            overlay.animate().translationX(-parallax).setDuration(duration).setInterpolator(interp).start()
            webView.animate().translationX(0f).setDuration(duration).setInterpolator(interp)
                .withEndAction {
                    root.removeView(overlay)
                    if (navSnapshotView === overlay) navSnapshotView = null
                    snapshot.recycle()
                }
                .start()
        }
    }

    private fun goBackAnimated() {
        if (!webView.canGoBack()) return
        val snap = captureWebViewSnapshot()
        webView.goBack()
        animateNavSlide(backward = true, snapshot = snap)
    }

    private fun goForwardAnimated() {
        if (!webView.canGoForward()) return
        val snap = captureWebViewSnapshot()
        webView.goForward()
        animateNavSlide(backward = false, snapshot = snap)
    }

    /** Load a page as a consequence of tab management (a switch, a
     *  space change, a close), not as a visit: its finish must not
     *  land in the history. */
    private fun loadUrlQuietly(url: String) {
        suppressNextHistory = true
        webView.loadUrl(url)
    }

    private fun selectTab(tab: TabData) {
        space.activeTabId = tab.id
        showTabWebView(tab, quietInitialLoad = true)
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        animatePageFade()
    }

    private fun addTab(folderId: Long? = null) {
        val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE, folderId = folderId)
        space.tabs += tab
        space.activeTabId = tab.id
        showTabWebView(tab, quietInitialLoad = true)
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        showCommandBar(autoFocus = true)
    }

    /** Open a fresh new-tab search screen on launch or after returning from
     *  background past the configured timeout, reusing the active tab if it
     *  is already an empty new tab. */
    private fun openStartupNewTab() {
        val active = space.activeTab()
        if (active != null && isNewTabUrl(active.url)) {
            showTabWebView(active, quietInitialLoad = true)
            showCommandBar(autoFocus = true)
            return
        }
        if (active != null) {
            commandBarOriginSpaceId = space.id
            commandBarOriginTabId = active.id
        }
        val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
        space.tabs += tab
        space.activeTabId = tab.id
        showTabWebView(tab, quietInitialLoad = true)
        showCommandBar(autoFocus = true)
        saveState()
        refreshSidebarDynamic()
    }

    /** A favorite or a history / archive entry opened as a tab (v8). */
    internal fun addTabWithUrl(url: String, title: String) {
        val tab = TabData(state.newId(), url, title)
        space.tabs += tab
        space.activeTabId = tab.id
        showTabWebView(tab, quietInitialLoad = false)
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        animatePageFade()
    }

    /** Close for real (the ✕ button and the menu): no record is kept,
     *  with a short floating Undo snackbar in case of an accidental tap. */
    private fun closeTab(tab: TabData) {
        val sp = space
        val idx = sp.tabs.indexOf(tab)
        if (idx < 0) return
        val wasActive = sp.activeTab()?.id == tab.id
        val fallbackNewTab = removeTab(tab)
        showUndoSnackbar("「${tab.displayTitle}」を閉じました") {
            restoreRemovedTab(sp, tab, idx, wasActive, fallbackNewTab)
        }
    }

    /** Archive (the left-swipe button): the tab closes, but a record
     *  is kept on the history page, from which it can be reopened. */
    private fun archiveTab(tab: TabData) {
        val sp = space
        val idx = sp.tabs.indexOf(tab)
        if (idx < 0) return
        val wasActive = sp.activeTab()?.id == tab.id
        val ts = System.currentTimeMillis()
        state.addArchive(tab.title.ifBlank { tab.url }, tab.url, ts)
        val fallbackNewTab = removeTab(tab)
        showUndoSnackbar("「${tab.displayTitle}」をアーカイブしました") {
            state.archive.removeAll { it.url == tab.url && it.time == ts }
            restoreRemovedTab(sp, tab, idx, wasActive, fallbackNewTab)
        }
    }

    private fun restoreRemovedTab(
        sp: SpaceData,
        tab: TabData,
        originalIdx: Int,
        wasActive: Boolean,
        fallbackNewTab: TabData?
    ) {
        if (fallbackNewTab != null && isNewTabUrl(fallbackNewTab.url)) {
            sp.tabs.remove(fallbackNewTab)
            destroyTabWebView(fallbackNewTab.id)
        }
        if (sp.tabs.none { it.id == tab.id }) {
            sp.tabs.add(originalIdx.coerceIn(0, sp.tabs.size), tab)
        }
        if (wasActive) {
            sp.activeTabId = tab.id
            if (state.currentSpaceId == sp.id) {
                showTabWebView(tab, quietInitialLoad = false)
            }
        }
        saveState()
        refreshSidebarDynamic()
    }

    private fun removeTab(tab: TabData): TabData? {
        val sp = space
        val idx = sp.tabs.indexOf(tab)
        if (idx < 0) return null
        val wasActive = sp.activeTab()?.id == tab.id
        sp.tabs.removeAt(idx)
        destroyTabWebView(tab.id)
        var createdFallback: TabData? = null
        when {
            sp.tabs.isEmpty() -> {
                val fresh = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
                sp.tabs += fresh
                sp.activeTabId = fresh.id
                createdFallback = fresh
                showTabWebView(fresh, quietInitialLoad = true)
            }
            wasActive -> {
                val next = sp.tabs[minOf(idx, sp.tabs.lastIndex)]
                sp.activeTabId = next.id
                showTabWebView(next, quietInitialLoad = true)
            }
        }
        saveState()
        refreshSidebarDynamic()
        return createdFallback
    }

    private fun clearUnpinnedTabs() {
        val sp = space
        val active = sp.activeTab()
        val removed = sp.tabs.mapIndexedNotNull { idx, t ->
            if (!t.pinned && t !== active) idx to t else null
        }
        if (removed.isEmpty()) return
        removed.forEach { (_, t) -> destroyTabWebView(t.id) }
        sp.tabs.retainAll { it.pinned || it === active }
        if (active != null) sp.activeTabId = active.id
        saveState()
        refreshSidebarDynamic()
        showUndoSnackbar("${removed.size} 件のタブを削除しました") {
            for ((idx, t) in removed) {
                if (sp.tabs.none { it.id == t.id }) {
                    sp.tabs.add(idx.coerceIn(0, sp.tabs.size), t)
                }
            }
            saveState()
            refreshSidebarDynamic()
        }
    }

    internal fun openInActiveTab(url: String) {
        val tab = space.activeTab()
        if (tab != null) {
            if (tab.id == swipeGuardId && url != swipeGuardUrl) {
                swipeGuardId = -1L
                swipeGuardUrl = null
            }
            tab.url = url
            if (isNewTabUrl(url)) {
                tab.title = NEW_TAB_TITLE
                showTabWebView(tab, quietInitialLoad = true)
            } else {
                hideCommandBar()
                val alreadyPooled = webViewPool.containsKey(tab.id)
                val target = acquireWebViewForTab(tab.id)
                if (::webView.isInitialized && webView !== target) {
                    webView.visibility = View.GONE
                    webView.onPause()
                }
                webView = target
                target.visibility = View.VISIBLE
                target.onResume()
                target.translationX = 0f
                target.alpha = 1f
                if (!alreadyPooled || target.url != url) {
                    target.loadUrl(url)
                }
            }
        }
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
    }

    internal fun searchUrlFor(query: String): String =
        CommandSearch.buildSearchUrl(query, state.searchEngine)

    private fun navigateFromAddress() {
        val raw = addressEdit.text.toString().trim()
        if (raw.isEmpty()) return
        val url = if (CommandSearch.looksLikeUrl(raw)) {
            CommandSearch.normalizeUrl(raw)
        } else {
            searchUrlFor(raw)
        }
        openInActiveTab(url)
    }

    companion object {
        const val EXTRA_SEED_FOR_TEST = "ai.muse.archproto.EXTRA_SEED_FOR_TEST"

        const val TAB_ROW_HEIGHT_DP = 50
        const val SWIPE_ACTION_BUTTON_WIDTH_DP = 58
        const val SWIPE_ACTION_GAP_DP = 2
        const val SWIPE_ACTIONS_WIDTH_DP = SWIPE_ACTION_BUTTON_WIDTH_DP * 2 + SWIPE_ACTION_GAP_DP
        const val SWIPE_REVEAL_OFFSET_DP = 126
        const val SWIPE_SNAP_THRESHOLD_RATIO = 0.45f
        const val SWIPE_ANIM_DURATION_MS = 160L

        const val SWIPE_DESC_STOCK = "ストック"
        const val SWIPE_DESC_UNSTOCK = "ストックを外す"
        const val SWIPE_DESC_GRID = "グリッド"
        const val SWIPE_DESC_UNGRID = "グリッドから外す"
        const val SWIPE_DESC_ARCHIVE = "アーカイブ"
        const val SWIPE_DESC_RENAME = "名前を変更"
    }
}
