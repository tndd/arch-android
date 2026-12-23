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
    private val sbBg = Color.rgb(0x22, 0x26, 0x4A)
    private val sbBg2 = Color.rgb(0x1B, 0x1E, 0x3C)
    private val tile = Color.rgb(0x36, 0x3C, 0x5F)
    private val tileSel = Color.rgb(0x45, 0x4C, 0x74)
    private val accent = Color.rgb(0x5B, 0x8C, 0xFF)
    private val textMain = Color.rgb(0xEC, 0xEE, 0xF6)
    private val muted = Color.rgb(0xA3, 0xA8, 0xC2)
    private val line = Color.rgb(0x45, 0x4A, 0x6E)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Int): Float = v * resources.displayMetrics.density

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpF(radiusDp)
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    // ---- State ------------------------------------------------------------
    private lateinit var state: BrowserState
    private lateinit var faviconCache: FaviconCache
    private val space: SpaceData get() = state.currentSpace()
    private val stateFile: File get() = File(filesDir, "arch-state.json")

    private fun saveState() {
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

    private fun loadState(): BrowserState {
        try {
            if (stateFile.exists()) {
                val parsed = BrowserState.fromJson(org.json.JSONObject(stateFile.readText()))
                if (parsed != null) return parsed
                // Unparseable state: preserve the original before falling
                // back to the seed, otherwise the next saveState() would
                // silently overwrite (destroy) the only copy of the data.
                preserveCorruptState()
            }
        } catch (_: Exception) {
            // Corrupt state file: preserve it, then fall through to the seed.
            preserveCorruptState()
        }
        return BrowserState.defaults()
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

    private fun installCrashReporter() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashReporter) return
        Thread.setDefaultUncaughtExceptionHandler(CrashReporter(previous))
    }

    private inner class CrashReporter(
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val trace = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(trace))
                crashFile.writeText(
                    "thread: ${t.name}\ntime: ${java.util.Date()}\n\n$trace"
                )
            } catch (_: Exception) {
                // Best-effort: reporting must never mask the real crash.
            }
            // Hand over to the handler that was in place before this
            // one (on Android, the runtime's, which records the crash
            // and kills the process) so the death itself is unchanged.
            if (previous != null) {
                previous.uncaughtException(t, e)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private fun readPendingCrash(): String? {
        return try {
            if (crashFile.exists()) {
                crashFile.readText().takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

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
    private lateinit var root: FrameLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var pageProgressBar: View
    private lateinit var webView: WebView
    private val webViewPool = LinkedHashMap<Long, WebView>(8, 0.75f, true)
    private val maxPooledWebViews = 6
    private val suppressHistoryTabs = mutableSetOf<Long>()
    private lateinit var scrim: View
    private lateinit var sidebar: LinearLayout
    private lateinit var addressEdit: EditText
    private lateinit var favBox: LinearLayout
    private lateinit var spaceContentBox: LinearLayout
    private lateinit var spaceHeaderBox: LinearLayout
    private lateinit var pinnedBox: LinearLayout
    private lateinit var spaceIndicatorBox: LinearLayout
    private lateinit var tabRecycler: RecyclerView
    private lateinit var tabAdapter: TabListAdapter
    private var fileChooserCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private val fileChooserReqCode = 1001
    private var activeSheetOverlay: FrameLayout? = null
    private var activeSheetCard: View? = null
    private var activeSheetIsCentered = false
    private var lastTopInset = 0
    private var lastBottomInset = 0
    private var lastImeInset = 0
    private lateinit var settingsPage: FrameLayout
    private lateinit var settingsSheetCard: LinearLayout
    private lateinit var settingsSheetBody: LinearLayout
    private var settingsOpen = false
    private lateinit var historyPage: LinearLayout
    private lateinit var historyListBox: LinearLayout
    private lateinit var historySearchEdit: EditText
    private lateinit var histTabHistory: TextView
    private lateinit var histTabArchive: TextView
    private var historyQuery = ""
    private var historyMode = 0 // 0 = history, 1 = archive
    private lateinit var tabScrollWrap: FrameLayout
    private var openSwipeView: View? = null

    // Arc-style Command Bar overlay (shown for arch://newtab tabs)
    private lateinit var commandBarOverlay: FrameLayout
    private lateinit var commandBarCard: LinearLayout
    private lateinit var commandBarInputRow: LinearLayout
    private lateinit var commandBarInput: EditText
    private lateinit var commandBarClearBtn: TextView
    private lateinit var commandBarResultsBox: LinearLayout
    private lateinit var commandBarScroll: ScrollView
    private var commandBarResults: List<CommandResult> = emptyList()
    private var commandBarSuggestions: List<String> = emptyList()
    private var commandBarSuggestSeq = 0
    private val commandBarSuggestHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var commandBarSuggestRunnable: Runnable? = null
    private val commandBarSuggestExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var commandBarVisible = false
    private var commandBarOriginSpaceId: Long = -1L
    private var commandBarOriginTabId: Long = -1L

    // Row / folder-header view registries for drag & drop hit-testing,
    // refreshed as the sidebar lists are rebuilt.
    private val tabRowWraps = mutableMapOf<Long, View>()
    private val folderHeaderViews = mutableMapOf<Long, View>()
    private var sidebarWidth = 0
    private var sidebarOpen = false
    private var uiReady = false
    private var startupCheckedInCreate = false
    private var pendingViewIntent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        commandBarOverlay = buildCommandBarOverlay()
        root.addView(commandBarOverlay, FrameLayout.LayoutParams(-1, -1))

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
        settingsPage = buildSettingsPage()
        root.addView(settingsPage, FrameLayout.LayoutParams(-1, -1))

        // History / archive page, also standalone full-screen (v8),
        // opened by swiping the address pill left-to-right.
        historyPage = buildHistoryPage()
        root.addView(historyPage, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        setupEdgeToEdge()
        uiReady = true
        runAutoArchive()
        applyDarkMode()
        val isViewIntent = intent?.action == android.content.Intent.ACTION_VIEW
        startupCheckedInCreate = true
        if (state.shouldOpenStartupNewTab(System.currentTimeMillis(), isViewIntent = isViewIntent)) {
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

    private fun runAutoArchive() {
        val hours = state.autoArchiveHours
        if (hours <= 0) return
        val cutoff = System.currentTimeMillis() - hours.toLong() * 60L * 60L * 1000L
        var changed = false
        for (sp in state.spaces) {
            val activeId = sp.activeTab()?.id
            val stale = sp.tabs.filter {
                !it.pinned && it.id != activeId && it.lastActiveTime > 0L && it.lastActiveTime < cutoff
            }
            for (t in stale) {
                state.addArchive(t.title.ifBlank { t.url }, t.url, System.currentTimeMillis())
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

    private fun copyTextToClipboard(label: String, text: String) {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        android.widget.Toast.makeText(this, "コピーしました", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun shareUrl(url: String, title: String? = null) {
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
        try {
            val fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
            val req = android.app.DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                val cookies = android.webkit.CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                addRequestHeader("User-Agent", userAgent)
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

    private fun showLinkContextMenu(url: String) {
        hapticTick(webView)
        val display = Uri.parse(url).host?.ifBlank { null } ?: url
        showDarkMenuDialog(display, listOf("新しいタブで開く", "URL をコピー", "共有")) { which ->
            when (which) {
                0 -> addTabWithUrl(url, display)
                1 -> copyTextToClipboard("URL", url)
                2 -> shareUrl(url)
            }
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
            if (::commandBarOverlay.isInitialized) {
                commandBarOverlay.setPadding(
                    dp(16),
                    dp(20) + topInset,
                    dp(16),
                    maxOf(bottomInset, imeInset) + dp(16)
                )
            }
            (pageProgressBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = topInset
                pageProgressBar.layoutParams = lp
            }
            sidebar.setPadding(dp(16), dp(12) + topInset, dp(16), bottomInset)
            historyPage.setPadding(dp(16), dp(12) + topInset, dp(16), dp(10) + bottomInset)
            if (::settingsSheetCard.isInitialized) {
                settingsSheetCard.setPadding(dp(18), dp(10), dp(18), dp(18) + bottomInset)
            }
            if (activeSheetIsCentered) {
                activeSheetOverlay?.setPadding(0, topInset, 0, maxOf(bottomInset, imeInset))
            } else {
                activeSheetOverlay?.setPadding(0, 0, 0, 0)
                activeSheetCard?.setPadding(dp(20), dp(10), dp(20), dp(18) + maxOf(bottomInset, imeInset))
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

    private fun hapticTick(v: View?) {
        v?.performHapticFeedback(
            android.view.HapticFeedbackConstants.CLOCK_TICK,
            android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }

    private fun findTabById(tabId: Long): TabData? {
        for (s in state.spaces) {
            s.tabs.firstOrNull { it.id == tabId }?.let { return it }
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun acquireWebViewForTab(tabId: Long): WebView {
        webViewPool[tabId]?.let { return it }
        val wv = WebView(this).apply {
            visibility = View.GONE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.textZoom = state.textZoom
            if (state.desktopMode) {
                settings.userAgentString = desktopUserAgent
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
                val hit = (view as WebView).hitTestResult
                val extra = hit.extra
                if (!extra.isNullOrBlank() && (
                    hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ||
                    hit.type == WebView.HitTestResult.IMAGE_TYPE
                )) {
                    showLinkContextMenu(extra)
                    true
                } else {
                    false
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
                        val host = request.url.host
                        if (host != null && isBlockedHost(host)) {
                            return WebResourceResponse(
                                "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }
                    return null
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (isNewTabUrl(url)) return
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
            val oldest = webViewPool.entries.firstOrNull { it.key != keepId } ?: break
            webViewPool.remove(oldest.key)
            webContainer.removeView(oldest.value)
            oldest.value.onPause()
            oldest.value.destroy()
        }
    }

    private fun destroyTabWebView(tabId: Long) {
        val wv = webViewPool.remove(tabId) ?: return
        suppressHistoryTabs.remove(tabId)
        webContainer.removeView(wv)
        wv.onPause()
        wv.destroy()
    }

    /** Switch visible WebView to [tab], keeping its loaded page, scroll
     *  position, and back/forward history intact when already pooled. */
    private fun showTabWebView(tab: TabData, quietInitialLoad: Boolean = true) {
        tab.lastActiveTime = System.currentTimeMillis()
        if (isNewTabUrl(tab.url)) {
            if (::webView.isInitialized) {
                webView.visibility = View.GONE
                webView.onPause()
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
            prev.onPause()
        }
        webView = target
        target.visibility = View.VISIBLE
        target.onResume()
        target.translationX = 0f
        target.alpha = 1f
        if (!alreadyPooled || target.url.isNullOrBlank() || isNewTabUrl(target.url)) {
            if (quietInitialLoad) suppressHistoryTabs += tab.id
            target.loadUrl(tab.url)
        }
    }

    override fun onDestroy() {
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
    private var newPagePreview: View? = null
    private var pageAnimBusy = false
    private var swipeGuardId = -1L
    private var swipeGuardUrl: String? = null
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

    private fun pageWidth(): Int =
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

    private fun openSidebar() {
        if (sidebarOpen) return
        sidebarOpen = true
        scrim.visibility = View.VISIBLE
        sidebar.animate().translationX(0f).setDuration(220).start()
        refreshSidebarDynamic()
    }

    private fun closeSidebar() {
        if (!sidebarOpen) return
        sidebarOpen = false
        hideSettingsPage()
        hideHistoryPage()
        scrim.visibility = View.GONE
        sidebar.animate().translationX(-sidebarWidth.toFloat()).setDuration(200).start()
        hideKeyboard()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        val token = currentFocus?.windowToken ?: webView.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
        if (::addressEdit.isInitialized) addressEdit.clearFocus()
    }

    private fun showKeyboard(target: View) {
        target.requestFocus()
        target.post {
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // On the crash report screen nothing else exists yet; Back
        // just leaves (the report stays on file for the next launch).
        if (crashReportShown) {
            super.onBackPressed()
            return
        }
        when {
            fullscreenView != null -> exitFullscreenVideo()
            activeSheetOverlay != null -> dismissActiveSheet()
            isSettingsPageShown() -> hideSettingsPage()
            isHistoryPageShown() -> hideHistoryPage()
            sidebarOpen -> closeSidebar()
            commandBarVisible && commandBarInput.text.isNotEmpty() -> {
                commandBarInput.setText("")
            }
            !commandBarVisible && webView.canGoBack() -> goBackAnimated()
            else -> super.onBackPressed()
        }
    }

    // ---- Sidebar construction ---------------------------------------------
    private fun navButton(glyph: String, onClick: () -> Unit): TextView =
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
        addressRow.addView(SliderIconView().apply {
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
        footer.addView(ArchiveBoxIconView().apply {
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

    private inner class SliderIconView : View(this) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(0x9E, 0xA3, 0xA8, 0xC2)
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
        }
        private val knobFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tile
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val x0 = w * 0.25f
            val x1 = w * 0.75f
            val ys = floatArrayOf(h * 0.35f, h * 0.50f, h * 0.65f)
            val knobXs = floatArrayOf(w * 0.58f, w * 0.42f, w * 0.52f)
            val r = 2.0f * resources.displayMetrics.density
            for (i in ys.indices) {
                canvas.drawLine(x0, ys[i], x1, ys[i], linePaint)
                canvas.drawCircle(knobXs[i], ys[i], r, knobFill)
                canvas.drawCircle(knobXs[i], ys[i], r, linePaint)
            }
        }
    }

    /** Custom smooth capsule toggle replacing Android's stock Switch. */
    private inner class ArcToggleView(
        initialChecked: Boolean,
        private val onChanged: (Boolean) -> Unit
    ) : View(this) {
        var isChecked: Boolean = initialChecked
            private set
        private var progress: Float = if (initialChecked) 1f else 0f
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        init {
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(26))
            setOnClickListener {
                setChecked(!isChecked, animate = true)
                hapticTick(this)
                onChanged(isChecked)
            }
        }

        fun setChecked(checked: Boolean, animate: Boolean) {
            if (isChecked == checked && !animate) return
            isChecked = checked
            val target = if (checked) 1f else 0f
            if (!animate) {
                progress = target
                invalidate()
            } else {
                android.animation.ValueAnimator.ofFloat(progress, target).apply {
                    duration = 170
                    addUpdateListener {
                        progress = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val r = h / 2f
            trackPaint.color = blendColors(Color.rgb(0x42, 0x48, 0x6B), accent, progress)
            canvas.drawRoundRect(0f, 0f, w, h, r, r, trackPaint)
            val pad = dpF(3)
            val knobR = r - pad
            val cx = pad + knobR + (w - (pad + knobR) * 2f) * progress
            canvas.drawCircle(cx, r, knobR, knobPaint)
        }
    }

    // ---- Site Control Center (Bottom Sheet) ---------------------------------
    private val desktopUserAgent =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private fun buildSettingsPage(): FrameLayout {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(0x99, 8, 9, 22))
            elevation = dpF(20)
            visibility = View.GONE
            alpha = 0f
            setOnClickListener { hideSettingsPage() }
        }
        settingsSheetCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetCardBackground()
            setPadding(dp(18), dp(10), dp(18), dp(18) + lastBottomInset)
            setOnTouchListener { _, _ -> true }
        }
        val handle = sheetHandleView()
        settingsSheetCard.addView(handle)
        installSheetSwipeDismiss(handle, settingsSheetCard) { hideSettingsPage() }

        settingsSheetBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(settingsSheetBody)
        }
        settingsSheetCard.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(settingsSheetCard, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
            topMargin = dp(64)
        })
        return overlay
    }

    private fun sheetSectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.argb(0xB3, 0xA3, 0xA8, 0xC2))
        setPadding(dp(6), dp(16), dp(6), dp(7))
    }

    private fun sheetCardGroup(vararg rows: View): LinearLayout {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.argb(0x48, 0x36, 0x3C, 0x5F), 15)
        }
        rows.forEachIndexed { idx, row ->
            if (idx > 0) {
                group.addView(View(this).apply {
                    setBackgroundColor(Color.argb(0x2E, 0xA3, 0xA8, 0xC2))
                    layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
                        leftMargin = dp(14)
                        rightMargin = dp(14)
                    }
                })
            }
            group.addView(row)
        }
        return group
    }

    private fun sheetToggleRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) }
        }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(textMain)
        })
        texts.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(texts)
        row.addView(ArcToggleView(checked, onChange))
        return row
    }

    private fun sheetNavRow(
        title: String,
        valueText: String? = null,
        danger: Boolean = false,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(if (danger) Color.rgb(0xFF, 0x6B, 0x73) else textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (valueText != null) {
            row.addView(TextView(this).apply {
                text = valueText
                textSize = 13.5f
                setTextColor(muted)
                setPadding(dp(6), 0, dp(6), 0)
            })
        }
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 18f
            setTextColor(muted)
        })
        return row
    }

    private fun quickActionTile(
        icon: View,
        label: String,
        highlighted: Boolean = false,
        onClick: () -> Unit
    ): View {
        val tileBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = if (highlighted) {
                rounded(Color.argb(0x45, 0x5B, 0x8C, 0xFF), 12, accent, 1)
            } else {
                rounded(Color.argb(0x52, 0x36, 0x3C, 0x5F), 12)
            }
            setPadding(dp(4), dp(11), dp(4), dp(9))
            setOnClickListener { onClick() }
        }
        tileBox.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
            bottomMargin = dp(4)
        })
        tileBox.addView(TextView(this).apply {
            text = label
            textSize = 11f
            setTextColor(if (highlighted) textMain else muted)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, dp(3), 0, 0)
        })
        return tileBox
    }

    private fun searchEngineDisplayName(id: String): String = when (id) {
        "duckduckgo" -> "DuckDuckGo"
        "kagi" -> "Kagi"
        "perplexity" -> "Perplexity"
        else -> "Google"
    }

    private fun refreshSettingsSheet() {
        if (!::settingsSheetBody.isInitialized) return
        settingsSheetBody.removeAllViews()

        // 1. Current site hero card + 4 quick actions
        val cur = space.activeTab()
        val curUrl = cur?.url ?: ""
        val curHost = Uri.parse(curUrl).host?.ifBlank { null } ?: curUrl
        val isHttps = curUrl.startsWith("https://")
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.argb(0x48, 0x36, 0x3C, 0x5F), 16)
            setPadding(dp(14), dp(14), dp(14), dp(12))
        }
        val siteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        siteRow.addView(faviconDot(curUrl, sizeDp = 30))
        val siteTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        siteTexts.addView(TextView(this).apply {
            text = cur?.title?.ifBlank { curHost } ?: "Site Control Center"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val hostRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        if (isHttps) {
            hostRow.addView(LockIconView(muted), LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                rightMargin = dp(4)
            })
        }
        hostRow.addView(TextView(this).apply {
            text = curHost
            textSize = 12f
            setTextColor(muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        siteTexts.addView(hostRow)
        siteRow.addView(siteTexts)
        heroCard.addView(siteRow)

        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val quickLp = { isLast: Boolean ->
            LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (!isLast) rightMargin = dp(8)
            }
        }
        val iconTint = Color.argb(0xDC, 0xEC, 0xEE, 0xF6)
        quickRow.addView(quickActionTile(ReloadIconView(iconTint), "再読込") {
            webView.reload()
            hideSettingsPage()
        }, quickLp(false))
        quickRow.addView(quickActionTile(CopyIconView(iconTint), "コピー") {
            if (curUrl.isNotBlank()) copyTextToClipboard("URL", curUrl)
            hideSettingsPage()
        }, quickLp(false))
        quickRow.addView(quickActionTile(ShareIconView(iconTint), "共有") {
            if (curUrl.isNotBlank()) shareUrl(curUrl, cur?.title)
            hideSettingsPage()
        }, quickLp(false))
        quickRow.addView(quickActionTile(
            DesktopIconView(if (state.desktopMode) textMain else iconTint),
            "PC版",
            highlighted = state.desktopMode
        ) {
            state.desktopMode = !state.desktopMode
            saveState()
            applyDesktopMode()
            webView.reload()
            refreshSettingsSheet()
        }, quickLp(true))
        heroCard.addView(quickRow)
        settingsSheetBody.addView(heroCard)

        // 2. Display & Privacy card
        settingsSheetBody.addView(sheetSectionLabel("表示とプライバシー"))
        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        val zoomTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        zoomTexts.addView(TextView(this).apply {
            text = "テキストサイズ"
            textSize = 15f
            setTextColor(textMain)
        })
        zoomTexts.addView(TextView(this).apply {
            text = "ページの文字拡大率"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(2), 0, 0)
        })
        zoomRow.addView(zoomTexts)
        val zoomPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 10)
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        val zoomValueTv = TextView(this).apply {
            text = "${state.textZoom}%"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(46), -2)
        }
        zoomPill.addView(TextView(this).apply {
            text = "−"
            textSize = 16f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(28))
            setOnClickListener {
                state.textZoom = (state.textZoom - 10).coerceAtLeast(80)
                zoomValueTv.text = "${state.textZoom}%"
                saveState()
                applyTextZoom()
                hapticTick(this)
            }
        })
        zoomPill.addView(zoomValueTv)
        zoomPill.addView(TextView(this).apply {
            text = "+"
            textSize = 16f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(28))
            setOnClickListener {
                state.textZoom = (state.textZoom + 10).coerceAtMost(150)
                zoomValueTv.text = "${state.textZoom}%"
                saveState()
                applyTextZoom()
                hapticTick(this)
            }
        })
        zoomRow.addView(zoomPill)

        settingsSheetBody.addView(sheetCardGroup(
            sheetToggleRow("広告ブロック", "広告・トラッカーを遮断", state.adBlock) { on ->
                state.adBlock = on
                saveState()
                webView.reload()
            },
            sheetToggleRow("ダークモード", "ページを自動で暗色化", state.darkMode) { on ->
                state.darkMode = on
                saveState()
                applyDarkMode()
                webView.reload()
            },
            zoomRow
        ))

        // 3. Browser settings card
        settingsSheetBody.addView(sheetSectionLabel("ブラウザ設定"))
        val archiveRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        archiveRow.addView(TextView(this).apply {
            text = "自動アーカイブ"
            textSize = 15f
            setTextColor(textMain)
        })
        archiveRow.addView(TextView(this).apply {
            text = "未使用のフロータブを自動でアーカイブへ移動"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(2), 0, dp(10))
        })
        val segContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 10)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val archiveOptions = listOf(12 to "12時間", 24 to "24時間", 168 to "7日", 0 to "オフ")
        for ((hours, label) in archiveOptions) {
            val selected = state.autoArchiveHours == hours
            segContainer.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) textMain else muted)
                gravity = Gravity.CENTER
                background = if (selected) rounded(tileSel, 8) else null
                setPadding(0, dp(7), 0, dp(7))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener {
                    state.autoArchiveHours = hours
                    saveState()
                    hapticTick(this)
                    refreshSettingsSheet()
                }
            })
        }
        archiveRow.addView(segContainer)

        val startupNewTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        startupNewTabRow.addView(TextView(this).apply {
            text = "起動時の新しいタブ"
            textSize = 15f
            setTextColor(textMain)
        })
        startupNewTabRow.addView(TextView(this).apply {
            text = "前のページを記憶（超過後は検索画面で起動）"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(2), 0, dp(10))
        })
        val startupSegContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 10)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val startupOptions = listOf(0 to "毎回", 15 to "15分", 60 to "1時間", -1 to "オフ")
        for ((minutes, label) in startupOptions) {
            val selected = state.startupNewTabMinutes == minutes
            startupSegContainer.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) textMain else muted)
                gravity = Gravity.CENTER
                background = if (selected) rounded(tileSel, 8) else null
                setPadding(0, dp(7), 0, dp(7))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener {
                    state.startupNewTabMinutes = minutes
                    saveState()
                    hapticTick(this)
                    refreshSettingsSheet()
                }
            })
        }
        startupNewTabRow.addView(startupSegContainer)

        settingsSheetBody.addView(sheetCardGroup(
            startupNewTabRow,
            archiveRow,
            sheetNavRow("検索エンジン", searchEngineDisplayName(state.searchEngine)) {
                val ids = listOf("google", "duckduckgo", "kagi", "perplexity")
                val labels = ids.map { id ->
                    val name = searchEngineDisplayName(id)
                    if (id == state.searchEngine) "● $name" else name
                }
                showDarkMenuDialog("検索エンジン", labels) { which ->
                    state.searchEngine = ids[which]
                    saveState()
                    refreshSettingsSheet()
                }
            },
            sheetNavRow("デフォルトブラウザに設定") {
                try {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this, "システム設定から変更できます", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            sheetNavRow("閲覧データ・Cookie を消去", danger = true) {
                val msg = TextView(this).apply {
                    text = "Cookie・キャッシュ・履歴をすべて消去しますか？"
                    textSize = 14.5f
                    setTextColor(muted)
                }
                showDarkDialog("閲覧データを消去", msg, positiveLabel = "消去", danger = true) {
                    android.webkit.CookieManager.getInstance().removeAllCookies(null)
                    android.webkit.CookieManager.getInstance().flush()
                    android.webkit.WebStorage.getInstance().deleteAllData()
                    for (wv in webViewPool.values) wv.clearCache(true)
                    state.history.clear()
                    saveState()
                    android.widget.Toast.makeText(this, "閲覧データを消去しました", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        ))
    }

    private fun showSettingsPage() {
        refreshSettingsSheet()
        settingsOpen = true
        settingsPage.visibility = View.VISIBLE
        settingsPage.animate().cancel()
        settingsSheetCard.animate().cancel()
        settingsPage.alpha = 0f
        settingsPage.animate().alpha(1f).setDuration(180).start()
        settingsSheetCard.translationY = dpF(420)
        settingsSheetCard.post {
            settingsSheetCard.translationY = settingsSheetCard.height.toFloat().coerceAtLeast(dpF(300))
            settingsSheetCard.animate().translationY(0f).setDuration(230)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
        hideKeyboard()
    }

    private fun hideSettingsPage() {
        if (!::settingsPage.isInitialized || !settingsOpen) return
        settingsOpen = false
        settingsPage.animate().cancel()
        settingsSheetCard.animate().cancel()
        settingsPage.animate().alpha(0f).setDuration(170).start()
        val h = settingsSheetCard.height.toFloat().coerceAtLeast(dpF(300))
        settingsSheetCard.animate().translationY(h).setDuration(190)
            .withEndAction {
                settingsPage.visibility = View.GONE
                settingsSheetCard.translationY = 0f
            }
            .start()
    }

    private fun isSettingsPageShown(): Boolean =
        ::settingsPage.isInitialized && settingsOpen

    private fun syncSettingsSwitches() {
        if (settingsOpen) refreshSettingsSheet()
    }

    private fun applyTextZoom() {
        for (wv in webViewPool.values) {
            wv.settings.textZoom = state.textZoom
        }
    }

    private fun applyDesktopMode() {
        for (wv in webViewPool.values) {
            wv.settings.userAgentString = if (state.desktopMode) desktopUserAgent else null
            wv.settings.useWideViewPort = true
        }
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

    private fun favoriteTile(fav: FavoriteData): View {
        val host = Uri.parse(fav.url).host ?: ""
        val curHost = Uri.parse(space.activeTab()?.url ?: "").host ?: ""
        val sel = host.isNotEmpty() && (curHost == host || curHost.endsWith(".$host"))
        val tileView = FrameLayout(this).apply {
            tag = fav
            contentDescription = fav.name
            background = if (sel) rounded(tileSel, 15, accent, 2) else rounded(tile, 15)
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
    private fun favoriteGlyph(fav: FavoriteData): View {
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

    /** Rounded chevron icon drawn on Canvas; rotates 0° (down) to 90° (left). */
    private inner class ChevronIconView : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val dx = dpF(5)
            val dy = dpF(3)
            val path = android.graphics.Path().apply {
                moveTo(cx - dx, cy - dy * 0.6f)
                lineTo(cx, cy + dy)
                lineTo(cx + dx, cy - dy * 0.6f)
            }
            canvas.drawPath(path, paint)
        }
    }

    /** Compact (+folder) capsule button placed beside the space chevron. */
    private inner class AddFolderIconView : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cy = height / 2f
            // Plus mark on the left
            val px = dpF(11)
            val pr = dpF(3)
            canvas.drawLine(px - pr, cy, px + pr, cy, paint)
            canvas.drawLine(px, cy - pr, px, cy + pr, paint)
            // Folder outline on the right
            val left = dpF(19)
            val right = dpF(32)
            val top = cy - dpF(4)
            val bottom = cy + dpF(5)
            val path = android.graphics.Path().apply {
                moveTo(left, top - dpF(1))
                lineTo(left + dpF(4), top - dpF(1))
                lineTo(left + dpF(6), top + dpF(1))
                lineTo(right, top + dpF(1))
                lineTo(right, bottom)
                lineTo(left, bottom)
                close()
            }
            canvas.drawPath(path, paint)
        }
    }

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

    /** Vector lock icon for HTTPS host badge in Site Control Center. */
    private inner class LockIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.35f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            // Shackle arch
            val archRect = android.graphics.RectF(cx - 2.6f * s, cy - 5f * s, cx + 2.6f * s, cy + 0.2f * s)
            canvas.drawArc(archRect, 180f, 180f, false, paint)
            canvas.drawLine(cx - 2.6f * s, cy - 2.4f * s, cx - 2.6f * s, cy - 0.5f * s, paint)
            canvas.drawLine(cx + 2.6f * s, cy - 2.4f * s, cx + 2.6f * s, cy - 0.5f * s, paint)
            // Body
            canvas.drawRoundRect(
                cx - 4.1f * s, cy - 0.5f * s,
                cx + 4.1f * s, cy + 5f * s,
                1.4f * s, 1.4f * s, paint
            )
        }
    }

    /** Vector circular arrow icon for Reload action. */
    private inner class ReloadIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.55f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = dpF(7)
            val rect = android.graphics.RectF(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, -55f, 290f, false, paint)
            val s = resources.displayMetrics.density
            val ax = cx + (Math.cos(Math.toRadians(-55.0)) * r).toFloat()
            val ay = cy + (Math.sin(Math.toRadians(-55.0)) * r).toFloat()
            canvas.drawLine(ax, ay, ax - 4.2f * s, ay - 0.4f * s, paint)
            canvas.drawLine(ax, ay, ax + 0.4f * s, ay - 4.2f * s, paint)
        }
    }

    /** Vector overlapping squares icon for Copy action. */
    private inner class CopyIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            val r = 1.8f * s
            // Back rectangle (top-left L-shape)
            val backPath = android.graphics.Path().apply {
                moveTo(cx - 6.8f * s, cy + 2.2f * s)
                lineTo(cx - 6.8f * s, cy - 5.2f * s)
                quadTo(cx - 6.8f * s, cy - 6.8f * s, cx - 5.2f * s, cy - 6.8f * s)
                lineTo(cx + 2.2f * s, cy - 6.8f * s)
            }
            canvas.drawPath(backPath, paint)
            // Front rectangle
            canvas.drawRoundRect(
                cx - 3.2f * s, cy - 3.2f * s,
                cx + 6.8f * s, cy + 6.8f * s,
                r, r, paint
            )
        }
    }

    /** Vector iOS-style share icon (box with upward arrow). */
    private inner class ShareIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.55f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            // Open tray
            val tray = android.graphics.Path().apply {
                moveTo(cx - 3f * s, cy - 1.5f * s)
                lineTo(cx - 5.5f * s, cy - 1.5f * s)
                quadTo(cx - 6.8f * s, cy - 1.5f * s, cx - 6.8f * s, cy - 0.2f * s)
                lineTo(cx - 6.8f * s, cy + 5.8f * s)
                quadTo(cx - 6.8f * s, cy + 7.2f * s, cx - 5.4f * s, cy + 7.2f * s)
                lineTo(cx + 5.4f * s, cy + 7.2f * s)
                quadTo(cx + 6.8f * s, cy + 7.2f * s, cx + 6.8f * s, cy + 5.8f * s)
                lineTo(cx + 6.8f * s, cy - 0.2f * s)
                quadTo(cx + 6.8f * s, cy - 1.5f * s, cx + 5.5f * s, cy - 1.5f * s)
                lineTo(cx + 3f * s, cy - 1.5f * s)
            }
            canvas.drawPath(tray, paint)
            // Upward arrow
            canvas.drawLine(cx, cy + 3f * s, cx, cy - 6.8f * s, paint)
            canvas.drawLine(cx - 3.4f * s, cy - 3.5f * s, cx, cy - 6.8f * s, paint)
            canvas.drawLine(cx + 3.4f * s, cy - 3.5f * s, cx, cy - 6.8f * s, paint)
        }
    }

    /** Vector desktop monitor icon for Desktop Site toggle. */
    private inner class DesktopIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.55f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            // Screen frame
            canvas.drawRoundRect(
                cx - 7.5f * s, cy - 6.2f * s,
                cx + 7.5f * s, cy + 3.4f * s,
                1.8f * s, 1.8f * s, paint
            )
            // Stand neck + base
            canvas.drawLine(cx, cy + 3.4f * s, cx, cy + 6.6f * s, paint)
            canvas.drawLine(cx - 4f * s, cy + 6.6f * s, cx + 4f * s, cy + 6.6f * s, paint)
        }
    }

    /** Desktop-Arc style archive box icon (lid + box + handle slit). */
    private inner class ArchiveBoxIconView(private val tint: Int = muted) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val lidW = dpF(16)
            val lidH = dpF(4)
            val bodyW = dpF(14)
            val bodyH = dpF(10)
            val r = dpF(2)
            // Top lid
            canvas.drawRoundRect(
                cx - lidW / 2f, cy - dpF(7),
                cx + lidW / 2f, cy - dpF(7) + lidH,
                r, r, paint
            )
            // Box body
            canvas.drawRoundRect(
                cx - bodyW / 2f, cy - dpF(3),
                cx + bodyW / 2f, cy - dpF(3) + bodyH,
                r, r, paint
            )
            // Center slit
            canvas.drawLine(cx - dpF(3), cy + dpF(1), cx + dpF(3), cy + dpF(1), paint)
        }
    }

    private fun blendColors(base: Int, tint: Int, ratio: Float): Int {
        val r = ((Color.red(base) * (1f - ratio)) + (Color.red(tint) * ratio)).toInt().coerceIn(0, 255)
        val g = ((Color.green(base) * (1f - ratio)) + (Color.green(tint) * ratio)).toInt().coerceIn(0, 255)
        val b = ((Color.blue(base) * (1f - ratio)) + (Color.blue(tint) * ratio)).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun applySpaceThemeBackground() {
        if (!::sidebar.isInitialized) return
        val top = blendColors(sbBg, space.color, 0.14f)
        val bottom = blendColors(sbBg2, space.color, 0.08f)
        sidebar.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)
        )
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

    private fun switchSpaceAnimated(target: SpaceData, direction: Int) {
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
        spaceHeaderBox.addView(AddFolderIconView().apply {
            background = rounded(Color.argb(0x66, 0x36, 0x3C, 0x5F), 14, Color.argb(0x40, 0xA3, 0xA8, 0xC2), 1)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(26)).apply {
                rightMargin = dp(6)
            }
            contentDescription = "フォルダを作成"
            setOnClickListener { promptNewFolder() }
        })
        val chevron = ChevronIconView().apply {
            rotation = if (stockExpanded) 0f else 90f
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            contentDescription = if (stockExpanded) "ストックを閉じる" else "ストックを開く"
        }
        spaceChevronView = chevron
        spaceHeaderBox.addView(chevron)
    }

    // ---- Unified custom bottom sheets & centered popups (zero OS AlertDialogs)
    private fun sheetCardBackground(): GradientDrawable = GradientDrawable().apply {
        setColor(sbBg)
        val r = dpF(22)
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setStroke(dp(1), Color.argb(0x38, 0xA3, 0xA8, 0xC2))
    }

    private fun centerPopupCardBackground(): GradientDrawable = GradientDrawable().apply {
        setColor(sbBg)
        cornerRadius = dpF(22)
        setStroke(dp(1), Color.argb(0x4A, 0xA3, 0xA8, 0xC2))
    }

    private fun sheetHandleView(): View = View(this).apply {
        background = rounded(Color.argb(0x66, 0xA3, 0xA8, 0xC2), 3)
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(2)
            bottomMargin = dp(14)
        }
    }

    /** Attach downward drag-to-dismiss to a bottom sheet card. */
    private fun installSheetSwipeDismiss(handleArea: View, card: View, onDismiss: () -> Unit) {
        var downY = 0f
        var dragging = false
        handleArea.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY; dragging = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downY
                    if (!dragging && dy > dpF(6)) dragging = true
                    if (dragging) {
                        card.translationY = dy.coerceAtLeast(0f)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging && card.translationY > dpF(70)) {
                        onDismiss()
                    } else {
                        card.animate().translationY(0f).setDuration(150).start()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun dismissActiveSheet() {
        val overlay = activeSheetOverlay ?: return
        val card = activeSheetCard
        val centered = activeSheetIsCentered
        activeSheetOverlay = null
        activeSheetCard = null
        activeSheetIsCentered = false
        hideKeyboard()
        overlay.animate().alpha(0f).setDuration(150).start()
        if (card != null) {
            if (centered) {
                card.animate().scaleX(0.94f).scaleY(0.94f).alpha(0f).setDuration(150)
                    .withEndAction { root.removeView(overlay) }
                    .start()
            } else {
                val h = card.height.toFloat().coerceAtLeast(dpF(260))
                card.animate().translationY(h).setDuration(180)
                    .withEndAction { root.removeView(overlay) }
                    .start()
            }
        } else {
            root.removeView(overlay)
        }
    }

    private fun showCenterPopup(content: View) {
        dismissActiveSheet()
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(0xA6, 8, 9, 22))
            elevation = dpF(28)
            alpha = 0f
            setPadding(0, lastTopInset, 0, maxOf(lastBottomInset, lastImeInset))
            setOnClickListener { dismissActiveSheet() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = centerPopupCardBackground()
            elevation = dpF(18)
            setPadding(dp(22), dp(20), dp(22), dp(18))
            setOnTouchListener { _, _ -> true }
            alpha = 0f
            scaleX = 0.92f
            scaleY = 0.92f
        }
        card.addView(content)

        overlay.addView(card, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.CENTER
            leftMargin = dp(28)
            rightMargin = dp(28)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        activeSheetOverlay = overlay
        activeSheetCard = card
        activeSheetIsCentered = true

        overlay.animate().alpha(1f).setDuration(170).start()
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun showDarkCenterInputDialog(
        title: String,
        hintText: String,
        initial: String = "",
        positiveLabel: String = "保存",
        negativeLabel: String = "キャンセル",
        selectAllOnFocus: Boolean = false,
        onPositive: (String) -> Unit
    ) {
        val input = darkDialogInput(hintText, initial).apply {
            imeOptions = EditorInfo.IME_ACTION_DONE
            if (selectAllOnFocus && initial.isNotEmpty()) {
                selectAll()
            }
        }
        val submit = {
            val value = input.text.toString().trim()
            dismissActiveSheet()
            onPositive(value)
        }
        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                submit()
                true
            } else {
                false
            }
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = title
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(14))
        })
        box.addView(input)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(18), 0, 0)
        }
        btnRow.addView(TextView(this).apply {
            text = negativeLabel
            textSize = 14.5f
            setTextColor(muted)
            background = rounded(Color.argb(0x38, 0x36, 0x3C, 0x5F), 11)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { dismissActiveSheet() }
        })
        btnRow.addView(TextView(this).apply {
            text = positiveLabel
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(accent, 11)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) }
            setOnClickListener { submit() }
        })
        box.addView(btnRow)
        showCenterPopup(box)
        showKeyboard(input)
    }

    private fun showBottomSheet(content: View) {
        dismissActiveSheet()
        activeSheetIsCentered = false
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(0x99, 8, 9, 22))
            elevation = dpF(28)
            alpha = 0f
            setOnClickListener { dismissActiveSheet() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetCardBackground()
            setPadding(dp(20), dp(10), dp(20), dp(18) + maxOf(lastBottomInset, lastImeInset))
            setOnTouchListener { _, _ -> true }
        }
        val handle = sheetHandleView()
        card.addView(handle)
        card.addView(content)
        installSheetSwipeDismiss(handle, card) { dismissActiveSheet() }

        overlay.addView(card, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        activeSheetOverlay = overlay
        activeSheetCard = card

        card.translationY = dpF(360)
        overlay.animate().alpha(1f).setDuration(180).start()
        card.post {
            card.translationY = card.height.toFloat().coerceAtLeast(dpF(220))
            card.animate().translationY(0f).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
    }

    private fun showDarkDialog(
        title: String,
        body: View,
        positiveLabel: String? = null,
        negativeLabel: String? = "キャンセル",
        danger: Boolean = false,
        onPositive: (() -> Unit)? = null
    ) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = title
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(14))
        })
        box.addView(body)
        if (positiveLabel != null || negativeLabel != null) {
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(18), 0, 0)
            }
            if (negativeLabel != null) {
                btnRow.addView(TextView(this).apply {
                    text = negativeLabel
                    textSize = 14.5f
                    setTextColor(muted)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    setOnClickListener { dismissActiveSheet() }
                })
            }
            if (positiveLabel != null) {
                val bgCol = if (danger) Color.rgb(0xD9, 0x43, 0x4E) else accent
                btnRow.addView(TextView(this).apply {
                    text = positiveLabel
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    background = rounded(bgCol, 11)
                    setPadding(dp(18), dp(10), dp(18), dp(10))
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) }
                    setOnClickListener {
                        dismissActiveSheet()
                        onPositive?.invoke()
                    }
                })
            }
            box.addView(btnRow)
        }
        showBottomSheet(box)
    }

    private fun showDarkMenuDialog(title: String, items: List<String>, onSelect: (Int) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = title
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), dp(12))
        })
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.argb(0x45, 0x36, 0x3C, 0x5F), 14)
        }
        items.forEachIndexed { idx, label ->
            val isDanger = label.contains("削除") || label.contains("消去")
            if (idx > 0) {
                group.addView(View(this).apply {
                    setBackgroundColor(Color.argb(0x38, 0xA3, 0xA8, 0xC2))
                    layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
                        leftMargin = dp(14)
                        rightMargin = dp(14)
                    }
                })
            }
            group.addView(TextView(this).apply {
                text = label
                textSize = 15.5f
                setTextColor(if (isDanger) Color.rgb(0xFF, 0x6B, 0x73) else textMain)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                setOnClickListener {
                    dismissActiveSheet()
                    onSelect(idx)
                }
            })
        }
        box.addView(group)
        showBottomSheet(box)
    }

    private fun darkDialogInput(hintText: String, initial: String = ""): EditText =
        EditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            hint = hintText
            isSingleLine = true
            textSize = 15f
            setTextColor(textMain)
            setHintTextColor(muted)
            background = rounded(tile, 11)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }

    private fun showSpaceManageMenu() {
        val current = space
        val items = mutableListOf("スペース名を変更")
        if (state.spaces.size > 1) items += "このスペースを削除"
        showDarkMenuDialog(current.name, items) { which ->
            when (items[which]) {
                "スペース名を変更" -> promptRenameSpace(current)
                "このスペースを削除" -> confirmDeleteCurrentSpace(current)
            }
        }
    }

    private fun promptRenameSpace(target: SpaceData) {
        val input = darkDialogInput("スペース名", target.name)
        showDarkDialog("スペース名を変更", input, positiveLabel = "保存") {
            val name = input.text.toString().trim()
            if (name.isNotEmpty()) {
                target.name = name
                saveState()
                refreshSidebarDynamic()
            }
        }
    }

    private fun confirmDeleteCurrentSpace(target: SpaceData) {
        if (state.spaces.size <= 1) return
        val msg = TextView(this).apply {
            text = "「${target.name}」と中のタブを削除しますか？"
            textSize = 14.5f
            setTextColor(muted)
        }
        showDarkDialog("スペースを削除", msg, positiveLabel = "削除", danger = true) {
            val idx = state.spaces.indexOf(target)
            if (idx >= 0 && state.spaces.size > 1) {
                target.tabs.forEach { destroyTabWebView(it.id) }
                state.spaces.removeAt(idx)
                val next = state.spaces[minOf(idx, state.spaces.lastIndex)]
                state.currentSpaceId = next.id
                next.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
                saveState()
                refreshSidebarDynamic()
            }
        }
    }

    private fun showSpaceChooser() {
        val names = state.spaces.map {
            if (it.id == state.currentSpaceId) "● ${it.name}" else "○ ${it.name}"
        }
        showDarkMenuDialog("スペース", names) { which ->
            switchSpace(state.spaces[which])
        }
    }

    private fun switchSpace(target: SpaceData) {
        if (target.id == state.currentSpaceId) return
        state.currentSpaceId = target.id
        target.activeTab()?.let { showTabWebView(it, quietInitialLoad = true) }
        saveState()
        refreshSidebarDynamic()
    }

    private val spaceColorChoices = listOf(
        Color.rgb(0x5B, 0x8C, 0xFF), Color.rgb(0x7C, 0x5C, 0xFF),
        Color.rgb(0xFF, 0x7A, 0x59), Color.rgb(0x3E, 0xCF, 0x8E),
        Color.rgb(0xFF, 0xC2, 0x4B), Color.rgb(0xFF, 0x5C, 0x8A)
    )

    private fun promptNewSpace() {
        var chosenColor = spaceColorChoices[state.spaces.size % spaceColorChoices.size]
        val input = darkDialogInput("スペース名")
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        val dots = mutableListOf<TextView>()
        spaceColorChoices.forEach { color ->
            val dot = TextView(this).apply {
                text = if (color == chosenColor) "●" else "○"
                textSize = 24f
                setTextColor(color)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                setOnClickListener {
                    chosenColor = color
                    dots.forEachIndexed { i, d -> d.text = if (spaceColorChoices[i] == chosenColor) "●" else "○" }
                }
            }
            dots += dot
            colorRow.addView(dot)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(colorRow)
        }
        showDarkDialog("スペースを追加", body, positiveLabel = "作成") {
            val name = input.text.toString().trim()
                .ifEmpty { "Space ${state.spaces.size + 1}" }
            val fresh = SpaceData(state.newId(), name, chosenColor)
            val tab = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
            fresh.tabs += tab
            fresh.activeTabId = tab.id
            state.spaces += fresh
            switchSpace(fresh)
        }
    }

    private fun promptDeleteSpace() {
        val deletable = state.spaces.filter { it.id != state.currentSpaceId }
        if (deletable.isEmpty()) return
        showDarkMenuDialog("スペースを削除", deletable.map { it.name }) { which ->
            deletable[which].tabs.forEach { destroyTabWebView(it.id) }
            state.spaces.remove(deletable[which])
            saveState()
            refreshSidebarDynamic()
        }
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

    private fun faviconDot(url: String, sizeDp: Int = 22): View {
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
    private val rowFace = Color.rgb(0x1E, 0x22, 0x43)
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

    /** SF-Symbols-inspired bookmark icon for Stock (outline when unstocked, filled when stocked). */
    private inner class BookmarkIconView(
        private val tint: Int = Color.WHITE,
        initialFilled: Boolean = false
    ) : View(this) {
        var filled: Boolean = initialFilled
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            val left = cx - 6f * s
            val right = cx + 6f * s
            val top = cy - 7.5f * s
            val bottom = cy + 7.5f * s
            val r = 2f * s
            val path = android.graphics.Path().apply {
                moveTo(left + r, top)
                lineTo(right - r, top)
                quadTo(right, top, right, top + r)
                lineTo(right, bottom)
                lineTo(cx, bottom - 4.2f * s)
                lineTo(left, bottom)
                lineTo(left, top + r)
                quadTo(left, top, left + r, top)
                close()
            }
            if (filled) canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)
        }
    }

    /** SF-Symbols-inspired 2x2 grid icon for Tiles (outline when not in grid, filled when added). */
    private inner class Grid2x2IconView(
        private val tint: Int = Color.WHITE,
        initialFilled: Boolean = false
    ) : View(this) {
        var filled: Boolean = initialFilled
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.55f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            val cell = 6.2f * s
            val gap = 3.2f * s
            val total = cell * 2 + gap
            val startX = cx - total / 2f
            val startY = cy - total / 2f
            val r = 1.5f * s
            val p = if (filled) fillPaint else strokePaint
            for (row in 0..1) {
                for (col in 0..1) {
                    val l = startX + col * (cell + gap)
                    val t = startY + row * (cell + gap)
                    canvas.drawRoundRect(l, t, l + cell, t + cell, r, r, p)
                }
            }
        }
    }

    /** Simple pencil icon for renaming a tab. */
    private inner class PencilIconView(private val tint: Int = Color.WHITE) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = resources.displayMetrics.density
            // Diagonal pencil body oriented bottom-left to top-right
            val path = android.graphics.Path().apply {
                moveTo(cx - 6.5f * s, cy + 6.5f * s)
                lineTo(cx - 5.2f * s, cy + 2.0f * s)
                lineTo(cx + 3.2f * s, cy - 6.4f * s)
                lineTo(cx + 6.4f * s, cy - 3.2f * s)
                lineTo(cx - 2.0f * s, cy + 5.2f * s)
                close()
            }
            canvas.drawPath(path, paint)
            // Cap divider near the top-right eraser end
            canvas.drawLine(
                cx + 1.2f * s, cy - 4.4f * s,
                cx + 4.4f * s, cy - 1.2f * s,
                paint
            )
        }
    }

    private val archiveRed = Color.rgb(0xE5, 0x48, 0x4D)
    private val renameSlate = Color.rgb(0x5F, 0x6B, 0x7A)
    private val pinBlue = Color.rgb(0x4A, 0x7C, 0xE8)
    private val favGold = Color.rgb(0xE0, 0x9F, 0x3E)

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
    private val tabRowH: Int get() = dp(TAB_ROW_HEIGHT_DP)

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
            ArchiveBoxIconView(Color.WHITE),
            roundedSide(archiveRed, 12, 0, 0, 12),
            SWIPE_DESC_ARCHIVE,
            rightMarginDp = SWIPE_ACTION_GAP_DP,
            onClick = onArchive
        ))
        addView(swipeActionButton(
            PencilIconView(Color.WHITE),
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
            BookmarkIconView(Color.WHITE, isPinned),
            roundedSide(pinBlue, 12, 0, 0, 12),
            if (isPinned) SWIPE_DESC_UNSTOCK else SWIPE_DESC_STOCK,
            rightMarginDp = SWIPE_ACTION_GAP_DP,
            onClick = onPin
        ))
        addView(swipeActionButton(
            Grid2x2IconView(Color.WHITE, isFav),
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
        space.tabs.filter { it.pinned }.forEach { pinnedBox.addView(tabRow(it)) }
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
                sp.tabs.filter { !it.pinned && it.folderId == folder.id }
                    .forEach { items += TabListItem.TabItem(it, indent = 1) }
            }
        }
        sp.tabs.filter { !it.pinned && it.folderId == null }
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

    private sealed class TabListItem {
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

    private inner class TabRowHolder(val wrap: FrameLayout) :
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
    private val dragInProgress: Boolean get() = listDragActive || ghostDragActive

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
                dragRootX = rootLoc[0]; dragRootY = rootLoc[1]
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
                ghost.x = (rvLoc[0] + viewHolder.itemView.left + dX - dragRootX)
                ghost.y = (rvLoc[1] + viewHolder.itemView.top + dY - dragRootY)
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
        ghost.x = rawX - dragRootX - listGrabFracX * ghost.morphW
        ghost.y = rawY - dragRootY - listGrabFracY * ghost.morphH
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
        pinnedBox.background = if (over && shelfSlotViews.isEmpty()) rounded(tileSel, 10, accent, 2) else null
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
            val insertAt = favInsertIdx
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
            val insertAt = shelfInsertIdx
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

    private fun refreshSidebarDynamic() {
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

    // ---- Drag & drop (v8, arming reworked in v11, carried element
    // and paths reworked in v16) ------------------------------------
    // Every drag carries a single MorphGhost (see its doc): a tab
    // starts in the row shape and flows into the tile shape as the
    // finger nears the grid; a tile starts in the tile shape and
    // flows into the row shape as it leaves the grid. The ghost is
    // positioned from the finger's raw coordinates on every move
    // event, anchored by the grab fraction, so resizing mid-flight
    // cannot make it jump. (The RecyclerView flow drags through
    // ItemTouchHelper with the same ghost handed over at selection —
    // see the tab list section.)
    // Start rules (v16): tiles and shelf rows start on the movement
    // threshold alone — press and move, and the element follows; the
    // long-press survives only as the way to their menus, on a
    // stationary release. Shelf rows keep their horizontal
    // swipe-reveal, so their drag start is vertical travel (or the
    // long-press route). Flow rows keep the helper's long-press,
    // which is what their scrolling can coexist with.
    // Drop paths for a tab (ghost drags start from the shelf):
    // on the grid (register a tile; the tab stays), on another row
    // (reorder to that spot, taking that row's side and folder —
    // crossing between the shelf and the flow moves the tab across),
    // on a folder's header or body (un-stock, into it, at its end),
    // on the flow area (un-stock, at the end).
    // Drop paths for a tile: on another tile (reorder within the
    // grid, v16), on the shelf (stocked: the tile is consumed and
    // lives on as a stocked tab), on the flow (MOVES: the tile
    // leaves the grid and opens as a new tab, v11).
    // The drop target under the finger is tinted while dragging.
    // Known limit: the ghost drag does not auto-scroll the flow
    // (the ItemTouchHelper drag does).

    private class DropZone(
        val rect: Rect,
        val kind: Int,
        val folder: FolderData?,
        val rowTab: TabData?,
        val view: View?,
        val favItem: FavoriteData? = null
    )

    private val zoneFav = 1
    private val zoneRow = 2
    private val zoneFolder = 3
    private val zoneList = 4
    private val zoneTile = 5
    private val zoneShelf = 6

    private var dragGhost: MorphGhost? = null
    private var dragSource: View? = null
    private var ghostDragActive = false
    private var dragTab: TabData? = null
    private var dragFav: FavoriteData? = null
    // The grab point as a fraction of the carried element's size
    // (v16). Anchoring by fraction — not by an absolute offset — is
    // what lets the ghost change size mid-flight (the morph) without
    // jumping: the point under the finger stays the same fraction of
    // the ghost whatever its current size is.
    private var dragGrabFracX = 0f
    private var dragGrabFracY = 0f
    private var dragRootX = 0
    private var dragRootY = 0
    private var dragZones: List<DropZone> = emptyList()
    private var dragZone: DropZone? = null
    private var dragHighlightRestore: (() -> Unit)? = null

    // ---- Unified live displacement (make-room) for grid, shelf, and flow ----
    // Every region tracks its visible views and their resting screen rects
    // captured at drag start. Moving the finger into any region computes an
    // insertion index and slides the other elements out of the way using the
    // single applySlotDisplacement helper, so the gap that opens under the
    // finger is always the exact slot where the drop lands.
    private var favSlotViews: List<View> = emptyList()
    private var favSlotRects: List<Rect> = emptyList()
    private var favFromIdx: Int? = null
    private var favInsertIdx: Int? = null

    private var shelfSlotViews: List<View> = emptyList()
    private var shelfSlotRects: List<Rect> = emptyList()
    private var shelfFromIdx: Int? = null
    private var shelfInsertIdx: Int? = null

    private var flowSlotViews: List<View> = emptyList()
    private var flowSlotRects: List<Rect> = emptyList()
    private var flowSlotTabs: List<TabData> = emptyList()
    private var flowFromIdx: Int? = null
    private var flowInsertIdx: Int? = null

    private fun captureFavSlots(dragged: FavoriteData?) {
        val views = mutableListOf<View>()
        val rects = mutableListOf<Rect>()
        var from: Int? = null
        if (::favBox.isInitialized) {
            for (i in 0 until favBox.childCount) {
                val rowBox = favBox.getChildAt(i) as? LinearLayout ?: continue
                for (j in 0 until rowBox.childCount) {
                    val v = rowBox.getChildAt(j)
                    val f = v.tag as? FavoriteData ?: continue
                    if (f === dragged) from = views.size
                    views += v
                    rects += screenRect(v)
                }
            }
        }
        favSlotViews = views
        favSlotRects = rects
        favFromIdx = from
        favInsertIdx = null
    }

    private fun captureShelfSlots(dragged: TabData?) {
        val views = mutableListOf<View>()
        val rects = mutableListOf<Rect>()
        var from: Int? = null
        if (::pinnedBox.isInitialized) {
            val pinned = space.tabs.filter { it.pinned }
            val count = minOf(pinnedBox.childCount, pinned.size)
            for (i in 0 until count) {
                val v = pinnedBox.getChildAt(i)
                if (dragged != null && pinned[i].id == dragged.id) from = i
                views += v
                rects += screenRect(v)
            }
        }
        shelfSlotViews = views
        shelfSlotRects = rects
        shelfFromIdx = from
        shelfInsertIdx = null
    }

    private fun captureFlowSlots(dragged: TabData? = null) {
        val views = mutableListOf<View>()
        val rects = mutableListOf<Rect>()
        val tabs = mutableListOf<TabData>()
        var from: Int? = null
        if (::tabRecycler.isInitialized) {
            val pairs = mutableListOf<Triple<View, Rect, TabData>>()
            for (i in 0 until tabRecycler.childCount) {
                val child = tabRecycler.getChildAt(i)
                val holder = tabRecycler.getChildViewHolder(child) as? TabRowHolder ?: continue
                val t = holder.tab ?: continue
                pairs += Triple(child, screenRect(child), t)
            }
            pairs.sortBy { it.second.top }
            for ((v, r, t) in pairs) {
                if (dragged != null && t.id == dragged.id) from = views.size
                views += v
                rects += r
                tabs += t
            }
        }
        flowSlotViews = views
        flowSlotRects = rects
        flowSlotTabs = tabs
        flowFromIdx = from
        flowInsertIdx = null
    }

    /** Compute the destination slot coordinates for index [slotIdx],
     *  extrapolating one slot past the end when a cross-area drag
     *  inserts an extra item into the region. */
    private fun slotTargetPoint(rects: List<Rect>, slotIdx: Int, gridColumns: Int?): Pair<Float, Float> {
        if (slotIdx in rects.indices) {
            return rects[slotIdx].left.toFloat() to rects[slotIdx].top.toFloat()
        }
        if (rects.isEmpty()) return 0f to 0f
        if (gridColumns != null && gridColumns >= 2) {
            val gap = dp(11)
            val cellW = rects[0].width() + gap
            val cellH = rects[0].height() + gap
            val originX = rects[0].left
            val originY = rects[0].top
            val col = slotIdx % gridColumns
            val row = slotIdx / gridColumns
            return (originX + col * cellW).toFloat() to (originY + row * cellH).toFloat()
        }
        val last = rects.last()
        val extra = slotIdx - rects.lastIndex
        return last.left.toFloat() to (last.top + extra * tabRowH).toFloat()
    }

    /** Single displacement engine shared by grid, shelf, and flow:
     *  moves every non-dragged view from its resting slot to its
     *  shifted slot so a visual gap opens at [insertIdx]. Passing
     *  insertIdx = null returns every view to its resting slot. */
    private fun applySlotDisplacement(
        views: List<View>,
        rects: List<Rect>,
        fromIdx: Int?,
        insertIdx: Int?,
        gridColumns: Int?
    ) {
        val count = minOf(views.size, rects.size)
        for (i in 0 until count) {
            if (fromIdx != null && i == fromIdx) continue
            val v = views[i]
            val targetIdx = when {
                insertIdx == null -> i
                fromIdx == null -> if (i >= insertIdx) i + 1 else i
                fromIdx < insertIdx && i in (fromIdx + 1)..insertIdx -> i - 1
                fromIdx > insertIdx && i in insertIdx until fromIdx -> i + 1
                else -> i
            }
            val dx: Float
            val dy: Float
            if (targetIdx == i) {
                dx = 0f
                dy = 0f
            } else {
                val (tx, ty) = slotTargetPoint(rects, targetIdx, gridColumns)
                dx = tx - rects[i].left
                dy = ty - rects[i].top
            }
            if (v.translationX != dx || v.translationY != dy) {
                v.animate().translationX(dx).translationY(dy).setDuration(140).start()
            }
        }
    }

    private fun resetSlotDisplacement(views: List<View>, immediate: Boolean) {
        for (v in views) {
            v.animate().cancel()
            if (immediate) {
                v.translationX = 0f
                v.translationY = 0f
            } else if (v.translationX != 0f || v.translationY != 0f) {
                v.animate().translationX(0f).translationY(0f).setDuration(140).start()
            }
        }
    }

    private fun resetAllDisplacements() {
        resetSlotDisplacement(favSlotViews, immediate = true)
        resetSlotDisplacement(shelfSlotViews, immediate = true)
        resetSlotDisplacement(flowSlotViews, immediate = true)
        favSlotViews = emptyList(); favSlotRects = emptyList()
        favFromIdx = null; favInsertIdx = null
        shelfSlotViews = emptyList(); shelfSlotRects = emptyList()
        shelfFromIdx = null; shelfInsertIdx = null
        flowSlotViews = emptyList(); flowSlotRects = emptyList()
        flowSlotTabs = emptyList(); flowFromIdx = null; flowInsertIdx = null
    }

    private fun favInsertIndexAt(rawX: Float, rawY: Float): Int? {
        if (!::favBox.isInitialized || !favBox.isAttachedToWindow) return null
        if (!screenRect(favBox).contains(rawX.toInt(), rawY.toInt())) return null
        val n = favSlotRects.size
        if (n == 0) return 0
        // Check if finger sits directly over an existing tile slot.
        for (i in 0 until n) {
            if (favSlotRects[i].contains(rawX.toInt(), rawY.toInt())) return i
        }
        // Over an empty slot inside the grid: append (or last slot if reordering).
        return if (favFromIdx != null) n - 1 else n
    }

    private fun shelfInsertIndexAt(rawX: Float, rawY: Float): Int? {
        if (!::pinnedBox.isInitialized || !pinnedBox.isAttachedToWindow || pinnedBox.visibility != View.VISIBLE) return null
        val r = screenRect(pinnedBox)
        if (r.height() == 0) r.bottom = r.top + tabRowH
        if (!r.contains(rawX.toInt(), rawY.toInt())) return null
        val n = shelfSlotRects.size
        if (n == 0) return 0
        if (shelfFromIdx != null) {
            for (i in 0 until n) {
                if (rawY < shelfSlotRects[i].bottom) return i
            }
            return n - 1
        }
        for (i in 0 until n) {
            if (rawY < shelfSlotRects[i].centerY()) return i
        }
        return n
    }

    private fun flowInsertIndexAt(rawX: Float, rawY: Float): Int? {
        if (!::tabScrollWrap.isInitialized || !tabScrollWrap.isAttachedToWindow) return null
        if (!screenRect(tabScrollWrap).contains(rawX.toInt(), rawY.toInt())) return null
        val n = flowSlotRects.size
        if (n == 0) return 0
        if (flowFromIdx != null) {
            for (i in 0 until n) {
                if (rawY < flowSlotRects[i].bottom) return i
            }
            return n - 1
        }
        for (i in 0 until n) {
            if (rawY < flowSlotRects[i].centerY()) return i
        }
        return n
    }

    private fun updateCrossAreaDisplacement(rawX: Float, rawY: Float) {
        val nextFav = favInsertIndexAt(rawX, rawY)
        if (nextFav != favInsertIdx) {
            if (favInsertIdx != null && nextFav != null) hapticTick(favBox)
            favInsertIdx = nextFav
            applySlotDisplacement(favSlotViews, favSlotRects, favFromIdx, nextFav, gridColumns = 2)
        }
        val nextShelf = shelfInsertIndexAt(rawX, rawY)
        if (nextShelf != shelfInsertIdx) {
            if (shelfInsertIdx != null && nextShelf != null) hapticTick(pinnedBox)
            shelfInsertIdx = nextShelf
            applySlotDisplacement(shelfSlotViews, shelfSlotRects, shelfFromIdx, nextShelf, gridColumns = null)
        }
        if (ghostDragActive) {
            val nextFlow = flowInsertIndexAt(rawX, rawY)
            if (nextFlow != flowInsertIdx) {
                if (flowInsertIdx != null && nextFlow != null) hapticTick(tabRecycler)
                flowInsertIdx = nextFlow
                applySlotDisplacement(flowSlotViews, flowSlotRects, flowFromIdx, nextFlow, gridColumns = null)
            }
        }
    }

    private fun screenRect(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    /** The row face of a carried tab: favicon + title in a line, the
     *  shape a tab wears in the list and on the shelf. The MorphGhost
     *  supplies the background; this is only the content. */
    private fun tabRowFace(tab: TabData): View {
        val isActive = space.activeTab()?.id == tab.id
        val face = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        face.addView(faviconDot(tab.url))
        face.addView(TextView(this).apply {
            text = tab.displayTitle
            textSize = 15.5f
            setTextColor(if (isActive) textMain else muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(11), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        return face
    }

    /** The tile face of a carried item: glyph + name stacked, the
     *  shape an item wears in the grid. The MorphGhost supplies the
     *  background; this is only the content. */
    private fun tileFace(fav: FavoriteData): View {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        inner.addView(favoriteGlyph(fav))
        return inner
    }

    /**
     * The single carried element of every drag (v16): a ghost holding
     * BOTH faces of the thing being carried — the row face and the
     * tile face — whose size, corner radius, colour and face blend
     * are driven by one morph value: 0 = the row's shape, 1 = the
     * tile's shape. The value is a pure function of the finger's
     * distance to the grid (see morphForPoint), so the shape flows
     * continuously as the finger travels and settles into the tile
     * shape over the grid, instead of snapping at an area boundary —
     * the Arc behaviour the user asked for. The shelf's rows have the
     * row shape, so hovering the shelf simply keeps the row face.
     * Before v16 each drag carried a fixed-shape copy of its source,
     * and the tab-list drag carried the layout-managed row itself,
     * whose on-screen position is recomputed at every item swap —
     * the teleporting ("warp") motion the user reported.
     *
     * The ghost is added to the root last, but child order alone does
     * not put it in front: ViewGroup draws children in Z order
     * (elevation + translationZ), and the sidebar carries 10dp of
     * elevation, the full-screen pages 12dp. At 8dp the ghost lost to
     * both and flew BEHIND the sidebar (v16 on the device: visible
     * over the page, hidden over the sidebar). Its elevation must
     * stay above every sibling in the root — hence 24dp below.
     */
    private inner class MorphGhost(
        private val rowW: Int, private val rowH: Int,
        private val tileW: Int, private val tileH: Int,
        rowFace: View, tileFace: View,
        private val rowColor: Int, private val tileColor: Int
    ) : FrameLayout(this@MainActivity) {
        private val bg = GradientDrawable()
        private val rowFaceV = rowFace
        private val tileFaceV = tileFace

        /** The ghost's current (morphed) size; the drag controller
         *  anchors the ghost to the finger through these, so a resize
         *  mid-flight cannot make the ghost jump. */
        var morphW = rowW
            private set
        var morphH = rowH
            private set
        private var morph = -1f

        init {
            bg.setColor(rowColor)
            bg.cornerRadius = dpF(10)
            background = bg
            // Above the sidebar (10dp) and the full-screen pages
            // (12dp): Z order, not add order, decides what is in
            // front among the root's children (see the class doc).
            elevation = dpF(24)
            addView(tileFace, LayoutParams(tileW, tileH).apply {
                gravity = Gravity.CENTER
            })
            addView(rowFace, LayoutParams(rowW, rowH).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            })
            applyMorph(0f)
        }

        fun applyMorph(t: Float) {
            if (t == morph) return
            morph = t
            morphW = (rowW + (tileW - rowW) * t).toInt()
            morphH = (rowH + (tileH - rowH) * t).toInt()
            val lp = layoutParams
            if (lp != null && (lp.width != morphW || lp.height != morphH)) {
                lp.width = morphW
                lp.height = morphH
                layoutParams = lp
            }
            bg.cornerRadius = dpF(10) + dpF(5) * t
            bg.setColor(blend(rowColor, tileColor, t))
            rowFaceV.alpha = 1f - t
            tileFaceV.alpha = t
            rowFaceV.visibility = if (t >= 0.999f) INVISIBLE else VISIBLE
            tileFaceV.visibility = if (t <= 0.001f) INVISIBLE else VISIBLE
        }

        private fun blend(a: Int, b: Int, t: Float): Int {
            fun ch(shift: Int): Int {
                val ca = (a shr shift) and 0xFF
                val cb = (b shr shift) and 0xFF
                return ca + ((cb - ca) * t).toInt()
            }
            return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }

    /** The width one grid tile is laid out at (two per row, one gap). */
    private fun gridTileWidth(rowW: Int): Int =
        if (favBox.width > 0) (favBox.width - dp(11)) / 2 else (rowW - dp(11)) / 2

    private fun buildMorphGhostForTab(tab: TabData, rowW: Int): MorphGhost {
        val isActive = space.activeTab()?.id == tab.id
        val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
        val asFav = FavoriteData(tab.title.ifBlank { host }, tab.url)
        return MorphGhost(
            rowW, tabRowH, gridTileWidth(rowW), dp(64),
            tabRowFace(tab), tileFace(asFav),
            if (isActive) tileSel else rowFace, tile
        )
    }

    private fun buildMorphGhostForFav(fav: FavoriteData, tileW: Int, tileH: Int): MorphGhost {
        val rowW = if (tabRecycler.width > 0) tabRecycler.width else tileW * 2 + dp(11)
        val asTab = TabData(0L, fav.url, fav.name)
        return MorphGhost(
            rowW, tabRowH, tileW, tileH,
            tabRowFace(asTab), tileFace(fav),
            rowFace, tile
        )
    }

    /**
     * The morph value for a finger position: 1 while the finger is
     * over the grid, ramping down to 0 across a band outside it. A
     * pure function of position, recomputed on every move event, so
     * the carried shape tracks the finger's travel continuously in
     * both directions (tab → grid and tile → list share the one
     * formula, mirrored by where the drag starts).
     */
    private fun morphForPoint(rawX: Float, rawY: Float): Float {
        if (!::favBox.isInitialized || favBox.width == 0) return 0f
        val r = screenRect(favBox)
        if (r.contains(rawX.toInt(), rawY.toInt())) return 1f
        val dx = when {
            rawX < r.left -> r.left - rawX
            rawX > r.right -> rawX - r.right
            else -> 0f
        }
        val dy = when {
            rawY < r.top -> r.top - rawY
            rawY > r.bottom -> rawY - r.bottom
            else -> 0f
        }
        val dist = sqrt(dx * dx + dy * dy)
        return (1f - dist / dpF(40)).coerceIn(0f, 1f)
    }

    private fun beginTabDrag(face: View, tab: TabData, downRawX: Float, downRawY: Float) {
        val wrap = face.parent as? View ?: return
        ghostDragActive = true
        hapticTick(wrap)
        face.parent?.requestDisallowInterceptTouchEvent(true)
        wrap.scaleX = 1f; wrap.scaleY = 1f
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        dragRootX = rootLoc[0]; dragRootY = rootLoc[1]
        val loc = IntArray(2)
        wrap.getLocationOnScreen(loc)
        dragGrabFracX = if (wrap.width > 0) (downRawX - loc[0]) / wrap.width else 0.5f
        dragGrabFracY = if (wrap.height > 0) (downRawY - loc[1]) / wrap.height else 0.5f
        val ghost = buildMorphGhostForTab(tab, wrap.width)
        dragGhost = ghost
        root.addView(ghost, FrameLayout.LayoutParams(wrap.width, tabRowH))
        captureFavSlots(null)
        captureShelfSlots(if (tab.pinned) tab else null)
        captureFlowSlots(if (!tab.pinned) tab else null)
        positionDragGhost(downRawX, downRawY)
        wrap.alpha = 0.0f
        dragSource = wrap
        dragTab = tab
        dragFav = null
        dragZones = buildTabZones(tab)
        dragZone = null
    }

    private fun beginFavDrag(tile: View, fav: FavoriteData, downRawX: Float, downRawY: Float) {
        ghostDragActive = true
        hapticTick(tile)
        tile.parent?.requestDisallowInterceptTouchEvent(true)
        tile.scaleX = 1f; tile.scaleY = 1f
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        dragRootX = rootLoc[0]; dragRootY = rootLoc[1]
        val loc = IntArray(2)
        tile.getLocationOnScreen(loc)
        dragGrabFracX = if (tile.width > 0) (downRawX - loc[0]) / tile.width else 0.5f
        dragGrabFracY = if (tile.height > 0) (downRawY - loc[1]) / tile.height else 0.5f
        val ghost = buildMorphGhostForFav(fav, tile.width, tile.height)
        dragGhost = ghost
        root.addView(ghost, FrameLayout.LayoutParams(tile.width, tile.height))
        captureFavSlots(fav)
        captureShelfSlots(null)
        captureFlowSlots()
        positionDragGhost(downRawX, downRawY)
        tile.alpha = 0.0f
        dragSource = tile
        dragFav = fav
        dragTab = null
        dragZones = buildFavZones(fav)
        dragZone = null
    }

    /** Drop zones for a tile drag (v16): the other tiles (dropping
     *  on one reorders within the grid — this path did not exist
     *  before v16, so a tile could be picked up but had nowhere to
     *  land inside its own grid), the shelf (dropping there stocks
     *  the tile), then the tab list (the move out, the v11 path).
     *  An empty shelf gets one row of height, as in the list drag's
     *  shelf hover: the place the first stocked row would appear. */
    private fun buildFavZones(dragged: FavoriteData): List<DropZone> {
        val zones = mutableListOf<DropZone>()
        for (i in 0 until favBox.childCount) {
            val rowBox = favBox.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until rowBox.childCount) {
                val v = rowBox.getChildAt(j)
                val f = v.tag as? FavoriteData ?: continue
                if (f === dragged) continue
                zones += DropZone(screenRect(v), zoneTile, null, null, v, f)
            }
        }
        val shelfRect = screenRect(pinnedBox)
        if (shelfRect.height() == 0) shelfRect.bottom = shelfRect.top + tabRowH
        zones += DropZone(shelfRect, zoneShelf, null, null, pinnedBox)
        zones += DropZone(screenRect(tabScrollWrap), zoneList, null, null, tabScrollWrap)
        return zones
    }

    /** Touch handling for a tile (v16): the drag starts on the
     *  movement threshold alone — press and move, and the tile
     *  follows. The long-press is no longer a gate for picking a
     *  tile up (the user rejected the hold as a toll on an operation
     *  used constantly); it survives only as the way to the remove
     *  menu, on a stationary release. A plain tap still opens the
     *  site (the tile's click listener), and a movement-started drag
     *  that ends where it began, over nothing, cancels quietly
     *  instead of popping the menu a sloppy tap never asked for. */
    private fun installFavDrag(tile: View, fav: FavoriteData) {
        var downRawX = 0f
        var downRawY = 0f
        var armed = false
        var dragging = false
        var dragFromPress = false

        tile.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    armed = false; dragging = false; dragFromPress = false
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
                        abs(dx) > dpF(6) || abs(dy) > dpF(6) -> {
                            dragging = true
                            dragFromPress = armed
                            tile.cancelLongPress()
                            beginFavDrag(tile, fav, downRawX, downRawY)
                            dragMove(ev.rawX, ev.rawY)
                            true
                        }
                        else -> false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    when {
                        dragging -> {
                            dragging = false; armed = false
                            val movedFar = abs(ev.rawX - downRawX) > dpF(12) ||
                                abs(ev.rawY - downRawY) > dpF(12)
                            if (!dragFromPress && !movedFar &&
                                zoneAt(ev.rawX, ev.rawY) == null
                            ) {
                                cancelDrag()
                            } else {
                                endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                            }
                            true
                        }
                        armed -> {
                            armed = false
                            tile.scaleX = 1f; tile.scaleY = 1f
                            true
                        }
                        else -> false
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    tile.scaleX = 1f; tile.scaleY = 1f
                    if (dragging) {
                        dragging = false
                        cancelDrag()
                    }
                    armed = false
                    false
                }
                else -> false
            }
        }
    }

    private fun buildTabZones(tab: TabData): List<DropZone> {
        val zones = mutableListOf<DropZone>()
        // Grid first: dropping a tab here registers it as a tile.
        zones += DropZone(screenRect(favBox), zoneFav, null, null, favBox)
        // Shelf container (for dropping a flow tab onto an empty or occupied shelf).
        if (::pinnedBox.isInitialized && pinnedBox.visibility == View.VISIBLE) {
            val shelfRect = screenRect(pinnedBox)
            if (shelfRect.height() == 0) shelfRect.bottom = shelfRect.top + tabRowH
            zones += DropZone(shelfRect, zoneShelf, null, null, pinnedBox)
        }
        // Rows before folders, so a folder's own child rows resolve
        // to a position inside that folder rather than its end. Both
        // areas' rows are targets (v16): a stocked tab dropped on a
        // list row leaves the shelf and takes that row's place, just
        // as a stocked tab dropped on a shelf row reorders there.
        for (t in space.tabs) {
            if (t.id == tab.id) continue
            val wrap = tabRowWraps[t.id] ?: listRowView(t.id) ?: continue
            zones += DropZone(screenRect(wrap), zoneRow, null, t, wrap)
        }
        for (folder in space.folders) {
            val header = folderHeaderViews[folder.id] ?: continue
            val r = screenRect(header)
            if (folder.expanded) {
                var bottom = r.bottom
                for (t in space.tabs) {
                    if (t.folderId == folder.id && !t.pinned) {
                        (tabRowWraps[t.id] ?: listRowView(t.id))?.let { w ->
                            val wr = screenRect(w)
                            if (wr.bottom > bottom) bottom = wr.bottom
                        }
                    }
                }
                r.bottom = bottom
            }
            zones += DropZone(r, zoneFolder, folder, null, header)
        }
        // The list area itself last (its rect contains the rows
        // above): dropping a stocked tab here un-stocks it, at the
        // end of the list.
        zones += DropZone(screenRect(tabScrollWrap), zoneList, null, null, tabScrollWrap)
        return zones
    }

    /** The laid-out list row for a tab, if it is currently on screen
     *  in the RecyclerView. (Shelf rows live in tabRowWraps; list
     *  rows are the RecyclerView's children and are not registered
     *  anywhere, so they are found by walking the children.) */
    private fun listRowView(tabId: Long): View? {
        if (!::tabRecycler.isInitialized) return null
        for (i in 0 until tabRecycler.childCount) {
            val child = tabRecycler.getChildAt(i)
            val holder = tabRecycler.getChildViewHolder(child) as? TabRowHolder ?: continue
            if (holder.tab?.id == tabId) return child
        }
        return null
    }

    /** Place the ghost for one move event: morph first (so the size
     *  used for anchoring is this event's size), then put the grab
     *  fraction of the ghost exactly under the finger. Position is a
     *  pure function of the finger's raw coordinates on every event —
     *  nothing accumulates and no layout pass feeds back into it,
     *  which is what keeps the motion a continuous follow instead of
     *  the pre-v16 warp. */
    private fun positionDragGhost(rawX: Float, rawY: Float) {
        val ghost = dragGhost ?: return
        ghost.applyMorph(morphForPoint(rawX, rawY))
        ghost.x = rawX - dragRootX - dragGrabFracX * ghost.morphW
        ghost.y = rawY - dragRootY - dragGrabFracY * ghost.morphH
    }

    private fun dragMove(rawX: Float, rawY: Float) {
        positionDragGhost(rawX, rawY)
        updateCrossAreaDisplacement(rawX, rawY)
        updateDragZone(rawX, rawY)
    }

    private fun updateDragZone(rawX: Float, rawY: Float) {
        val zone = dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }
        if (zone === dragZone) return
        clearDragHighlight()
        dragZone = zone
        if (zone == null) return
        when (zone.kind) {
            zoneFav -> {
                // Live slot displacement opens the gap; no border highlight needed.
            }
            zoneRow -> {
                // Live slot displacement opens the gap; no border highlight needed.
            }
            zoneFolder -> {
                val header = zone.view ?: return
                header.background = rounded(tileSel, 10)
                dragHighlightRestore = { header.background = null }
            }
            zoneList -> {
                if (flowSlotViews.isEmpty()) {
                    tabScrollWrap.background =
                        rounded(Color.argb(0x20, 0x5B, 0x8C, 0xFF), 12, accent, 2)
                    dragHighlightRestore = { tabScrollWrap.background = null }
                }
            }
            zoneTile -> {
                // Live slot displacement opens the gap; no border highlight needed.
            }
            zoneShelf -> {
                if (shelfSlotViews.isEmpty()) {
                    pinnedBox.background = rounded(tileSel, 10, accent, 2)
                    dragHighlightRestore = { pinnedBox.background = null }
                }
            }
        }
    }

    private fun clearDragHighlight() {
        dragHighlightRestore?.invoke()
        dragHighlightRestore = null
    }

    private fun cleanupDragViews() {
        // The flag drops here, before endDrag runs the drop itself,
        // so the drop's own rebuild is not suspended by the guard.
        ghostDragActive = false
        clearDragHighlight()
        resetAllDisplacements()
        dragGhost?.let { root.removeView(it) }
        dragGhost = null
        dragSource?.alpha = 1f
        dragSource = null
        dragTab = null
        dragFav = null
        dragZones = emptyList()
        dragZone = null
    }

    private fun cancelDrag() {
        cleanupDragViews()
    }

    private fun zoneAt(rawX: Float, rawY: Float): DropZone? =
        dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }

    private fun endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
        val zone = zoneAt(rawX, rawY)
        val tab = dragTab
        val fav = dragFav
        val favTargetIdx = favInsertIdx
        val shelfTargetIdx = shelfInsertIdx
        val flowTargetIdx = flowInsertIdx
        val flowSnapshot = flowSlotTabs.toList()
        val flowTargetAnchor = if (flowTargetIdx != null && flowTargetIdx in flowSnapshot.indices) {
            flowSnapshot[flowTargetIdx]
        } else null
        val moved = abs(rawX - startRawX) > dpF(12) || abs(rawY - startRawY) > dpF(12)
        cleanupDragViews()
        when {
            tab != null && favTargetIdx != null -> {
                executeTabDrop(tab, DropZone(Rect(), zoneFav, null, null, favBox), rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
            }
            tab != null && shelfTargetIdx != null -> {
                executeTabDrop(tab, DropZone(Rect(), zoneShelf, null, null, pinnedBox), rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
            }
            tab != null && zone != null -> {
                executeTabDrop(tab, zone, rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
            }
            tab != null && flowTargetIdx != null -> {
                executeTabDrop(tab, DropZone(Rect(), zoneList, null, null, tabScrollWrap), rawY, favTargetIdx, shelfTargetIdx, flowTargetIdx, flowSnapshot, flowTargetAnchor)
            }
            fav != null && shelfTargetIdx != null -> {
                // Dropped on the shelf: the tile is stocked at the opened slot (v16).
                executeTileToShelf(fav, shelfTargetIdx)
            }
            fav != null && zone != null && zone.kind == zoneShelf -> {
                executeTileToShelf(fav, shelfTargetIdx)
            }
            fav != null && favTargetIdx != null && moved -> {
                // Dropped inside the grid: land at the slot that opened under the finger.
                executeTileReorder(fav, favTargetIdx)
            }
            fav != null && zone != null && zone.kind == zoneTile && zone.favItem != null -> {
                val anchorIdx = state.favorites.indexOf(zone.favItem)
                if (anchorIdx >= 0) executeTileReorder(fav, anchorIdx)
            }
            fav != null && zone != null -> {
                // Dropping a tile on the list MOVES it (v11): the
                // favorite is consumed and lives on as the new tab.
                state.favorites.remove(fav)
                saveState()
                addTabWithUrl(fav.url, fav.name)
            }
            // No long-press popup menus: releasing without moving does nothing.
            tab != null && !moved -> Unit
            fav != null && !moved -> Unit
        }
    }

    private fun executeTabDrop(
        tab: TabData,
        zone: DropZone,
        rawY: Float,
        favTargetIdx: Int? = null,
        shelfTargetIdx: Int? = null,
        flowTargetIdx: Int? = null,
        flowSnapshot: List<TabData> = emptyList(),
        flowTargetAnchor: TabData? = null
    ) {
        when (zone.kind) {
            zoneFav -> {
                if (state.favorites.none { it.url == tab.url }) {
                    val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
                    val entry = FavoriteData(tab.title.ifBlank { host }, tab.url)
                    val pos = (favTargetIdx ?: state.favorites.size).coerceIn(0, state.favorites.size)
                    state.favorites.add(pos, entry)
                }
                saveState()
                refreshSidebarDynamic()
            }
            zoneShelf -> {
                val sp = space
                tab.pinned = true
                tab.folderId = null
                val pinnedNow = sp.tabs.filter { it.pinned && it.id != tab.id }.toMutableList()
                val pos = (shelfTargetIdx ?: pinnedNow.size).coerceIn(0, pinnedNow.size)
                pinnedNow.add(pos, tab)
                val rest = sp.tabs.filter { !it.pinned && it.id != tab.id }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedNow)
                sp.tabs.addAll(rest)
                saveState()
                refreshSidebarDynamic()
            }
            zoneFolder -> {
                val folder = zone.folder ?: return
                val sp = space
                sp.tabs.remove(tab)
                // A stocked tab filed into a folder leaves the shelf.
                tab.pinned = false
                tab.folderId = folder.id
                sp.tabs += tab
                saveState()
                refreshSidebarDynamic()
            }
            zoneRow, zoneList -> {
                val sp = space
                if (flowTargetIdx != null) {
                    val remaining = flowSnapshot.filter { it.id != tab.id }.toMutableList()
                    val pos = flowTargetIdx.coerceIn(0, remaining.size)
                    tab.pinned = false
                    tab.folderId = remaining.getOrNull(pos - 1)?.folderId
                        ?: remaining.getOrNull(pos)?.folderId
                    remaining.add(pos, tab)
                    val inFlow = remaining.map { it.id }.toHashSet()
                    val newTabs = mutableListOf<TabData>()
                    newTabs += sp.tabs.filter { it.pinned && it.id != tab.id }
                    newTabs += remaining
                    newTabs += sp.tabs.filter { !it.pinned && it.id !in inFlow && it.id != tab.id }
                    sp.tabs.clear()
                    sp.tabs.addAll(newTabs)
                    saveState()
                    refreshSidebarDynamic()
                    return
                }
                if (zone.kind == zoneRow) {
                    val anchor = zone.rowTab ?: return
                    val before = rawY < zone.rect.centerY()
                    sp.tabs.remove(tab)
                    if (!anchor.pinned) tab.pinned = false
                    if (!tab.pinned) tab.folderId = anchor.folderId
                    val idx = sp.tabs.indexOf(anchor)
                    if (idx < 0) sp.tabs += tab else sp.tabs.add(if (before) idx else idx + 1, tab)
                    saveState()
                    refreshSidebarDynamic()
                } else if (tab.pinned) {
                    sp.tabs.remove(tab)
                    tab.pinned = false
                    tab.folderId = flowTargetAnchor?.folderId
                    val idx = flowTargetAnchor?.let { sp.tabs.indexOf(it) } ?: -1
                    if (idx < 0) sp.tabs += tab else sp.tabs.add(idx, tab)
                    saveState()
                    refreshSidebarDynamic()
                }
            }
        }
    }

    /** Reorder within the grid: the dragged tile lands at the exact
     *  slot index that opened while dragging. */
    private fun executeTileReorder(fav: FavoriteData, targetIndex: Int) {
        val from = state.favorites.indexOf(fav)
        if (from < 0) return
        val dest = targetIndex.coerceIn(0, state.favorites.lastIndex)
        if (from == dest) return
        state.favorites.removeAt(from)
        state.favorites.add(dest, fav)
        saveState()
        refreshSidebarDynamic()
    }

    /** Stock a tile (v16): the tile leaves the grid and lives on as
     *  a stocked tab at [insertIndex] (or the end when null). */
    private fun executeTileToShelf(fav: FavoriteData, insertIndex: Int? = null) {
        val sp = space
        val existing = sp.tabs.firstOrNull { it.url == fav.url }
        when {
            existing != null && existing.pinned -> Unit
            existing != null -> {
                existing.pinned = true
                existing.folderId = null
                state.favorites.remove(fav)
                if (insertIndex != null) {
                    val pinnedNow = sp.tabs.filter { it.pinned && it.id != existing.id }.toMutableList()
                    pinnedNow.add(insertIndex.coerceIn(0, pinnedNow.size), existing)
                    val rest = sp.tabs.filter { !it.pinned }
                    sp.tabs.clear()
                    sp.tabs.addAll(pinnedNow)
                    sp.tabs.addAll(rest)
                }
            }
            else -> {
                val tab = TabData(state.newId(), fav.url, fav.name, pinned = true)
                val pinnedNow = sp.tabs.filter { it.pinned }.toMutableList()
                val pos = (insertIndex ?: pinnedNow.size).coerceIn(0, pinnedNow.size)
                pinnedNow.add(pos, tab)
                val rest = sp.tabs.filter { !it.pinned }
                sp.tabs.clear()
                sp.tabs.addAll(pinnedNow)
                sp.tabs.addAll(rest)
                if (sp.activeTab() == null) sp.activeTabId = tab.id
                state.favorites.remove(fav)
            }
        }
        saveState()
        refreshSidebarDynamic()
    }

    // ---- History / archive page (v8, direction corrected in v9) --------------
    // A standalone full-screen page like the settings page, opened by
    // swiping the address pill left-to-right. Two lists behind a
    // simple switch: the browsing history (recorded on main-frame
    // finishes, newest first, capped) and the archive (tabs closed by
    // the left-swipe archive button). Tapping an entry opens it as a
    // new tab; an archive entry is consumed by reopening (it lives as
    // a tab again).
    //
    // Direction (v9): the page's motion follows the finger that
    // summoned it, the same rule as the sidebar and the left-swipe
    // new page. The pill swipe travels rightward, so the page tracks
    // the finger in from the LEFT edge, moving rightward; letting go
    // past the threshold (the new-page drag's: 35% of the width,
    // capped) commits and the rest of the slide plays out, letting go
    // before it cancels and the page slides back out to the left.
    // Closing (header ‹, Android back, sidebar close) is the exact
    // reverse: the page exits to the left. v8 had the entrance
    // backwards — in from the right against a rightward swipe.

    /** True once a history drag has committed (or an exit is due);
     *  guards the exit animation against double starts. */
    private var historyOpen = false

    /**
     * Unified Axis-A horizontal swipe on any empty surface of the sidebar:
     *   [ History / Archive ]  <->  [ Space 0 ]  <->  [ Space 1 ] ...  <->  [ Close ]
     * - Rightward from Space 0: tracks the history page in from the left.
     * - Rightward from Space N (N > 0): tracks toward Space N-1.
     * - Leftward from Space N (N < last): tracks toward Space N+1.
     * - Leftward from the last space: tracks the sidebar closed.
     */
    private fun installSidebarHorizontalSwipe(target: View, consumeDown: Boolean) {
        var downRawX = 0f
        var downRawY = 0f
        var mode = SidebarSwipeMode.UNDECIDED
        var activeSpaceIdx = 0

        fun finishOrCancel(dx: Float) {
            val w = sidebarWidth.toFloat().coerceAtLeast(dpF(260))
            when (mode) {
                SidebarSwipeMode.HISTORY_DRAG -> finishHistoryDrag(dx)
                SidebarSwipeMode.SPACE_PREV -> {
                    val threshold = minOf(w * 0.25f, dpF(80))
                    if (dx >= threshold && activeSpaceIdx > 0) {
                        switchSpaceAnimated(state.spaces[activeSpaceIdx - 1], direction = -1)
                    } else {
                        spaceContentBox.animate().translationX(0f).alpha(1f).setDuration(150).start()
                    }
                }
                SidebarSwipeMode.SPACE_NEXT -> {
                    val threshold = minOf(w * 0.25f, dpF(80))
                    if (-dx >= threshold && activeSpaceIdx < state.spaces.lastIndex) {
                        switchSpaceAnimated(state.spaces[activeSpaceIdx + 1], direction = 1)
                    } else {
                        spaceContentBox.animate().translationX(0f).alpha(1f).setDuration(150).start()
                    }
                }
                SidebarSwipeMode.CLOSE_SIDEBAR -> {
                    val threshold = minOf(w * 0.25f, dpF(70))
                    if (-dx >= threshold) {
                        closeSidebar()
                    } else {
                        sidebar.animate().translationX(0f).setDuration(150).start()
                    }
                }
                SidebarSwipeMode.UNDECIDED, SidebarSwipeMode.IGNORED -> Unit
            }
            mode = SidebarSwipeMode.UNDECIDED
        }

        target.setOnTouchListener { _, ev ->
            if (dragInProgress) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    mode = SidebarSwipeMode.UNDECIDED
                    activeSpaceIdx = state.spaces.indexOfFirst { it.id == state.currentSpaceId }
                        .coerceAtLeast(0)
                    consumeDown
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val wasTracking = mode.isTracking
                    if (wasTracking) finishOrCancel(0f)
                    mode = SidebarSwipeMode.IGNORED
                    wasTracking || consumeDown
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when (mode) {
                        SidebarSwipeMode.UNDECIDED -> when {
                            abs(dx) > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                                abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_RELAXED -> {
                                if (dx > 0) {
                                    if (activeSpaceIdx == 0) {
                                        mode = SidebarSwipeMode.HISTORY_DRAG
                                        beginHistoryDrag()
                                        applyHistoryDrag(dx)
                                    } else {
                                        mode = SidebarSwipeMode.SPACE_PREV
                                        spaceContentBox.animate().cancel()
                                        spaceContentBox.translationX = dx * 0.65f
                                    }
                                } else {
                                    if (activeSpaceIdx < state.spaces.lastIndex) {
                                        mode = SidebarSwipeMode.SPACE_NEXT
                                        spaceContentBox.animate().cancel()
                                        spaceContentBox.translationX = dx * 0.65f
                                    } else {
                                        mode = SidebarSwipeMode.CLOSE_SIDEBAR
                                        sidebar.animate().cancel()
                                        sidebar.translationX = dx.coerceIn(-sidebarWidth.toFloat(), 0f)
                                    }
                                }
                                true
                            }
                            abs(dy) > dpF(GestureThresholds.VERTICAL_CANCEL_SLOP_DP) -> {
                                mode = SidebarSwipeMode.IGNORED
                                consumeDown
                            }
                            else -> consumeDown
                        }
                        SidebarSwipeMode.HISTORY_DRAG -> {
                            applyHistoryDrag(dx)
                            true
                        }
                        SidebarSwipeMode.SPACE_PREV -> {
                            spaceContentBox.translationX = dx.coerceAtLeast(0f) * 0.65f
                            true
                        }
                        SidebarSwipeMode.SPACE_NEXT -> {
                            spaceContentBox.translationX = dx.coerceAtMost(0f) * 0.65f
                            true
                        }
                        SidebarSwipeMode.CLOSE_SIDEBAR -> {
                            sidebar.translationX = dx.coerceIn(-sidebarWidth.toFloat(), 0f)
                            true
                        }
                        SidebarSwipeMode.IGNORED -> consumeDown
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasTracking = mode.isTracking
                    if (wasTracking) {
                        val finalDx = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                            ev.rawX - downRawX
                        } else 0f
                        finishOrCancel(finalDx)
                    } else {
                        mode = SidebarSwipeMode.UNDECIDED
                    }
                    wasTracking || consumeDown
                }
                else -> consumeDown
            }
        }
    }

    private fun installPillSwipe(target: View) {
        var downRawX = 0f
        var downRawY = 0f
        var mode = PillSwipeMode.UNDECIDED
        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY; mode = PillSwipeMode.UNDECIDED
                    false
                }
                // A second finger is not a swipe: drop any tracking
                // and stay dead until a fresh ACTION_DOWN.
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val wasTracking = mode == PillSwipeMode.TRACKING_HISTORY
                    if (wasTracking) slideHistoryOut()
                    mode = PillSwipeMode.IGNORED
                    wasTracking
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when (mode) {
                        PillSwipeMode.UNDECIDED -> when {
                            dx > dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                                abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT -> {
                                mode = PillSwipeMode.TRACKING_HISTORY
                                beginHistoryDrag()
                                applyHistoryDrag(dx)
                                true
                            }
                            abs(dx) > dpF(GestureThresholds.SWIPE_SLOP_DP) ||
                                abs(dy) > dpF(GestureThresholds.SWIPE_SLOP_DP) -> {
                                mode = PillSwipeMode.IGNORED // vertical or leftward: the pill's own business
                                false
                            }
                            else -> false
                        }
                        PillSwipeMode.TRACKING_HISTORY -> {
                            applyHistoryDrag(dx)
                            true
                        }
                        PillSwipeMode.IGNORED -> false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasTracking = mode == PillSwipeMode.TRACKING_HISTORY
                    if (wasTracking) {
                        if (ev.actionMasked == MotionEvent.ACTION_UP) {
                            finishHistoryDrag(ev.rawX - downRawX)
                        } else {
                            slideHistoryOut()
                        }
                    }
                    mode = PillSwipeMode.UNDECIDED
                    wasTracking
                }
                else -> false
            }
        }
    }

    private fun historyPageWidth(): Float =
        (if (historyPage.width > 0) historyPage.width
        else resources.displayMetrics.widthPixels).toFloat()

    private fun beginHistoryDrag() {
        historyPage.animate().cancel()
        refreshHistoryPage()
        historyPage.visibility = View.VISIBLE
        hideKeyboard()
        historyPage.translationX = -historyPageWidth()
    }

    private fun applyHistoryDrag(dx: Float) {
        val w = historyPageWidth()
        historyPage.translationX = (-w + dx).coerceIn(-w, 0f)
    }

    private fun finishHistoryDrag(dx: Float) {
        val threshold = minOf(historyPageWidth() * 0.35f, dpF(260))
        if (dx >= threshold) {
            historyOpen = true
            historyPage.animate().translationX(0f).setDuration(160).start()
        } else {
            slideHistoryOut()
        }
    }

    /** The one exit path, shared by a cancelled drag and every
     *  close: out to the left, the reverse of the entrance. */
    private fun slideHistoryOut() {
        historyOpen = false
        historyPage.animate().cancel()
        historyPage.animate().translationX(-historyPageWidth()).setDuration(200)
            .withEndAction {
                historyPage.visibility = View.GONE
                historyPage.translationX = 0f
            }
            .start()
    }

    /** Leftward finger-tracked swipe on the history page slides it back
     *  to the left, returning seamlessly to Space 0 along Axis A. */
    private fun installHistoryDismissSwipe(target: View, consumeDown: Boolean) {
        var downRawX = 0f
        var downRawY = 0f
        var mode = HistoryDismissMode.UNDECIDED
        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY; mode = HistoryDismissMode.UNDECIDED
                    consumeDown
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val wasDismissing = mode == HistoryDismissMode.DISMISSING
                    if (wasDismissing) {
                        historyPage.animate().translationX(0f).setDuration(150).start()
                    }
                    mode = HistoryDismissMode.IGNORED
                    wasDismissing || consumeDown
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when (mode) {
                        HistoryDismissMode.UNDECIDED -> when {
                            dx < -dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                                abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_RELAXED -> {
                                mode = HistoryDismissMode.DISMISSING
                                hideKeyboard()
                                historyPage.animate().cancel()
                                historyPage.translationX = dx.coerceIn(-historyPageWidth(), 0f)
                                true
                            }
                            abs(dy) > dpF(GestureThresholds.VERTICAL_CANCEL_SLOP_DP) ||
                                dx > dpF(GestureThresholds.VERTICAL_CANCEL_SLOP_DP) -> {
                                mode = HistoryDismissMode.IGNORED
                                consumeDown
                            }
                            else -> consumeDown
                        }
                        HistoryDismissMode.DISMISSING -> {
                            historyPage.translationX = dx.coerceIn(-historyPageWidth(), 0f)
                            true
                        }
                        HistoryDismissMode.IGNORED -> consumeDown
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDismissing = mode == HistoryDismissMode.DISMISSING
                    mode = HistoryDismissMode.UNDECIDED
                    if (wasDismissing) {
                        val dx = if (ev.actionMasked == MotionEvent.ACTION_UP) ev.rawX - downRawX else 0f
                        val threshold = minOf(historyPageWidth() * 0.25f, dpF(90))
                        if (-dx >= threshold) {
                            slideHistoryOut()
                        } else {
                            historyPage.animate().translationX(0f).setDuration(150).start()
                        }
                        true
                    } else consumeDown
                }
                else -> consumeDown
            }
        }
    }

    private fun buildHistoryPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sbBg, sbBg2)
            )
            setPadding(dp(16), dp(16), dp(16), dp(12))
            elevation = dpF(12)
            visibility = View.GONE
        }
        // Consume touches on background and allow left-swipe back to sidebar.
        installHistoryDismissSwipe(page, consumeDown = true)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(12))
        }
        header.addView(TextView(this).apply {
            text = "ライブラリ"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        header.addView(navButton("›") { hideHistoryPage() })
        page.addView(header)

        // Inline search pill matching the sidebar address pill
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(tile, 12)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        historySearchEdit = EditText(this).apply {
            hint = "履歴・アーカイブを検索..."
            textSize = 14.5f
            setTextColor(textMain)
            setHintTextColor(muted)
            isSingleLine = true
            background = null
            setPadding(dp(14), dp(10), dp(6), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    historyQuery = s?.toString()?.trim() ?: ""
                    refreshHistoryPage()
                }
            })
        }
        searchRow.addView(historySearchEdit)
        searchRow.addView(TextView(this).apply {
            text = "✕"
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener {
                historySearchEdit.setText("")
                hideKeyboard()
            }
        })
        page.addView(searchRow)

        // Segmented pill switcher (履歴 | アーカイブ)
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 12)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        histTabHistory = TextView(this).apply {
            text = "履歴"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { historyMode = 0; refreshHistoryPage() }
        }
        histTabArchive = TextView(this).apply {
            text = "アーカイブ"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { historyMode = 1; refreshHistoryPage() }
        }
        switchRow.addView(histTabHistory)
        switchRow.addView(histTabArchive)
        page.addView(switchRow)

        historyListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(historyListBox)
        }
        installHistoryDismissSwipe(scroll, consumeDown = false)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return page
    }

    /** Closing is the entrance reversed: the page slides back out
     *  to the left (a right-to-left travel) over the usual 200ms,
     *  then leaves the hierarchy state clean. A call while an exit
     *  is already running — or while a pill drag is still
     *  uncommitted — does nothing; the drag's release decides. */
    private fun hideHistoryPage() {
        if (!::historyPage.isInitialized) return
        if (historyPage.visibility != View.VISIBLE) return
        if (!historyOpen) return
        slideHistoryOut()
    }

    private fun isHistoryPageShown(): Boolean =
        ::historyPage.isInitialized && historyPage.visibility == View.VISIBLE

    private fun dateBucketLabel(millis: Long): String {
        if (millis <= 0L) return "以前"
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val sameYear = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR)
        val diff = now.get(java.util.Calendar.DAY_OF_YEAR) - then.get(java.util.Calendar.DAY_OF_YEAR)
        return when {
            sameYear && diff == 0 -> "今日"
            sameYear && diff == 1 -> "昨日"
            else -> "以前"
        }
    }

    private fun sectionHeaderView(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.argb(0xB3, 0xA3, 0xA8, 0xC2))
        setPadding(dp(6), dp(12), dp(6), dp(6))
    }

    private fun refreshHistoryPage() {
        if (!::historyListBox.isInitialized) return
        val selBg = rounded(tileSel, 9)
        histTabHistory.background = if (historyMode == 0) selBg else null
        histTabArchive.background = if (historyMode == 1) selBg else null
        histTabHistory.setTextColor(if (historyMode == 0) textMain else muted)
        histTabArchive.setTextColor(if (historyMode == 1) textMain else muted)
        histTabHistory.typeface = if (historyMode == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        histTabArchive.typeface = if (historyMode == 1) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        historyListBox.removeAllViews()

        val q = historyQuery.lowercase()
        var lastBucket: String? = null
        var shownCount = 0

        if (historyMode == 0) {
            for (h in state.history) {
                if (q.isNotEmpty() && !h.title.lowercase().contains(q) && !h.url.lowercase().contains(q)) {
                    continue
                }
                val bucket = dateBucketLabel(h.time)
                if (bucket != lastBucket) {
                    lastBucket = bucket
                    historyListBox.addView(sectionHeaderView(bucket))
                }
                historyListBox.addView(recordRow(h.title, h.url, h.time, onDelete = null) {
                    addTabWithUrl(h.url, h.title)
                })
                shownCount++
            }
        } else {
            for (a in state.archive) {
                if (q.isNotEmpty() && !a.title.lowercase().contains(q) && !a.url.lowercase().contains(q)) {
                    continue
                }
                val bucket = dateBucketLabel(a.time)
                if (bucket != lastBucket) {
                    lastBucket = bucket
                    historyListBox.addView(sectionHeaderView(bucket))
                }
                historyListBox.addView(recordRow(
                    a.title, a.url, a.time,
                    onDelete = {
                        state.archive.remove(a)
                        saveState()
                        refreshHistoryPage()
                    }
                ) {
                    // Reopening consumes the archive entry: it lives as a tab again.
                    state.archive.remove(a)
                    saveState()
                    addTabWithUrl(a.url, a.title)
                })
                shownCount++
            }
        }

        if (shownCount == 0) {
            historyListBox.addView(TextView(this).apply {
                text = when {
                    q.isNotEmpty() -> "一致する項目がありません"
                    historyMode == 0 -> "履歴はまだありません"
                    else -> "アーカイブされたタブはありません"
                }
                textSize = 14f
                setTextColor(muted)
                gravity = Gravity.CENTER
                setPadding(0, dp(48), 0, dp(24))
            })
        }
    }

    private fun recordRow(
        title: String,
        url: String,
        time: Long,
        onDelete: (() -> Unit)?,
        onClick: () -> Unit
    ): View {
        val host = Uri.parse(url).host?.ifBlank { null } ?: url
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.argb(0x38, 0x36, 0x3C, 0x5F), 11)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
            setOnClickListener { onClick() }
        }
        row.addView(faviconDot(url))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(this).apply {
            text = title.ifBlank { host }
            textSize = 14.5f
            setTextColor(textMain)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = host
            textSize = 12f
            setTextColor(muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(texts)
        row.addView(TextView(this).apply {
            text = formatRecordTime(time)
            textSize = 11.5f
            setTextColor(muted)
            setPadding(dp(4), 0, if (onDelete != null) dp(4) else 0, 0)
        })
        if (onDelete != null) {
            row.addView(TextView(this).apply {
                text = "✕"
                textSize = 12f
                setTextColor(muted)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                setOnClickListener { onDelete() }
            })
        }
        return row
    }

    private fun formatRecordTime(millis: Long): String {
        if (millis <= 0L) return ""
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val sameDay = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) &&
            now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "M/d HH:mm"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.JAPAN).format(java.util.Date(millis))
    }

    // ---- Ad blocking (shallow) ----------------------------------------------
    // Representative ad / tracker hosts, matched by suffix. Deliberately a
    // small fixed list: no fetching, no updates, no user editing.
    private val blockedHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "googletagservices.com",
        "ads.yahoo.com", "advertising.com", "adnxs.com", "adsrvr.org",
        "amazon-adsystem.com", "taboola.com", "outbrain.com", "criteo.com",
        "criteo.net", "rubiconproject.com", "pubmatic.com", "openx.net",
        "casalemedia.com", "contextweb.com", "smartadserver.com", "adform.net",
        "bidswitch.net", "sharethrough.com", "triplelift.com", "indexww.com",
        "adsafeprotected.com", "doubleverify.com", "scorecardresearch.com",
        "quantserve.com", "quantcount.com", "moatads.com", "zedo.com",
        "adtech.com", "serving-sys.com", "sizmek.com", "flashtalking.com",
        "innovid.com", "spotxchange.com", "teads.tv", "yieldmo.com",
        "sharethis.com", "addthis.com", "mathtag.com", "bluekai.com",
        "demdex.net", "everesttech.net", "adsymptotic.com", "pippio.com",
        "liadm.com", "33across.com", "gumgum.com", "undertone.com",
        "facebook.net", "analytics.twitter.com", "ads.twitter.com",
        "bat.bing.com", "ads.linkedin.com", "advertising.yahoo.com"
    )

    private fun isBlockedHost(host: String): Boolean {
        val h = host.lowercase()
        return blockedHosts.any { h == it || h.endsWith(".$it") }
    }

    /** Algorithmic darkening only (API 33+); no CSS-filter inversion. */
    private fun applyDarkMode() {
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
    private fun animatePageFade() {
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
    private fun addTabWithUrl(url: String, title: String) {
        val tab = TabData(state.newId(), url, title)
        space.tabs += tab
        space.activeTabId = tab.id
        showTabWebView(tab, quietInitialLoad = false)
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        animatePageFade()
    }

    /** Close for real (the ✕ button and the menu): no record is kept. */
    private fun closeTab(tab: TabData) {
        removeTab(tab)
    }

    /** Archive (the left-swipe button): the tab closes, but a record
     *  is kept on the history page, from which it can be reopened. */
    private fun archiveTab(tab: TabData) {
        state.addArchive(tab.title.ifBlank { tab.url }, tab.url, System.currentTimeMillis())
        removeTab(tab)
    }

    private fun removeTab(tab: TabData) {
        val sp = space
        val idx = sp.tabs.indexOf(tab)
        if (idx < 0) return
        val wasActive = sp.activeTab()?.id == tab.id
        sp.tabs.removeAt(idx)
        destroyTabWebView(tab.id)
        when {
            sp.tabs.isEmpty() -> {
                val fresh = TabData(state.newId(), NEW_TAB_URL, NEW_TAB_TITLE)
                sp.tabs += fresh
                sp.activeTabId = fresh.id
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
    }

    private fun clearUnpinnedTabs() {
        val sp = space
        val active = sp.activeTab()
        sp.tabs.filter { !it.pinned && it !== active }.forEach { destroyTabWebView(it.id) }
        sp.tabs.retainAll { it.pinned || it === active }
        if (active != null) sp.activeTabId = active.id
        saveState()
        refreshSidebarDynamic()
    }

    private fun openInActiveTab(url: String) {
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

    private fun searchUrlFor(query: String): String =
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

    // ---- Arc-style Command Bar (New Tab page) ------------------------------
    private inner class SearchIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = resources.displayMetrics.density
            val cx = width / 2f - 1.5f * s
            val cy = height / 2f - 1.5f * s
            val r = minOf(width, height) * 0.27f
            canvas.drawCircle(cx, cy, r, paint)
            val off = r * 0.72f
            canvas.drawLine(cx + off, cy + off, cx + off + 4.8f * s, cy + off + 4.8f * s, paint)
        }
    }

    private inner class GlobeIconView(private val tint: Int) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) * 0.36f
            canvas.drawCircle(cx, cy, r, paint)
            canvas.drawOval(cx - r * 0.48f, cy - r, cx + r * 0.48f, cy + r, paint)
            canvas.drawLine(cx - r, cy, cx + r, cy, paint)
        }
    }

    private fun findCommandBarOriginTab(): Pair<SpaceData, TabData>? {
        val activeId = space.activeTab()?.id
        if (commandBarOriginSpaceId != -1L && commandBarOriginTabId != -1L) {
            val sp = state.spaces.firstOrNull { it.id == commandBarOriginSpaceId }
            val tb = sp?.tabs?.firstOrNull {
                it.id == commandBarOriginTabId && it.id != activeId && !isNewTabUrl(it.url)
            }
            if (sp != null && tb != null) return sp to tb
        }
        // Fallback: most recently active non-new-tab in current space, then any space.
        val sameSpaceTab = space.tabs
            .filter { it.id != activeId && it.url.isNotBlank() && !isNewTabUrl(it.url) }
            .maxByOrNull { it.lastActiveTime }
        if (sameSpaceTab != null) return space to sameSpaceTab
        for (sp in state.spaces) {
            val tb = sp.tabs
                .filter { it.id != activeId && it.url.isNotBlank() && !isNewTabUrl(it.url) }
                .maxByOrNull { it.lastActiveTime }
            if (tb != null) return sp to tb
        }
        return null
    }

    private fun prepareOriginWebViewUnderCommandBar(originTab: TabData) {
        val wv = webViewPool[originTab.id] ?: return
        if (::webView.isInitialized && webView !== wv) {
            webView.visibility = View.GONE
            webView.onPause()
        }
        webView = wv
        wv.animate().cancel()
        wv.visibility = View.VISIBLE
        wv.onResume()
        wv.translationX = -pageWidth().toFloat()
        wv.alpha = 1f
    }

    private fun commitDismissCommandBarToOrigin(originSpace: SpaceData, originTab: TabData) {
        pageAnimBusy = true
        val w = pageWidth().toFloat()
        hideKeyboard()
        webViewPool[originTab.id]?.animate()?.translationX(0f)?.setDuration(160)?.start()
        commandBarOverlay.animate().translationX(w).setDuration(160)
            .withEndAction {
                val emptyNewTab = space.activeTab()?.takeIf { isNewTabUrl(it.url) && it.id != originTab.id }
                val currentSpace = space
                if (emptyNewTab != null) {
                    currentSpace.tabs.remove(emptyNewTab)
                    destroyTabWebView(emptyNewTab.id)
                    if (swipeGuardId == emptyNewTab.id) {
                        swipeGuardId = -1L
                        swipeGuardUrl = null
                    }
                }
                state.currentSpaceId = originSpace.id
                originSpace.activeTabId = originTab.id
                commandBarOriginSpaceId = -1L
                commandBarOriginTabId = -1L
                hideCommandBar()
                showTabWebView(originTab, quietInitialLoad = true)
                saveState()
                refreshSidebarDynamic()
                pageAnimBusy = false
            }
            .start()
    }

    private fun cancelDismissCommandBarToOrigin(originTab: TabData?) {
        pageAnimBusy = true
        val w = pageWidth().toFloat()
        val originWv = originTab?.let { webViewPool[it.id] }
        originWv?.animate()?.translationX(-w)?.setDuration(160)?.start()
        commandBarOverlay.animate().translationX(0f).setDuration(160)
            .withEndAction {
                originWv?.let {
                    it.translationX = 0f
                    it.visibility = View.GONE
                    it.onPause()
                }
                pageAnimBusy = false
            }
            .start()
    }

    private fun buildCommandBarOverlay(): FrameLayout {
        // On the command bar (search screen), swiping left-to-right anywhere
        // returns to the previous tab instead of opening the sidebar.
        // If there is no previous tab to return to, it falls back to opening the sidebar.
        val overlay = object : FrameLayout(this) {
            private var downX = 0f
            private var downY = 0f
            private var gestureMode = CommandBarGestureMode.UNDECIDED
            private var originTarget: Pair<SpaceData, TabData>? = null
            private var sidebarFired = false

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (sidebarOpen || pageAnimBusy || newPagePreview != null || activeSheetOverlay != null) {
                    return super.dispatchTouchEvent(ev)
                }
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX
                        downY = ev.rawY
                        gestureMode = CommandBarGestureMode.UNDECIDED
                        originTarget = findCommandBarOriginTab()
                        sidebarFired = false
                        return super.dispatchTouchEvent(ev)
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (gestureMode == CommandBarGestureMode.DISMISS_DRAG) {
                            cancelDismissCommandBarToOrigin(originTarget?.second)
                            gestureMode = CommandBarGestureMode.IGNORED
                            originTarget = null
                            return true
                        }
                        gestureMode = CommandBarGestureMode.IGNORED
                        return super.dispatchTouchEvent(ev)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        when (gestureMode) {
                            CommandBarGestureMode.UNDECIDED -> {
                                if (dx > dpF(GestureThresholds.COMMAND_BAR_SWIPE_SLOP_DP) &&
                                    dx > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                                ) {
                                    val target = originTarget
                                    if (target != null) {
                                        gestureMode = CommandBarGestureMode.DISMISS_DRAG
                                        hideKeyboard()
                                        prepareOriginWebViewUnderCommandBar(target.second)
                                        val cancel = MotionEvent.obtain(ev)
                                        cancel.action = MotionEvent.ACTION_CANCEL
                                        super.dispatchTouchEvent(cancel)
                                        cancel.recycle()
                                        val w = pageWidth().toFloat()
                                        val m = dx.coerceIn(0f, w)
                                        translationX = m
                                        webViewPool[target.second.id]?.translationX = m - w
                                        return true
                                    } else {
                                        gestureMode = CommandBarGestureMode.SIDEBAR_FALLBACK
                                    }
                                } else if (dx < -dpF(GestureThresholds.COMMAND_BAR_SWIPE_SLOP_DP) &&
                                    abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                                ) {
                                    // Swallow left swipes on the command bar so lifting
                                    // the finger never clicks a suggestion row underneath
                                    // (nor stacks another empty new tab).
                                    gestureMode = CommandBarGestureMode.SWALLOW_LEFT_SWIPE
                                    val cancel = MotionEvent.obtain(ev)
                                    cancel.action = MotionEvent.ACTION_CANCEL
                                    super.dispatchTouchEvent(cancel)
                                    cancel.recycle()
                                    return true
                                } else if (abs(dy) > dpF(GestureThresholds.SWIPE_SLOP_DP)) {
                                    gestureMode = CommandBarGestureMode.IGNORED
                                }
                            }
                            CommandBarGestureMode.DISMISS_DRAG -> {
                                val w = pageWidth().toFloat()
                                val m = dx.coerceIn(0f, w)
                                translationX = m
                                originTarget?.second?.id?.let { webViewPool[it]?.translationX = m - w }
                                return true
                            }
                            CommandBarGestureMode.SIDEBAR_FALLBACK -> {
                                if (!sidebarFired &&
                                    dx > dpF(GestureThresholds.COMMAND_BAR_SIDEBAR_TRIGGER_DP) &&
                                    dx > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_STRICT
                                ) {
                                    sidebarFired = true
                                    hideKeyboard()
                                    openSidebar()
                                    return true
                                }
                            }
                            CommandBarGestureMode.SWALLOW_LEFT_SWIPE -> return true
                            CommandBarGestureMode.IGNORED -> Unit
                        }
                        return super.dispatchTouchEvent(ev)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (gestureMode == CommandBarGestureMode.SWALLOW_LEFT_SWIPE) {
                            gestureMode = CommandBarGestureMode.UNDECIDED
                            originTarget = null
                            return true
                        }
                        if (gestureMode == CommandBarGestureMode.DISMISS_DRAG) {
                            val dx = ev.rawX - downX
                            val target = originTarget
                            val threshold = minOf(pageWidth() * 0.30f, dpF(200))
                            gestureMode = CommandBarGestureMode.UNDECIDED
                            originTarget = null
                            if (target != null && ev.actionMasked == MotionEvent.ACTION_UP && dx >= threshold) {
                                commitDismissCommandBarToOrigin(target.first, target.second)
                            } else {
                                cancelDismissCommandBarToOrigin(target?.second)
                            }
                            return true
                        }
                        gestureMode = CommandBarGestureMode.UNDECIDED
                        originTarget = null
                        return super.dispatchTouchEvent(ev)
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setPadding(dp(16), dp(20) + lastTopInset, dp(16), maxOf(lastBottomInset, lastImeInset) + dp(16))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dpF(18)
            clipToOutline = true
        }
        commandBarCard = card

        // Top input row (transparent inside the darker command bar card)
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(12))
        }
        commandBarInputRow = inputRow
        inputRow.addView(SearchIconView(accent), LinearLayout.LayoutParams(dp(22), dp(22)).apply {
            rightMargin = dp(12)
        })
        val input = EditText(this).apply {
            hint = "Search or enter URL..."
            textSize = 17f
            setTextColor(textMain)
            setHintTextColor(muted)
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(0, dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, actionId, ev ->
                val go = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                if (go) {
                    val first = commandBarResults.firstOrNull()
                    if (first != null) {
                        executeCommandResult(first)
                    } else {
                        val raw = text.toString().trim()
                        if (raw.isNotEmpty()) {
                            val target = if (CommandSearch.looksLikeUrl(raw)) {
                                CommandSearch.normalizeUrl(raw)
                            } else {
                                searchUrlFor(raw)
                            }
                            hideKeyboard()
                            openInActiveTab(target)
                        }
                    }
                    true
                } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val text = s?.toString() ?: ""
                    commandBarClearBtn.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                    scheduleCommandBarSuggestions(text)
                    refreshCommandBarResults()
                }
            })
        }
        commandBarInput = input
        inputRow.addView(input)

        val clearBtn = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(muted)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { input.setText("") }
        }
        commandBarClearBtn = clearBtn
        inputRow.addView(clearBtn)
        card.addView(inputRow, LinearLayout.LayoutParams(-1, -2))

        // Subtle divider between input and results
        card.addView(View(this).apply {
            setBackgroundColor(Color.argb(65, 0xA3, 0xA8, 0xC2))
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        })

        // Scrollable suggestion list
        val resultsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        commandBarResultsBox = resultsBox

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(resultsBox, FrameLayout.LayoutParams(-1, -2))
        }
        commandBarScroll = scroll
        card.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // Footer hint (space pill + subtle sidebar tip)
        val cardMaxW = dp(560)
        val screenW = resources.displayMetrics.widthPixels
        val lpW = if (screenW - dp(32) > cardMaxW) cardMaxW else -1
        overlay.addView(card, FrameLayout.LayoutParams(lpW, -2).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(28)
        })

        return overlay
    }

    private fun applyCommandBarTheme() {
        if (!::commandBarOverlay.isInitialized) return
        val topBg = blendColors(sbBg, space.color, 0.16f)
        val botBg = blendColors(sbBg2, space.color, 0.08f)
        commandBarOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topBg, botBg)
        )
        val cardColor = blendColors(Color.rgb(0x11, 0x13, 0x24), space.color, 0.04f)
        val borderColor = blendColors(Color.rgb(0x34, 0x39, 0x5E), space.color, 0.18f)
        commandBarCard.background = rounded(cardColor, 20, borderColor, strokeDp = 1)
        if (::commandBarInputRow.isInitialized) {
            commandBarInputRow.background = null
        }
    }

    private fun showCommandBar(autoFocus: Boolean) {
        if (!::commandBarOverlay.isInitialized) return
        applyCommandBarTheme()
        commandBarVisible = true
        commandBarOverlay.visibility = View.VISIBLE
        commandBarOverlay.alpha = 1f
        if (autoFocus) {
            commandBarSuggestions = emptyList()
            commandBarInput.setText("")
            commandBarClearBtn.visibility = View.GONE
            refreshCommandBarResults()
            showKeyboard(commandBarInput)
        } else {
            refreshCommandBarResults()
        }
    }

    private fun hideCommandBar() {
        if (!::commandBarOverlay.isInitialized || !commandBarVisible) return
        commandBarVisible = false
        commandBarSuggestSeq++
        commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
        commandBarOverlay.translationX = 0f
        commandBarOverlay.visibility = View.GONE
        hideKeyboard()
    }

    private fun scheduleCommandBarSuggestions(raw: String) {
        val seq = ++commandBarSuggestSeq
        commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
        val q = raw.trim()
        if (q.isEmpty() || CommandSearch.looksLikeUrl(q)) {
            commandBarSuggestions = emptyList()
            return
        }
        val engineId = state.searchEngine
        val r = Runnable {
            commandBarSuggestExecutor.execute {
                val list = CommandSearch.fetchSuggestions(q, engineId, maxCount = 5)
                runOnUiThread {
                    if (seq == commandBarSuggestSeq && commandBarVisible) {
                        commandBarSuggestions = list
                        refreshCommandBarResults()
                    }
                }
            }
        }
        commandBarSuggestRunnable = r
        commandBarSuggestHandler.postDelayed(r, 150L)
    }

    private fun refreshCommandBarResults(excludeActiveTab: Boolean = true) {
        if (!::commandBarResultsBox.isInitialized) return
        val query = commandBarInput.text?.toString() ?: ""
        val activeId = if (excludeActiveTab) space.activeTab()?.id else null
        val items = CommandSearch.query(
            state,
            query,
            excludeTabId = activeId,
            suggestions = if (query.isBlank()) emptyList() else commandBarSuggestions,
            limit = 14
        )
        commandBarResults = items
        commandBarResultsBox.removeAllViews()
        commandBarScroll.scrollTo(0, 0)

        if (items.isEmpty()) {
            commandBarResultsBox.addView(TextView(this).apply {
                text = "候補がありません"
                textSize = 14f
                setTextColor(muted)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(22), dp(12), dp(22))
            })
            return
        }

        val highlightFirst = query.isNotBlank()
        var lastSpaceSectionId: Long? = null
        var historyHeaderShown = false
        for ((index, item) in items.withIndex()) {
            if (query.isBlank()) {
                when (item.kind) {
                    CommandItemKind.TAB, CommandItemKind.PINNED -> {
                        if (item.spaceId != lastSpaceSectionId) {
                            lastSpaceSectionId = item.spaceId
                            val header = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(12), if (index == 0) dp(4) else dp(12), dp(12), dp(4))
                            }
                            header.addView(View(this).apply {
                                background = rounded(item.spaceColor ?: accent, 4)
                                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                                    rightMargin = dp(7)
                                }
                            })
                            header.addView(TextView(this).apply {
                                text = item.spaceName ?: "スペース"
                                textSize = 11.5f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(muted)
                            })
                            commandBarResultsBox.addView(header)
                        }
                    }
                    CommandItemKind.HISTORY -> {
                        if (!historyHeaderShown) {
                            historyHeaderShown = true
                            commandBarResultsBox.addView(TextView(this).apply {
                                text = "履歴"
                                textSize = 11.5f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(muted)
                                setPadding(dp(12), if (index == 0) dp(4) else dp(12), dp(12), dp(4))
                            })
                        }
                    }
                    else -> Unit
                }
            }
            commandBarResultsBox.addView(commandBarRow(item, isHighlighted = highlightFirst && index == 0))
        }
    }

    private fun commandBarRow(item: CommandResult, isHighlighted: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = if (isHighlighted) {
                rounded(blendColors(tileSel, space.color, 0.18f), 13)
            } else {
                rounded(Color.TRANSPARENT, 13)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(2)
            }
            setOnClickListener { executeCommandResult(item) }
        }

        val iconView: View = when (item.kind) {
            CommandItemKind.SEARCH, CommandItemKind.SUGGESTION -> FrameLayout(this).apply {
                background = rounded(
                    if (item.kind == CommandItemKind.SEARCH) blendColors(tile, accent, 0.25f)
                    else Color.argb(45, 0xA3, 0xA8, 0xC2),
                    8
                )
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                addView(
                    SearchIconView(if (item.kind == CommandItemKind.SEARCH) textMain else muted),
                    FrameLayout.LayoutParams(dp(16), dp(16)).apply { gravity = Gravity.CENTER }
                )
            }
            CommandItemKind.URL -> FrameLayout(this).apply {
                background = rounded(blendColors(tile, accent, 0.25f), 8)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                addView(GlobeIconView(textMain), FrameLayout.LayoutParams(dp(18), dp(18)).apply {
                    gravity = Gravity.CENTER
                })
            }
            else -> FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                addView(faviconDot(item.url, sizeDp = 24), FrameLayout.LayoutParams(dp(24), dp(24)).apply {
                    gravity = Gravity.CENTER
                })
            }
        }
        row.addView(iconView)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = item.title
            textSize = 15f
            typeface = if (isHighlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(textMain)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (item.subtitle.isNotBlank()) {
            textCol.addView(TextView(this).apply {
                text = item.subtitle
                textSize = 12f
                setTextColor(muted)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        row.addView(textCol)

        val badgeText: String
        val badgeColor: Int
        when (item.kind) {
            CommandItemKind.TAB -> {
                badgeText = if (item.isCurrentSpace) "Tab" else (item.spaceName ?: "別スペース")
                badgeColor = item.spaceColor ?: accent
            }
            CommandItemKind.PINNED -> {
                badgeText = if (item.isCurrentSpace) "Stock" else (item.spaceName ?: "Stock")
                badgeColor = Color.rgb(0x2E, 0xC4, 0xB6)
            }
            CommandItemKind.FAVORITE -> {
                badgeText = "お気に入り"
                badgeColor = favGold
            }
            CommandItemKind.HISTORY -> {
                badgeText = "履歴"
                badgeColor = muted
            }
            CommandItemKind.ARCHIVE -> {
                badgeText = "アーカイブ"
                badgeColor = archiveRed
            }
            CommandItemKind.SEARCH -> {
                badgeText = CommandSearch.searchEngineLabel(state.searchEngine)
                badgeColor = accent
            }
            CommandItemKind.SUGGESTION -> {
                badgeText = "候補"
                badgeColor = muted
            }
            CommandItemKind.URL -> {
                badgeText = "開く"
                badgeColor = accent
            }
        }
        val isMutedBadge = item.kind == CommandItemKind.HISTORY || item.kind == CommandItemKind.SUGGESTION
        val badge = TextView(this).apply {
            text = badgeText
            textSize = 11f
            setTextColor(if (isMutedBadge) muted else Color.WHITE)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = rounded(
                if (isMutedBadge) {
                    Color.argb(65, 0xA3, 0xA8, 0xC2)
                } else {
                    blendColors(Color.rgb(0x1E, 0x22, 0x43), badgeColor, 0.45f)
                },
                8
            )
            maxLines = 1
        }
        row.addView(badge)

        return row
    }

    private fun executeCommandResult(item: CommandResult) {
        hideKeyboard()
        when (item.kind) {
            CommandItemKind.TAB, CommandItemKind.PINNED -> {
                val targetSpace = state.spaces.firstOrNull { it.id == item.spaceId }
                val targetTab = targetSpace?.tabs?.firstOrNull { it.id == item.tabId }
                if (targetSpace != null && targetTab != null) {
                    val emptyNewTab = space.activeTab()?.takeIf { isNewTabUrl(it.url) && it.id != targetTab.id }
                    val originSpace = space
                    if (emptyNewTab != null) {
                        originSpace.tabs.remove(emptyNewTab)
                        destroyTabWebView(emptyNewTab.id)
                    }
                    state.currentSpaceId = targetSpace.id
                    targetSpace.activeTabId = targetTab.id
                    if (swipeGuardId == emptyNewTab?.id) {
                        swipeGuardId = -1L
                        swipeGuardUrl = null
                    }
                    showTabWebView(targetTab, quietInitialLoad = true)
                    saveState()
                    refreshSidebarDynamic()
                    closeSidebar()
                    animatePageFade()
                } else {
                    openInActiveTab(item.url)
                }
            }
            CommandItemKind.URL,
            CommandItemKind.SEARCH,
            CommandItemKind.SUGGESTION,
            CommandItemKind.FAVORITE,
            CommandItemKind.HISTORY,
            CommandItemKind.ARCHIVE -> {
                openInActiveTab(item.url)
            }
        }
    }

    companion object {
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
