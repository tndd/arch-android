package ai.muse.archproto

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File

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
    internal val line = Color.rgb(0x45, 0x4A, 0x6E)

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
    internal fun isStateInitialized(): Boolean = ::state.isInitialized
    internal lateinit var faviconCache: FaviconCache
    internal val space: SpaceData get() = state.currentSpace()
    private val stateFile: File get() = File(filesDir, "arch-state.json")
    private val stateFileLock = Any()
    private val stateSaveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val stateSaveExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var pendingSaveRunnable: Runnable? = null

    private fun writeStateJsonToDisk(json: String) {
        synchronized(stateFileLock) {
            try {
                // Write to a temp file and rename over the state file, so a
                // process death mid-write can never leave a truncated state
                // file behind (which the loader would have to discard whole).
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
    }

    internal fun saveState(immediate: Boolean = false) {
        if (!::state.isInitialized) return
        pendingSaveRunnable?.let { stateSaveHandler.removeCallbacks(it) }
        pendingSaveRunnable = null
        if (immediate) {
            val json = try {
                state.toJson().toString()
            } catch (_: Exception) {
                return
            }
            writeStateJsonToDisk(json)
            return
        }
        val r = Runnable {
            pendingSaveRunnable = null
            if (!::state.isInitialized) return@Runnable
            val json = try {
                state.toJson().toString()
            } catch (_: Exception) {
                return@Runnable
            }
            if (!stateSaveExecutor.isShutdown) {
                stateSaveExecutor.execute { writeStateJsonToDisk(json) }
            }
        }
        pendingSaveRunnable = r
        stateSaveHandler.postDelayed(r, 120L)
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
    internal lateinit var webContainer: FrameLayout
    internal lateinit var pageProgressBar: View
    internal lateinit var pullRefreshBadge: FrameLayout
    internal lateinit var pullRefreshIcon: View
    internal lateinit var webView: WebView
    internal lateinit var webViewManager: WebViewPoolManager
    internal val webViewPool: LinkedHashMap<Long, WebView> get() = webViewManager.pool
    internal lateinit var scrim: View
    internal lateinit var sidebar: LinearLayout
    internal lateinit var sidebarPinBtn: FrameLayout
    internal lateinit var sidebarPinIcon: SidebarPinIconView
    internal lateinit var addressEdit: EditText
    internal lateinit var favBox: LinearLayout
    internal lateinit var spaceContentBox: LinearLayout
    internal lateinit var spaceHeaderBox: LinearLayout
    internal lateinit var pinnedBox: LinearLayout
    internal lateinit var spaceIndicatorBox: LinearLayout
    internal lateinit var tabRecycler: RecyclerView
    internal lateinit var tabAdapter: TabListAdapter
    internal var fileChooserCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    internal var fullscreenView: View? = null
    internal var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    internal val fileChooserReqCode = 1001
    internal var pendingRuntimePermissionCallback: ((Boolean) -> Unit)? = null
    internal val pendingBlobDownloads = LinkedHashMap<String, String>()
    internal var activeSheetOverlay: FrameLayout? = null
    internal var activeSheetCard: View? = null
    internal var activeSheetIsCentered = false
    internal var readerOverlay: View? = null
    internal var readerWebView: WebView? = null
    internal var undoSnackbarView: View? = null
    internal var undoSnackbarRunnable: Runnable? = null
    internal var lastTopInset = 0
    internal var lastBottomInset = 0
    internal var lastImeInset = 0
    internal lateinit var settingsController: SettingsController
    internal lateinit var findInPageController: FindInPageController
    internal lateinit var historyController: HistoryController
    internal val overlayPanels = mutableListOf<OverlayPanel>()
    internal lateinit var tabScrollWrap: FrameLayout
    internal var openSwipeView: View? = null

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
    internal var commandBarOriginFavoriteTabId: Long = -1L

    // Lateinit readiness accessors for Kotlin extension files in this package
    internal fun isWebViewInitialized(): Boolean = ::webView.isInitialized
    internal fun isFindInPageInitialized(): Boolean = ::findInPageController.isInitialized
    internal fun isSettingsControllerInitialized(): Boolean = ::settingsController.isInitialized
    internal fun isHistoryControllerInitialized(): Boolean = ::historyController.isInitialized
    internal fun isCommandBarOverlayInitialized(): Boolean = ::commandBarOverlay.isInitialized
    internal fun isCommandBarInputRowInitialized(): Boolean = ::commandBarInputRow.isInitialized
    internal fun isCommandBarResultsBoxInitialized(): Boolean = ::commandBarResultsBox.isInitialized
    internal fun isFavBoxInitialized(): Boolean = ::favBox.isInitialized
    internal fun isWebContainerInitialized(): Boolean = ::webContainer.isInitialized
    internal fun isPullRefreshInitialized(): Boolean = ::pullRefreshBadge.isInitialized
    internal fun isPinnedBoxInitialized(): Boolean = ::pinnedBox.isInitialized
    internal fun isTabRecyclerInitialized(): Boolean = ::tabRecycler.isInitialized
    internal fun isTabScrollWrapInitialized(): Boolean = ::tabScrollWrap.isInitialized

    internal val drag = DragDropState()

    internal var sidebarWidth = 0
    internal var sidebarOpen = false
    internal var sidebarPinnedTwoPane = false
    internal var sidebarDirty = false
    internal fun canUseTwoPane(): Boolean =
        resources.displayMetrics.widthPixels >= dp(TWO_PANE_MIN_WIDTH_DP)
    internal val isTwoPaneActive: Boolean
        get() = sidebarPinnedTwoPane && canUseTwoPane()
    internal var uiReady = false
    private var startupCheckedInCreate = false
    private var pendingViewIntent = false
    private var notifPermissionRequested = false
    private var backInvokedCallback: Any? = null

    internal fun ensureNotificationPermissionForMedia() {
        if (notifPermissionRequested || Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionRequested = true
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1002)
    }

    internal fun stopBackgroundMedia() {
        if (::webViewManager.isInitialized) webViewManager.stopBackgroundMedia()
    }

    private fun dispatchMediaCommand(cmd: String) {
        if (::webViewManager.isInitialized) webViewManager.dispatchMediaCommand(cmd)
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

        webContainer = FrameLayout(this).apply {
            setBackgroundColor(sbBg2)
        }
        root.addView(webContainer, FrameLayout.LayoutParams(-1, -1))
        webViewManager = WebViewPoolManager(this, webContainer)
        pageProgressBar = View(this).apply {
            setBackgroundColor(accent)
            pivotX = 0f
            scaleX = 0f
            alpha = 0f
            elevation = dpF(4)
        }
        webContainer.addView(pageProgressBar, FrameLayout.LayoutParams(-1, dp(3)))
        pullRefreshIcon = IOSRefreshSpinnerView(this, muted, accent)
        pullRefreshBadge = FrameLayout(this).apply {
            background = rounded(tileSel, 20, ThemePaletteFactory.withAlpha(accent, 0x60), 1)
            elevation = dpF(8)
            visibility = View.GONE
            alpha = 0f
            addView(pullRefreshIcon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        webContainer.addView(
            pullRefreshBadge,
            FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        )
        val activeFav = state.activeFavorite()
        val initialTab = space.activeTab() ?: TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE).also {
            space.tabs += it
            space.activeTabId = it.id
        }
        webView = acquireWebViewForTab(activeFav?.tabId ?: initialTab.id)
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
        historyController = HistoryController(this)
        historyController.attachTo(root)
        overlayPanels += historyController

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
        } else if (activeFav != null) {
            showFavoriteWebView(activeFav, quietInitialLoad = true)
        } else {
            showTabWebView(initialTab, quietInitialLoad = true)
        }
        handleIncomingIntent(intent)
        applyTwoPaneLayout()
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
            val routedSpaceId = state.resolveAirTrafficSpaceId(url)
            if (routedSpaceId != null && routedSpaceId != state.currentSpaceId) {
                val targetSpace = state.spaces.firstOrNull { it.id == routedSpaceId }
                if (targetSpace != null) {
                    state.activeFavoriteTabId = -1L
                    state.currentSpaceId = targetSpace.id
                }
            }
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
        when (requestCode) {
            fileChooserReqCode -> {
                val cb = fileChooserCallback
                fileChooserCallback = null
                if (cb != null) {
                    val results = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                    cb.onReceiveValue(results)
                }
            }
            EXPORT_STATE_REQ_CODE -> {
                if (resultCode == RESULT_OK) {
                    data?.data?.let { exportStateToUri(it) }
                }
            }
            IMPORT_STATE_REQ_CODE -> {
                if (resultCode == RESULT_OK) {
                    data?.data?.let { importStateFromUri(it) }
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RUNTIME_PERMISSION_REQ_CODE) {
            val cb = pendingRuntimePermissionCallback
            pendingRuntimePermissionCallback = null
            val allGranted = grantResults.isNotEmpty() &&
                grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            cb?.invoke(allGranted)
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

    internal fun handleExternalScheme(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("about:") || lower.startsWith("data:") || lower.startsWith("javascript:")
        ) {
            return false
        }
        return try {
            val intent = if (lower.startsWith("intent://")) {
                android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME).apply {
                    // Prevent Intent Redirection to non-browsable / internal components.
                    component = null
                    selector = null
                    if (`package` == packageName) `package` = null
                }
            } else {
                android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
            }
            intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            try {
                startActivity(intent)
            } catch (_: Exception) {
                val fallback = intent.getStringExtra("browser_fallback_url")
                if (isSafeFallbackUrl(fallback) && ::webView.isInitialized) {
                    webView.loadUrl(fallback!!)
                }
            }
            true
        } catch (_: Exception) {
            true
        }
    }

    internal fun startDownload(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        if (url.startsWith("data:", ignoreCase = true)) {
            saveDataUrlToDownloads(url)
            return
        }
        if (url.startsWith("blob:", ignoreCase = true) && ::webView.isInitialized) {
            startBlobDownload(webView, url, contentDisposition, mimeType)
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

    internal fun addBackgroundTabWithUrl(url: String, title: String) {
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

    internal fun showLinkContextMenu(url: String, isImage: Boolean, imageUrl: String? = null) {
        hapticTick(webView)
        if (url.startsWith("http://") || url.startsWith("https://")) {
            val dlImage = imageUrl ?: if (isImage) url else null
            showPeekSheet(
                initialUrl = url,
                originRawX = lastTouchRawX,
                originRawY = lastTouchRawY,
                imageUrl = dlImage
            )
            return
        }
        val display = Uri.parse(url).host?.ifBlank { null } ?: url
        val actions = mutableListOf<Pair<String, () -> Unit>>()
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
                if (lp.topMargin != 0) {
                    lp.topMargin = 0
                    pageProgressBar.layoutParams = lp
                }
            }
            sidebar.setPadding(dp(16), dp(12) + topInset, dp(16), bottomInset)
            overlayPanels.forEach { it.applyInsets(topInset, bottomInset, imeInset) }
            if (activeSheetOverlay?.tag == PEEK_SHEET_TAG) {
                activeSheetOverlay?.setPadding(dp(16), topInset + dp(16), dp(16), maxOf(bottomInset, imeInset) + dp(16))
            } else if (activeSheetIsCentered) {
                activeSheetOverlay?.setPadding(0, topInset, 0, maxOf(bottomInset, imeInset))
            } else {
                activeSheetOverlay?.setPadding(0, 0, 0, 0)
                activeSheetCard?.setPadding(dp(20), dp(4), dp(20), dp(18) + maxOf(bottomInset, imeInset))
            }
            insets
        }
    }

    internal fun updatePageProgress(progress: Int) {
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

    internal fun acquireWebViewForTab(tabId: Long): WebView = webViewManager.acquire(tabId)

    internal fun destroyTabWebView(tabId: Long) {
        if (::webViewManager.isInitialized) webViewManager.destroy(tabId)
    }

    internal fun showTabWebView(tab: TabData, quietInitialLoad: Boolean = true) {
        webViewManager.showTab(tab, quietInitialLoad)
    }

    internal fun showFavoriteWebView(fav: FavoriteData, quietInitialLoad: Boolean = false) {
        webViewManager.showFavorite(fav, quietInitialLoad)
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) {
            (backInvokedCallback as? android.window.OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
            backInvokedCallback = null
        }
        if (::state.isInitialized && pendingSaveRunnable != null) {
            saveState(immediate = true)
        }
        stateSaveExecutor.shutdown()
        if (::faviconCache.isInitialized) faviconCache.shutdown()
        MediaPlaybackService.commandListener = null
        MediaPlaybackService.stop(this)
        commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
        commandBarSuggestExecutor.shutdownNow()
        hideReaderMode()
        if (::webViewManager.isInitialized) webViewManager.destroyAll()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!uiReady || !::state.isInitialized) return
        if (::webViewManager.isInitialized) webViewManager.onActivityResume()
        runAutoCloseTabs()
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
        if (::webViewManager.isInitialized) webViewManager.onActivityPause()
        if (::state.isInitialized) {
            state.lastPausedAt = System.currentTimeMillis()
            saveState(immediate = true)
        }
    }

    // Two-pane uses a compact desktop-Arc sidebar width; one-pane overlay caps
    // at 420dp so unfolded foldables do not get an oversized sheet.
    internal fun computeSidebarWidth(): Int {
        val screenW = resources.displayMetrics.widthPixels
        return if (isTwoPaneActive) {
            minOf((screenW * 0.34).toInt(), dp(320)).coerceAtLeast(dp(250))
        } else {
            minOf((screenW * 0.84).toInt(), dp(420))
        }
    }

    internal fun toggleTwoPaneSidebar() {
        if (!canUseTwoPane()) return
        sidebarPinnedTwoPane = !sidebarPinnedTwoPane
        if (sidebarPinnedTwoPane) {
            sidebarOpen = true
        }
        applyTwoPaneLayout()
        hapticTick(sidebarPinBtn)
        refreshSidebarDynamic()
    }

    internal fun applyTwoPaneLayout() {
        if (!::sidebar.isInitialized) return
        val eligible = canUseTwoPane()
        if (!eligible && sidebarPinnedTwoPane) {
            sidebarPinnedTwoPane = false
        }
        val active = isTwoPaneActive
        if (::sidebarPinBtn.isInitialized) {
            sidebarPinBtn.visibility = if (eligible) View.VISIBLE else View.GONE
            sidebarPinBtn.background = if (active) {
                rounded(ThemePaletteFactory.withAlpha(themePalette.accentColor, 0x33), 10, themePalette.accentColor, 1)
            } else {
                rounded(themePalette.tileBg, 10)
            }
        }
        if (::sidebarPinIcon.isInitialized) {
            sidebarPinIcon.pinned = active
            sidebarPinIcon.tintColor = if (active) themePalette.accentColor else muted
        }
        sidebarWidth = computeSidebarWidth()
        (sidebar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.width != sidebarWidth) {
                lp.width = sidebarWidth
                sidebar.layoutParams = lp
            }
        }
        val contentLeft = if (active) sidebarWidth else 0
        if (::webContainer.isInitialized) {
            (webContainer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                if (lp.leftMargin != contentLeft) {
                    lp.leftMargin = contentLeft
                    webContainer.layoutParams = lp
                }
            }
        }
        if (::commandBarOverlay.isInitialized) {
            (commandBarOverlay.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                if (lp.leftMargin != contentLeft) {
                    lp.leftMargin = contentLeft
                    commandBarOverlay.layoutParams = lp
                }
            }
        }
        sidebar.animate().cancel()
        if (active) {
            sidebarOpen = true
            scrim.visibility = View.GONE
            sidebar.translationX = 0f
        } else {
            scrim.visibility = if (sidebarOpen) View.VISIBLE else View.GONE
            sidebar.translationX = if (sidebarOpen) 0f else -sidebarWidth.toFloat()
        }
        updateCommandBarCardWidth()
    }

    // Fold open/close and rotation arrive here (configChanges covers them),
    // so tab state survives; only the sidebar width & two-pane eligibility follow.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // While the crash report screen is up, the sidebar does not
        // exist yet; the normal startup builds it at the right size.
        if (!::sidebar.isInitialized) return
        applyTwoPaneLayout()
    }

    // Shared UI/gesture fields accessed by MainActivity extension files
    internal var newPagePreview: View? = null
    internal var pageAnimBusy = false
    internal var swipeGuardId = -1L
    internal var swipeGuardUrl: String? = null
    internal var suppressNextHistory = false
    internal var navSnapshotView: android.widget.ImageView? = null
    internal var spaceChevronView: ChevronIconView? = null
    internal var stockExpanded = true
    internal var stockToggleAnimator: android.animation.ValueAnimator? = null
    internal var lastTouchRawX = 0f
    internal var lastTouchRawY = 0f
    internal var activeRowTouchCount = 0
    internal var sidebarRefreshDeferred = false
    internal val dragInProgress: Boolean get() = drag.ghostDragActive
    internal val sidebarInteractionBusy: Boolean get() = dragInProgress || activeRowTouchCount > 0

    internal val rowFace = Color.rgb(0x1E, 0x22, 0x43)
    internal val archiveRed = Color.rgb(0xE5, 0x48, 0x4D)
    internal val renameSlate = Color.rgb(0x5F, 0x6B, 0x7A)
    internal val pinBlue = Color.rgb(0x4A, 0x7C, 0xE8)
    internal val favGold = Color.rgb(0xE0, 0x9F, 0x3E)
    internal val tabRowH: Int get() = dp(TAB_ROW_HEIGHT_DP)

    internal fun isSidebarInitialized(): Boolean = ::sidebar.isInitialized
    internal fun isSidebarPinInitialized(): Boolean = ::sidebarPinBtn.isInitialized && ::sidebarPinIcon.isInitialized
    internal fun isPageProgressBarInitialized(): Boolean = ::pageProgressBar.isInitialized
    internal fun isSpaceIndicatorBoxInitialized(): Boolean = ::spaceIndicatorBox.isInitialized
    internal fun isSpaceContentBoxInitialized(): Boolean = ::spaceContentBox.isInitialized
    internal fun isFaviconCacheInitialized(): Boolean = ::faviconCache.isInitialized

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
            isReaderModeShown() -> { hideReaderMode(); true }
            sidebarOpen && !isTwoPaneActive -> { closeSidebar(); true }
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

    companion object {
        const val EXTRA_SEED_FOR_TEST = "ai.muse.archproto.EXTRA_SEED_FOR_TEST"
        const val RUNTIME_PERMISSION_REQ_CODE = 1003
        const val EXPORT_STATE_REQ_CODE = 1004
        const val IMPORT_STATE_REQ_CODE = 1005

        internal fun isSafeFallbackUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.trim().lowercase()
            return lower.startsWith("https://") || lower.startsWith("http://")
        }

        const val TAB_ROW_HEIGHT_DP = 50
        const val TWO_PANE_MIN_WIDTH_DP = 560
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
        const val FOLDER_BAR_TAG = "arch_folder_bar"
    }
}
