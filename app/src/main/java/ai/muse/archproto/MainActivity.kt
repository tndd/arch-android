package ai.muse.archproto

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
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
import android.widget.Switch
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.abs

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
    private lateinit var webView: WebView
    private lateinit var scrim: View
    private lateinit var sidebar: LinearLayout
    private lateinit var addressEdit: EditText
    private lateinit var favBox: LinearLayout
    private lateinit var spaceHeaderBox: LinearLayout
    private lateinit var pinnedBox: LinearLayout
    private lateinit var tabRecycler: RecyclerView
    private lateinit var tabAdapter: TabListAdapter
    private lateinit var adSwitch: Switch
    private lateinit var darkSwitch: Switch
    private lateinit var fab: TextView
    private lateinit var settingsPage: LinearLayout
    private lateinit var historyPage: LinearLayout
    private lateinit var historyListBox: LinearLayout
    private lateinit var histTabHistory: TextView
    private lateinit var histTabArchive: TextView
    private var historyMode = 0 // 0 = history, 1 = archive
    private lateinit var tabScrollWrap: FrameLayout
    private var openSwipeView: View? = null

    // Row / folder-header view registries for drag & drop hit-testing,
    // refreshed as the sidebar lists are rebuilt.
    private val tabRowWraps = mutableMapOf<Long, View>()
    private val folderHeaderViews = mutableMapOf<Long, View>()
    private var sidebarWidth = 0
    private var sidebarOpen = false
    private var uiReady = false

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

        root = FrameLayout(this)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webViewClient = object : WebViewClient() {
                // Shallow ad blocking: subresource requests to a small
                // built-in list of ad/tracker hosts get an empty response.
                // No list updates, no user editing; a settings toggle only.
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
                    space.activeTab()?.let { t ->
                        // Navigating a swipe-created tab somewhere real
                        // lifts its anti-repeat guard (see swipeGuardId).
                        if (t.id == swipeGuardId && url != swipeGuardUrl) {
                            swipeGuardId = -1L
                            swipeGuardUrl = null
                        }
                        t.url = url
                        if (!view.title.isNullOrBlank()) t.title = view.title!!
                    }
                    // Record the visit (onPageFinished is main-frame by
                    // definition). Loads the app itself caused by tab /
                    // space switching are not visits; they raise the
                    // suppress flag instead (see loadUrlQuietly).
                    if (suppressNextHistory) {
                        suppressNextHistory = false
                    } else {
                        val hTitle = view.title?.takeIf { it.isNotBlank() }
                            ?: (Uri.parse(url).host ?: url)
                        state.addHistory(hTitle, url, System.currentTimeMillis())
                    }
                    saveState()
                    refreshSidebarDynamic()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView, title: String?) {
                    if (!title.isNullOrBlank()) {
                        space.activeTab()?.let { t ->
                            t.title = title
                            // Keep the newest history entry's title in
                            // step when it belongs to this page (the
                            // title often arrives after the finish).
                            state.history.firstOrNull()?.let { h ->
                                if (h.url == t.url) h.title = title
                            }
                        }
                        saveState()
                        // A title arriving mid-drag must not rebuild
                        // the sidebar under the finger (v11): the
                        // rebuild detaches the very views the drag is
                        // holding. The drop path rebuilds once the
                        // drag has ended.
                        if (!dragInProgress) {
                            rebuildPinned()
                            rebuildTabList()
                        }
                    }
                }
            }
        }
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        installPageGestures()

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

        // Fallback summon button (bottom start). The "new tab" pill used
        // to float here at bottom end; since v5 it floats inside the
        // sidebar instead (see buildSidebar).
        val summon = TextView(this).apply {
            text = "☰"
            textSize = 18f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            background = rounded(sbBg, 22)
            alpha = 0.92f
            setOnClickListener { openSidebar() }
        }
        root.addView(summon, FrameLayout.LayoutParams(dp(48), dp(48)).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            leftMargin = dp(14)
            bottomMargin = dp(18)
        })

        setContentView(root)
        uiReady = true
        applyDarkMode()
        space.activeTab()?.let { loadUrlQuietly(it.url) }
        refreshSidebarDynamic()
    }

    override fun onPause() {
        super.onPause()
        if (::state.isInitialized) saveState()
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

    private fun installPageGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var mode = 0 // 0 undecided, 1 rightward, 2 tracking new page, 3 dead
        var fired = false
        webView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    mode = if (pageAnimBusy) 3 else 0
                    fired = false
                }
                // A second finger means pinch zoom (or another
                // multi-touch page gesture), not a swipe: abort any
                // tracking and stay dead until every finger lifts and
                // a fresh ACTION_DOWN arrives.
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (mode == 2) abortNewPageDrag()
                    mode = 3
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode != 3 && !sidebarOpen) {
                        val dx = ev.rawX - downRawX
                        val dy = ev.rawY - downRawY
                        if (mode == 0) {
                            if (abs(dx) > dpF(10) && abs(dx) > abs(dy) * 1.5f) {
                                when {
                                    dx > 0 -> mode = 1
                                    // The swipe-created tab itself does
                                    // not chain-spawn further tabs.
                                    space.activeTab()?.id == swipeGuardId -> mode = 3
                                    else -> {
                                        mode = 2
                                        beginNewPageDrag()
                                    }
                                }
                            } else if (abs(dy) > dpF(10)) {
                                mode = 3 // vertical: the page's own scroll
                            }
                        }
                        when (mode) {
                            1 -> if (!fired && dx > dpF(80)) {
                                fired = true
                                openSidebar()
                            }
                            2 -> applyNewPageDrag(dx)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (mode == 2) finishNewPageDrag(ev.rawX - downRawX)
                    mode = 0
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
        val preview = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sbBg, sbBg2)
            )
            // Never take touches: the stream belongs to the WebView
            // underneath, whose listener is driving this drag.
            isClickable = false
            addView(TextView(this@MainActivity).apply {
                text = "example.com"
                textSize = 16f
                setTextColor(muted)
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        }
        newPagePreview = preview
        // Directly above the WebView, below scrim / sidebar / pages.
        root.addView(preview, 1, FrameLayout.LayoutParams(-1, -1))
        preview.translationX = pageWidth().toFloat()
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
                // Swap under the fully-covering preview: create the tab
                // for real only now, point the WebView at it, reset the
                // transforms, then drop the preview.
                val tab = TabData(state.newId(), "https://example.com/", "Example Domain")
                space.tabs += tab
                space.activeTabId = tab.id
                swipeGuardId = tab.id
                swipeGuardUrl = tab.url
                webView.translationX = 0f
                webView.alpha = 1f
                webView.loadUrl(tab.url)
                saveState()
                refreshSidebarDynamic()
                root.removeView(preview)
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
                root.removeView(preview)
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
        root.removeView(preview)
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
        imm?.hideSoftInputFromWindow(webView.windowToken, 0)
        if (::addressEdit.isInitialized) addressEdit.clearFocus()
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
            isHistoryPageShown() -> hideHistoryPage()
            isSettingsPageShown() -> hideSettingsPage()
            sidebarOpen -> closeSidebar()
            webView.canGoBack() -> goBackAnimated()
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
            // Leftward swipe on the sidebar itself closes it. The listener
            // must consume the touch (return true): it only runs when no
            // child took the DOWN (background, padding, gaps between
            // tiles), and returning false there both lets the tap fall
            // through to the scrim underneath — tapping the sidebar's own
            // background closed it — and means the UP of a swipe-close
            // gesture is never delivered here at all.
            var dX = 0f; var dY = 0f
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dX = ev.x; dY = ev.y }
                    MotionEvent.ACTION_UP -> {
                        val dx = ev.x - dX; val dy = ev.y - dY
                        if (dx < -dpF(60) && abs(dx) > abs(dy) * 1.5f) closeSidebar()
                    }
                }
                true
            }
        }

        // Nav row: back / forward / reload / sidebar-close
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(12))
        }
        nav.addView(navButton("‹") { goBackAnimated() })
        nav.addView(navButton("›") { goForwardAnimated() })
        nav.addView(navButton("⟳") { webView.reload() })
        nav.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        nav.addView(navButton("✕") { closeSidebar() })
        bar.addView(nav)

        // Address pill. The Site Control Center button (a slider icon —
        // three lines with knobs, the mark the Mac version uses) is
        // built into the pill's right end: part of the pill itself, not
        // a separate button floating beside it (v6). The pill's rounded
        // background lives on this container; the EditText inside is
        // transparent. The button opens the settings page.
        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(tile, 13)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }
        addressEdit = EditText(this).apply {
            textSize = 15f
            setTextColor(textMain)
            setHintTextColor(muted)
            hint = "URL or host"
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
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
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

        // Space header (rebuilt from state)
        spaceHeaderBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(spaceHeaderBox)

        // Pinned rows (rebuilt from state)
        pinnedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bar.addView(pinnedBox)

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
        bar.addView(divider)

        // Tab list (v10: a RecyclerView, so a dragged row gets the
        // framework's make-room animation and edge auto-scroll via
        // ItemTouchHelper). The list area is wrapped in a FrameLayout
        // so the "new tab" pill can float over its bottom end: it
        // stays fixed while the list scrolls and overlaps the last
        // visible row. (v5: the pill moved here from the page's bottom
        // end, at the user's request.) Clipping is off up the chain so
        // a dragged row can be drawn over the favorites grid above —
        // dropping it there registers the favorite.
        bar.clipChildren = false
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
        tabTouchHelper.attachToRecyclerView(tabRecycler)
        fab = TextView(this).apply {
            text = "＋ 新しいタブ"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(accent, 26)
            elevation = dpF(6)
            setPadding(dp(20), dp(13), dp(20), dp(13))
            setOnClickListener { addTab() }
        }
        tabScrollWrap.addView(fab, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(2)
            bottomMargin = dp(10)
        })
        bar.addView(tabScrollWrap)
        // No usage-hint text under the list (v8): screens carry no
        // maker-voice explanations, per the user's standing rule.
        return bar
    }

    private fun settingRow(label: String, switch: Switch, onChange: (Boolean) -> Unit): View {
        switch.setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(switch)
        return row
    }

    /**
     * The Site Control Center icon: three horizontal slider lines, each
     * with a knob on it (SF Symbols `slider.horizontal.3`, Material
     * "tune") — the mark the Mac version puts inside the right end of
     * its address pill. Drawn as vectors on a Canvas. Not a gear.
     * The knobs are filled with the pill's own color so the line
     * appears to pass behind each knob, as in the real symbol.
     */
    private inner class SliderIconView : View(this) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * resources.displayMetrics.density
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
            // Glyph at roughly two-thirds of the v6 size (v8: inside
            // the pill it read as too large against the URL text).
            val x0 = w * 0.24f
            val x1 = w * 0.76f
            val ys = floatArrayOf(h * 0.33f, h * 0.50f, h * 0.67f)
            val knobXs = floatArrayOf(w * 0.60f, w * 0.40f, w * 0.53f)
            val r = 2.9f * resources.displayMetrics.density
            for (i in ys.indices) {
                canvas.drawLine(x0, ys[i], x1, ys[i], linePaint)
                canvas.drawCircle(knobXs[i], ys[i], r, knobFill)
                canvas.drawCircle(knobXs[i], ys[i], r, linePaint)
            }
        }
    }

    // ---- Settings page --------------------------------------------------------
    // "Special" settings live on their own full-screen page (v6),
    // opened from the slider button built into the address pill —
    // the Site Control Center, as the Mac version calls the same
    // button ("Site Control Center (Ad Blocker, Dark Mode &
    // Passwords)"). It is a page of its own, not part of the sidebar.
    // For now it holds exactly two toggles: ad blocking and dark mode.
    private fun buildSettingsPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sbBg, sbBg2)
            )
            setPadding(dp(16), dp(16), dp(16), dp(12))
            elevation = dpF(12)
            visibility = View.GONE
            // Consume every touch the page's own controls do not take.
            // Without this, taps on the page's empty area fall through
            // to the sidebar underneath (tab rows, favorite tiles, the
            // new-tab pill, the address field) or to the scrim on the
            // right — tapping empty space in Settings opened whatever
            // lay beneath it instead of doing nothing.
            setOnTouchListener { _, _ -> true }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(16))
        }
        header.addView(navButton("‹") { hideSettingsPage() })
        header.addView(TextView(this).apply {
            text = "Site Control Center"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            setPadding(dp(6), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        page.addView(header)
        adSwitch = Switch(this)
        page.addView(settingRow("広告ブロック", adSwitch) { on ->
            state.adBlock = on
            saveState()
            webView.reload()
        })
        darkSwitch = Switch(this)
        page.addView(settingRow("ダークモード", darkSwitch) { on ->
            state.darkMode = on
            saveState()
            applyDarkMode()
            webView.reload()
        })
        return page
    }

    private fun showSettingsPage() {
        syncSettingsSwitches()
        settingsPage.visibility = View.VISIBLE
        hideKeyboard()
    }

    private fun hideSettingsPage() {
        if (::settingsPage.isInitialized) settingsPage.visibility = View.GONE
    }

    private fun isSettingsPageShown(): Boolean =
        ::settingsPage.isInitialized && settingsPage.visibility == View.VISIBLE

    /** Reflect persisted settings into the switches without firing listeners. */
    private fun syncSettingsSwitches() {
        if (!::adSwitch.isInitialized) return
        adSwitch.setOnCheckedChangeListener(null)
        darkSwitch.setOnCheckedChangeListener(null)
        adSwitch.isChecked = state.adBlock
        darkSwitch.isChecked = state.darkMode
        adSwitch.setOnCheckedChangeListener { _, on ->
            state.adBlock = on; saveState(); webView.reload()
        }
        darkSwitch.setOnCheckedChangeListener { _, on ->
            state.darkMode = on; saveState(); applyDarkMode(); webView.reload()
        }
    }

    // ---- Favorites ---------------------------------------------------------
    private fun rebuildFavorites() {
        if (!uiReady) return
        favBox.removeAllViews()
        val favs = space.favorites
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
            background = if (sel) rounded(tileSel, 15, accent, 2) else rounded(tile, 15)
            val inner = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            }
            inner.addView(favoriteGlyph(fav))
            inner.addView(TextView(this@MainActivity).apply {
                text = fav.name.ifBlank { host.removePrefix("www.") }
                textSize = 10.5f
                setTextColor(muted)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(6), dp(3), dp(6), 0)
            })
            addView(inner)
            setOnClickListener { openInActiveTab(fav.url) }
            // installFavDrag arms the drag from the framework
            // long-press listener (v11) and turns the press into a
            // drag (or the remove menu, on a stationary release).
        }
        installFavDrag(tileView, fav)
        return tileView
    }

    /** Brand glyphs for the seeded favorites, a letter disc for anything else. */
    private fun favoriteGlyph(fav: FavoriteData): View {
        val host = (Uri.parse(fav.url).host ?: "").removePrefix("www.")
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
            else -> faviconDot(fav.url)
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
        AlertDialog.Builder(this)
            .setTitle(fav.name)
            .setItems(arrayOf("お気に入りから外す")) { _, _ ->
                space.favorites.remove(fav)
                saveState()
                rebuildFavorites()
            }
            .show()
    }

    // ---- Space header -------------------------------------------------------
    private fun rebuildSpaceHeader() {
        if (!uiReady) return
        spaceHeaderBox.removeAllViews()
        spaceHeaderBox.setOnClickListener { showSpaceChooser() }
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
            setPadding(dp(9), dp(2), dp(2), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        spaceHeaderBox.addView(TextView(this).apply {
            text = "⌄"
            textSize = 16f
            setTextColor(muted)
            setPadding(dp(4), 0, dp(6), dp(8))
        })
    }

    private fun showSpaceChooser() {
        val names = state.spaces.map {
            if (it.id == state.currentSpaceId) "● ${it.name}" else "○ ${it.name}"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("スペース")
            .setItems(names.toTypedArray()) { _, which ->
                switchSpace(state.spaces[which])
            }
            .setPositiveButton("追加") { _, _ -> promptNewSpace() }
        if (state.spaces.size > 1) {
            builder.setNegativeButton("削除") { _, _ -> promptDeleteSpace() }
        }
        builder.show()
    }

    private fun switchSpace(target: SpaceData) {
        if (target.id == state.currentSpaceId) return
        state.currentSpaceId = target.id
        target.activeTab()?.let { loadUrlQuietly(it.url) }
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
        val input = EditText(this).apply {
            hint = "スペース名"
            isSingleLine = true
            setTextColor(textMain)
            setHintTextColor(muted)
        }
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        val dots = mutableListOf<TextView>()
        spaceColorChoices.forEachIndexed { idx, color ->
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
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
            addView(colorRow)
        }
        AlertDialog.Builder(this)
            .setTitle("スペースを追加")
            .setView(body)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                    .ifEmpty { "Space ${state.spaces.size + 1}" }
                val fresh = SpaceData(state.newId(), name, chosenColor)
                val tab = TabData(state.newId(), "https://example.com/", "Example Domain")
                fresh.tabs += tab
                fresh.activeTabId = tab.id
                state.spaces += fresh
                switchSpace(fresh)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun promptDeleteSpace() {
        val deletable = state.spaces.filter { it.id != state.currentSpaceId }
        if (deletable.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("スペースを削除")
            .setItems(deletable.map { it.name }.toTypedArray()) { _, which ->
                state.spaces.remove(deletable[which])
                saveState()
                refreshSidebarDynamic()
            }
            .show()
    }

    // ---- Tab rows -------------------------------------------------------------
    private fun faviconDot(url: String): TextView {
        val host = Uri.parse(url).host ?: "?"
        val hue = (host.hashCode() and 0xFFFFFF) % 360
        val bg = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.55f))
        return TextView(this).apply {
            text = host.firstOrNull()?.uppercase() ?: "?"
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(bg, 12)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        }
    }

    // Flat mid-gradient tone for a swipe row's face. The sidebar behind
    // is a subtle vertical gradient; an opaque flat face is what keeps
    // the action buttons underneath hidden while the row is closed.
    private val rowFace = Color.rgb(0x1E, 0x22, 0x43)
    private val archiveSlate = Color.rgb(0x51, 0x5B, 0x7A)
    private val favGold = Color.rgb(0xC7, 0x93, 0x2E)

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
    private val tabRowH: Int get() = dp(50)

    /**
     * A tab row with swipe actions (v5; left side changed in v8):
     * - swipe right: the row slides aside and two buttons are revealed
     *   underneath (pin toggle, favorite toggle — same actions as the
     *   long-press menu). Swipe back, tap elsewhere, or use a button
     *   to close it.
     * - swipe left (unpinned rows only): the row slides aside and an
     *   "アーカイブ" button is revealed underneath — the mirror of
     *   the right side. Archiving closes the tab but keeps a record
     *   on the history page, from which it can be reopened as a tab.
     *   Closing for real is the ✕ button's (and the menu's) job; the
     *   two never mix.
     * Only horizontal-dominant drags are treated as swipes, so the
     * list's vertical scrolling is untouched. A long-press drags the
     * row instead (see installRowSwipe). Applies to the tab list,
     * folder children, and the pinned rows (pinned rows reveal the
     * right-side buttons but cannot be archived or dragged away).
     * Every layer is exactly tabRowH tall (v6; see tabRowH) and a row
     * is always built closed, translationX = 0.
     */
    private fun tabRow(tab: TabData, indent: Int = 0): View {
        val isActive = space.activeTab()?.id == tab.id
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4 + indent * 14), 0, dp(4), 0)
            background = if (isActive) rounded(tileSel, 10) else rounded(rowFace, 10)
            translationX = 0f
            setOnClickListener { v ->
                if (v.translationX != 0f) closeSwipeRow(v) else selectTab(tab)
            }
            // installRowSwipe arms the drag from the framework
            // long-press listener (v11): the press turns into a drag
            // once the finger moves, or the menu on a stationary
            // release.
        }
        row.addView(faviconDot(tab.url))
        row.addView(TextView(this).apply {
            text = tab.title.ifBlank { tab.url }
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

        // The wrap itself carries the flat face color (no filler view)
        // and a fixed height of tabRowH; the archive button, the action
        // layer, and the row face all take that same height, so the
        // under-layers exist only within the row's own band and can
        // never spill past it, whatever the parent measures.
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(rowFace)
            layoutParams = LinearLayout.LayoutParams(-1, tabRowH)
        }
        if (!tab.pinned) {
            // Archive button under the row's right end, revealed by a
            // left swipe. A plain labeled button of the same height;
            // tapping it archives the tab (see archiveTab).
            val archiveBtn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(archiveSlate, 10)
                setOnClickListener { archiveTab(tab) }
            }
            archiveBtn.addView(TextView(this).apply {
                text = "アーカイブ"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 1
            })
            wrap.addView(archiveBtn, FrameLayout.LayoutParams(dp(84), tabRowH).apply {
                gravity = Gravity.END
            })
        }
        val isFav = space.favorites.any { it.url == tab.url }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(swipeActionButton("📌", if (tab.pinned) "外す" else "ピン留め", tileSel) {
                togglePin(tab)
            })
            addView(swipeActionButton("★", if (isFav) "外す" else "お気に入り", favGold) {
                toggleFavorite(tab)
            })
        }
        wrap.addView(actions, FrameLayout.LayoutParams(dp(144), tabRowH).apply {
            gravity = Gravity.START
        })
        wrap.addView(row, FrameLayout.LayoutParams(-1, tabRowH))
        installRowSwipe(row, tab, dp(144))
        tabRowWraps[tab.id] = wrap
        return wrap
    }

    private fun swipeActionButton(glyph: String, label: String, bg: Int, onClick: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(bg, 10)
            layoutParams = LinearLayout.LayoutParams(dp(70), tabRowH).apply { rightMargin = dp(2) }
            setOnClickListener { onClick() }
        }
        box.addView(TextView(this).apply {
            text = glyph
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        box.addView(TextView(this).apply {
            text = label
            textSize = 10.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
        })
        return box
    }

    private fun closeSwipeRow(v: View) {
        v.animate().translationX(0f).setDuration(160).start()
        if (openSwipeView === v) openSwipeView = null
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
        val archiveW = dp(84)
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
        fun swipeEnd() {
            val tx = content.translationX
            when {
                tx > revealW * 0.45f -> {
                    content.animate().translationX(revealW.toFloat()).setDuration(160).start()
                    openSwipeView = content
                }
                !tab.pinned && tx < -archiveW * 0.45f -> {
                    content.animate().translationX(-archiveW.toFloat()).setDuration(160).start()
                    openSwipeView = content
                }
                else -> closeSwipeRow(content)
            }
        }

        content.setOnLongClickListener { v ->
            if (horizontal) return@setOnLongClickListener false
            armed = true
            // Picking a row up closes it first if it was swiped open.
            if (v.translationX != 0f) {
                v.translationX = 0f
                if (openSwipeView === v) openSwipeView = null
            }
            (v.parent as? View)?.let { it.scaleX = 1.03f; it.scaleY = 1.03f }
            true
        }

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
                        else -> {
                            if (!decided) {
                                if (abs(dx) > dpF(10) && abs(dx) > abs(dy) * 1.5f) {
                                    decided = true; horizontal = true
                                    v.cancelLongPress()
                                    v.parent?.requestDisallowInterceptTouchEvent(true)
                                } else if (abs(dy) > dpF(10)) {
                                    // Vertical drift is not a swipe,
                                    // and there is no scroll container
                                    // here to hand it to. The press is
                                    // left to the framework's own
                                    // long-press tolerance (v11): no
                                    // hand-rolled cancel kills it.
                                    decided = true
                                }
                            }
                            if (horizontal) {
                                val minTx = if (tab.pinned) 0f else -archiveW.toFloat()
                                v.translationX = (startTx + dx).coerceIn(minTx, revealW.toFloat())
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
                            showTabMenu(tab)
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
        items += TabListItem.CreateFolderItem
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
    //   the helper: the button-reveal swipe (right = pin / favorite,
    //   left = archive) does not map onto ItemTouchHelper's dismiss
    //   model, so the rows keep a slim custom horizontal handler for
    //   that, as before.
    // - Dropping a dragged row on the favorites grid still registers
    //   the favorite: the helper reports the drag's draw passes, the
    //   dragged row's centre is hit-tested against the grid, the
    //   verdict is latched at finger-release, and the drop is
    //   carried out in clearView.
    // The pinned rows above the list keep the previous custom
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
        val favLabel: TextView =
            ((wrap.getChildAt(1) as LinearLayout).getChildAt(1) as LinearLayout)
                .getChildAt(1) as TextView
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
            face.background = if (isActive) rounded(tileSel, 10) else rounded(rowFace, 10)
            face.setPadding(dp(4 + indent * 14), 0, dp(4), 0)
            titleText.text = t.title.ifBlank { t.url }
            titleText.setTextColor(if (isActive) textMain else muted)
            face.removeViewAt(0)
            face.addView(faviconDot(t.url), 0)
            favLabel.text =
                if (space.favorites.any { it.url == t.url }) "外す" else "お気に入り"
        }
    }

    /** Build one list row's structure (the unpinned variant of
     *  tabRow: archive layer, pin/favorite layer, face). All actions
     *  delegate to the holder currently bound to the row, reached
     *  through the wrap's tag, so recycling needs no rewiring. */
    private fun createTabRowView(): FrameLayout {
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(rowFace)
            layoutParams = RecyclerView.LayoutParams(-1, tabRowH)
        }
        fun holder(): TabRowHolder? = wrap.tag as? TabRowHolder

        val archiveBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(archiveSlate, 10)
            setOnClickListener { holder()?.tab?.let { archiveTab(it) } }
        }
        archiveBtn.addView(TextView(this).apply {
            text = "アーカイブ"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
        })
        wrap.addView(archiveBtn, FrameLayout.LayoutParams(dp(84), tabRowH).apply {
            gravity = Gravity.END
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(swipeActionButton("📌", "ピン留め", tileSel) {
                holder()?.tab?.let { togglePin(it) }
            })
            addView(swipeActionButton("★", "お気に入り", favGold) {
                holder()?.tab?.let { toggleFavorite(it) }
            })
        }
        wrap.addView(actions, FrameLayout.LayoutParams(dp(144), tabRowH).apply {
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
        val archiveW = dp(84)
        val revealW = dp(144)
        var downRawX = 0f
        var downRawY = 0f
        var startTx = 0f
        var decided = false
        var horizontal = false

        fun swipeEnd() {
            val tx = face.translationX
            when {
                tx > revealW * 0.45f -> {
                    face.animate().translationX(revealW.toFloat()).setDuration(160).start()
                    openSwipeView = face
                }
                tx < -archiveW * 0.45f -> {
                    face.animate().translationX(-archiveW.toFloat()).setDuration(160).start()
                    openSwipeView = face
                }
                else -> closeSwipeRow(face)
            }
        }

        face.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    openSwipeView?.let { if (it !== v) closeSwipeRow(it) }
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startTx = v.translationX
                    decided = false; horizontal = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!decided) {
                        if (abs(dx) > dpF(10) && abs(dx) > abs(dy) * 1.5f) {
                            decided = true; horizontal = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (abs(dy) > dpF(10)) {
                            decided = true // vertical: the list scrolls
                        }
                    }
                    if (horizontal) {
                        v.translationX =
                            (startTx + dx).coerceIn(-archiveW.toFloat(), revealW.toFloat())
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (horizontal) {
                        swipeEnd()
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    // The framework's drag (or the scroll) took the
                    // stream over; just settle the swipe state.
                    if (horizontal) {
                        swipeEnd()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    private var dragTabItem: TabListItem.TabItem? = null
    private var dragOverFav = false

    // Drag bookkeeping (v11). listDragActive spans an ItemTouchHelper
    // drag from selection to clearView; favDropLatched freezes the
    // favorites-grid verdict at the moment the finger is released
    // (see onSelectedChanged); dragStartIndex lets the drop handler
    // tell a real move from a stationary long-press.
    private var listDragActive = false
    private var favDropLatched = false
    private var dragStartIndex = -1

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

        // The framework's own long-press starts the drag (v11): its
        // detection sits in the RecyclerView's touch interception,
        // ahead of the scroll decision, so the press cannot be
        // cancelled by early drift the way the rows' own timer was.
        // Swiping stays the rows' own business.
        override fun isLongPressDragEnabled(): Boolean = true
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
                dragOverFav = false
                dragTabItem = viewHolder.item
                dragStartIndex = viewHolder.bindingAdapterPosition
                viewHolder.itemView.elevation = dpF(8)
                // A row picked up while swiped open starts closed.
                if (viewHolder.face.translationX != 0f) {
                    viewHolder.face.translationX = 0f
                    if (openSwipeView === viewHolder.face) openSwipeView = null
                }
            } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE &&
                viewHolder == null && listDragActive
            ) {
                // The finger has just been released (this fires
                // before the settle animation runs). Latch the
                // favorites verdict from the last actively tracked
                // position now: during the settle the draw passes
                // report the row travelling back to its slot, which
                // is not where the user dropped it (v11).
                favDropLatched = dragOverFav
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
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            // Only while the finger is actually driving the row:
            // after release, the settle animation keeps drawing the
            // row on its way back to its slot, and that position must
            // not overwrite the drop verdict (v11).
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && isCurrentlyActive) {
                updateDragFavHover(viewHolder.itemView)
            }
        }

        override fun clearView(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder
        ) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.elevation = 0f
            // The drag is over: drop the guard flag first so the
            // drop handler's rebuild is not suspended by it.
            listDragActive = false
            finishTabListDrag()
        }
    })

    /** While a row is dragged, highlight the favorites grid when the
     *  row's centre is over it — the drop target the helper itself
     *  cannot know about. */
    private fun updateDragFavHover(itemView: View) {
        if (!::favBox.isInitialized || !favBox.isAttachedToWindow) return
        val r = screenRect(itemView)
        val over = screenRect(favBox).contains(r.centerX(), r.centerY())
        if (over == dragOverFav) return
        dragOverFav = over
        favBox.background = if (over) rounded(tileSel, 13, accent, 2) else null
    }

    /** Drop handling for a tab-list drag. Over the favorites grid —
     *  judged by the verdict latched at finger-release, not by where
     *  the settle animation left the row (v11) — the tab is
     *  registered as a favorite and the drag's reordering is
     *  discarded (the v8 rule). Anywhere else, the adapter's final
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
        if (dragged == null) return
        val tab = dragged.tab
        if (overFav) {
            if (space.favorites.none { it.url == tab.url }) {
                val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
                space.favorites += FavoriteData(tab.title.ifBlank { host }, tab.url)
            }
            saveState()
            refreshSidebarDynamic()
            return
        }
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
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(arrayOf("このフォルダに新しいタブ", "フォルダを削除（タブは外に出ます）")) { _, which ->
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
            .show()
    }

    /** Name-input dialog for a new folder; returns the created folder via callback. */
    private fun promptNewFolder(onCreated: ((FolderData) -> Unit)? = null) {
        val input = EditText(this).apply {
            hint = "フォルダ名"
            isSingleLine = true
            setTextColor(textMain)
            setHintTextColor(muted)
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("フォルダを作成")
            .setView(wrap)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val folder = FolderData(state.newId(), name)
                    space.folders += folder
                    saveState()
                    refreshSidebarDynamic()
                    onCreated?.invoke(folder)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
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
            addressEdit.setText(Uri.parse(cur.url).host ?: cur.url)
        }
        rebuildFavorites()
        rebuildSpaceHeader()
        rebuildPinned()
        rebuildTabList()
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
        if (space.favorites.any { it.url == tab.url }) {
            space.favorites.removeAll { it.url == tab.url }
        } else {
            val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
            space.favorites += FavoriteData(tab.title.ifBlank { host }, tab.url)
        }
        saveState()
        refreshSidebarDynamic()
    }

    // ---- Tab long-press menu ---------------------------------------------------
    private fun showTabMenu(tab: TabData) {
        val isFav = space.favorites.any { it.url == tab.url }
        val items = mutableListOf<String>()
        items += if (tab.pinned) "ピン留めを外す" else "ピン留め"
        items += if (isFav) "お気に入りから外す" else "お気に入りに追加"
        if (!tab.pinned) items += "フォルダへ移動"
        if (!tab.pinned) items += "タブを閉じる"
        AlertDialog.Builder(this)
            .setTitle(tab.title.ifBlank { tab.url })
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "ピン留め", "ピン留めを外す" -> togglePin(tab)
                    "お気に入りに追加", "お気に入りから外す" -> toggleFavorite(tab)
                    "フォルダへ移動" -> showMoveToFolder(tab)
                    "タブを閉じる" -> closeTab(tab)
                }
                saveState()
                refreshSidebarDynamic()
            }
            .show()
    }

    private fun showMoveToFolder(tab: TabData) {
        val sp = space
        val labels = mutableListOf<String>()
        labels += "フォルダなし"
        sp.folders.forEach { labels += it.name }
        labels += "新しいフォルダ…"
        AlertDialog.Builder(this)
            .setTitle("フォルダへ移動")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which == 0 -> tab.folderId = null
                    which == labels.lastIndex -> {
                        promptNewFolder { created ->
                            tab.folderId = created.id
                            saveState()
                            refreshSidebarDynamic()
                        }
                        return@setItems
                    }
                    else -> tab.folderId = sp.folders[which - 1].id
                }
                saveState()
                refreshSidebarDynamic()
            }
            .show()
    }

    // ---- Drag & drop (v8, arming reworked in v11) ---------------------------
    // Long-pressing a pinned tab row or a favorite tile picks it up:
    // a ghost follows the finger while the original dims in place.
    // (The RecyclerView tab list drags through ItemTouchHelper
    // instead — see the tab list section.) Tab drops: on the
    // favorites grid (register as favorite; the tab stays), on
    // another row (reorder to that spot, taking that row's folder),
    // on a folder's header or body (move into it, at its end).
    // Favorite drops: on the tab list the favorite MOVES — it leaves
    // the grid and opens as a new tab (v11; it used to be copied, so
    // the tile stayed behind). The drop target under the finger is
    // tinted while dragging. A stationary long-press release opens
    // the old menu instead — handled by installRowSwipe /
    // installFavDrag, so the menu survives as the discoverable path
    // and the drag is the fast path; the folder move the menu also
    // offers stays available there.
    // Known limit: this ghost drag does not auto-scroll the tab list
    // (the ItemTouchHelper drag does).

    private class DropZone(
        val rect: Rect,
        val kind: Int,
        val folder: FolderData?,
        val rowTab: TabData?,
        val view: View?
    )

    private val zoneFav = 1
    private val zoneRow = 2
    private val zoneFolder = 3
    private val zoneList = 4

    private var dragGhost: View? = null
    private var dragSource: View? = null
    private var ghostDragActive = false
    private var dragTab: TabData? = null
    private var dragFav: FavoriteData? = null
    private var dragGrabDX = 0f
    private var dragGrabDY = 0f
    private var dragRootX = 0
    private var dragRootY = 0
    private var dragZones: List<DropZone> = emptyList()
    private var dragZone: DropZone? = null
    private var dragHighlightRestore: (() -> Unit)? = null

    private fun screenRect(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private fun buildTabGhost(tab: TabData): View {
        val isActive = space.activeTab()?.id == tab.id
        val ghost = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            background = if (isActive) rounded(tileSel, 10) else rounded(rowFace, 10)
            elevation = dpF(8)
        }
        ghost.addView(faviconDot(tab.url))
        ghost.addView(TextView(this).apply {
            text = tab.title.ifBlank { tab.url }
            textSize = 15.5f
            setTextColor(if (isActive) textMain else muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(11), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        return ghost
    }

    private fun buildFavGhost(fav: FavoriteData): View {
        val ghost = FrameLayout(this).apply {
            background = rounded(tile, 15)
            elevation = dpF(8)
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        inner.addView(favoriteGlyph(fav))
        inner.addView(TextView(this).apply {
            text = fav.name.ifBlank { Uri.parse(fav.url).host?.removePrefix("www.") ?: fav.url }
            textSize = 10.5f
            setTextColor(muted)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), dp(3), dp(6), 0)
        })
        ghost.addView(inner)
        return ghost
    }

    private fun beginTabDrag(face: View, tab: TabData, downRawX: Float, downRawY: Float) {
        val wrap = face.parent as? View ?: return
        ghostDragActive = true
        face.parent?.requestDisallowInterceptTouchEvent(true)
        wrap.scaleX = 1f; wrap.scaleY = 1f
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        dragRootX = rootLoc[0]; dragRootY = rootLoc[1]
        val loc = IntArray(2)
        wrap.getLocationOnScreen(loc)
        dragGrabDX = downRawX - loc[0]
        dragGrabDY = downRawY - loc[1]
        val ghost = buildTabGhost(tab)
        dragGhost = ghost
        root.addView(ghost, FrameLayout.LayoutParams(wrap.width, tabRowH))
        ghost.x = (loc[0] - dragRootX).toFloat()
        ghost.y = (loc[1] - dragRootY).toFloat()
        wrap.alpha = 0.3f
        dragSource = wrap
        dragTab = tab
        dragFav = null
        dragZones = buildTabZones(tab)
        dragZone = null
    }

    private fun beginFavDrag(tile: View, fav: FavoriteData, downRawX: Float, downRawY: Float) {
        ghostDragActive = true
        tile.scaleX = 1f; tile.scaleY = 1f
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        dragRootX = rootLoc[0]; dragRootY = rootLoc[1]
        val loc = IntArray(2)
        tile.getLocationOnScreen(loc)
        dragGrabDX = downRawX - loc[0]
        dragGrabDY = downRawY - loc[1]
        val ghost = buildFavGhost(fav)
        dragGhost = ghost
        root.addView(ghost, FrameLayout.LayoutParams(tile.width, tile.height))
        ghost.x = (loc[0] - dragRootX).toFloat()
        ghost.y = (loc[1] - dragRootY).toFloat()
        tile.alpha = 0.3f
        dragSource = tile
        dragFav = fav
        dragTab = null
        dragZones = listOf(
            DropZone(screenRect(tabScrollWrap), zoneList, null, null, tabScrollWrap)
        )
        dragZone = null
    }

    /** Long-press handling for a favorite tile: same arm-then-drag
     *  pattern as the pinned rows (installRowSwipe), with the remove
     *  menu on a stationary release. Arming is the framework's
     *  long-press listener (v11); the hand-rolled timer used before
     *  cancelled itself on any drift past ±10dp, which a natural
     *  hold always exceeds, so the press rarely survived to arm. */
    private fun installFavDrag(tile: View, fav: FavoriteData) {
        var downRawX = 0f
        var downRawY = 0f
        var armed = false
        var dragging = false

        tile.setOnLongClickListener {
            armed = true
            tile.scaleX = 1.03f; tile.scaleY = 1.03f
            true
        }
        tile.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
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
                            endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                            true
                        }
                        armed -> {
                            armed = false
                            tile.scaleX = 1f; tile.scaleY = 1f
                            showFavoriteMenu(fav)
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
        // Favorites grid first: dropping a tab here registers it.
        zones += DropZone(screenRect(favBox), zoneFav, null, null, favBox)
        // Rows before folders, so a folder's own child rows resolve to
        // a position inside that folder rather than its end.
        for (t in space.tabs) {
            if (t.id == tab.id || t.pinned != tab.pinned) continue
            val wrap = tabRowWraps[t.id] ?: continue
            zones += DropZone(screenRect(wrap), zoneRow, null, t, wrap)
        }
        if (!tab.pinned) {
            for (folder in space.folders) {
                val header = folderHeaderViews[folder.id] ?: continue
                val r = screenRect(header)
                if (folder.expanded) {
                    var bottom = r.bottom
                    for (t in space.tabs) {
                        if (t.folderId == folder.id && !t.pinned) {
                            tabRowWraps[t.id]?.let { w ->
                                val wr = screenRect(w)
                                if (wr.bottom > bottom) bottom = wr.bottom
                            }
                        }
                    }
                    r.bottom = bottom
                }
                zones += DropZone(r, zoneFolder, folder, null, header)
            }
        }
        return zones
    }

    private fun dragMove(rawX: Float, rawY: Float) {
        val ghost = dragGhost ?: return
        ghost.x = rawX - dragRootX - dragGrabDX
        ghost.y = rawY - dragRootY - dragGrabDY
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
                favBox.background = rounded(tileSel, 13, accent, 2)
                dragHighlightRestore = { favBox.background = null }
            }
            zoneRow -> {
                val wrap = zone.view as? FrameLayout ?: return
                val face = wrap.getChildAt(wrap.childCount - 1)
                val rowTab = zone.rowTab
                face.background = rounded(tileSel, 10, accent, 2)
                dragHighlightRestore = {
                    face.background =
                        if (rowTab != null && space.activeTab()?.id == rowTab.id) {
                            rounded(tileSel, 10)
                        } else {
                            rounded(rowFace, 10)
                        }
                }
            }
            zoneFolder -> {
                val header = zone.view ?: return
                header.background = rounded(tileSel, 10)
                dragHighlightRestore = { header.background = null }
            }
            zoneList -> {
                tabScrollWrap.background =
                    rounded(Color.argb(0x20, 0x5B, 0x8C, 0xFF), 12, accent, 2)
                dragHighlightRestore = { tabScrollWrap.background = null }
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

    private fun endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
        val zone = dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }
        val tab = dragTab
        val fav = dragFav
        val moved = abs(rawX - startRawX) > dpF(12) || abs(rawY - startRawY) > dpF(12)
        cleanupDragViews()
        when {
            tab != null && zone != null -> executeTabDrop(tab, zone, rawY)
            fav != null && zone != null -> {
                // Dropping a tile on the list MOVES it (v11): the
                // favorite is consumed and lives on as the new tab —
                // "put it back", the same shape as reopening an
                // archive entry. (It used to be copied, so the tile
                // stayed behind.) The reverse drop (tab → grid, in
                // executeTabDrop) stays a copy: there the tab is
                // being put away, not moved, so the asymmetry is
                // intended.
                space.favorites.remove(fav)
                saveState()
                addTabWithUrl(fav.url, fav.name)
            }
            // Released (nearly) in place after a long-press: the menu
            // the long-press used to open directly.
            tab != null && !moved -> showTabMenu(tab)
            fav != null && !moved -> showFavoriteMenu(fav)
        }
    }

    private fun executeTabDrop(tab: TabData, zone: DropZone, rawY: Float) {
        when (zone.kind) {
            zoneFav -> {
                if (space.favorites.none { it.url == tab.url }) {
                    val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
                    space.favorites += FavoriteData(tab.title.ifBlank { host }, tab.url)
                }
                saveState()
                refreshSidebarDynamic()
            }
            zoneFolder -> {
                val folder = zone.folder ?: return
                val sp = space
                sp.tabs.remove(tab)
                tab.folderId = folder.id
                sp.tabs += tab
                saveState()
                refreshSidebarDynamic()
            }
            zoneRow -> {
                val anchor = zone.rowTab ?: return
                val before = rawY < zone.rect.centerY()
                val sp = space
                sp.tabs.remove(tab)
                if (!tab.pinned) tab.folderId = anchor.folderId
                val idx = sp.tabs.indexOf(anchor)
                if (idx < 0) sp.tabs += tab else sp.tabs.add(if (before) idx else idx + 1, tab)
                saveState()
                refreshSidebarDynamic()
            }
        }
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

    private fun installPillSwipe(target: View) {
        var downRawX = 0f
        var downRawY = 0f
        var mode = 0 // 0 undecided, 1 tracking the page, 2 dead
        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY; mode = 0
                    false
                }
                // A second finger is not a swipe: drop any tracking
                // and stay dead until a fresh ACTION_DOWN.
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val wasTracking = mode == 1
                    if (wasTracking) slideHistoryOut()
                    mode = 2
                    wasTracking
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when (mode) {
                        0 -> when {
                            dx > dpF(10) && abs(dx) > abs(dy) * 1.5f -> {
                                mode = 1
                                beginHistoryDrag()
                                applyHistoryDrag(dx)
                                true
                            }
                            abs(dx) > dpF(10) || abs(dy) > dpF(10) -> {
                                mode = 2 // vertical or leftward: the pill's own business
                                false
                            }
                            else -> false
                        }
                        1 -> {
                            applyHistoryDrag(dx)
                            true
                        }
                        else -> false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasTracking = mode == 1
                    if (wasTracking) finishHistoryDrag(ev.rawX - downRawX)
                    mode = 0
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

    private fun buildHistoryPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sbBg, sbBg2)
            )
            setPadding(dp(16), dp(16), dp(16), dp(12))
            elevation = dpF(12)
            visibility = View.GONE
            // Consume every touch the page's own controls do not take
            // (same lesson as the settings page in v7).
            setOnTouchListener { _, _ -> true }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(12))
        }
        header.addView(navButton("‹") { hideHistoryPage() })
        header.addView(TextView(this).apply {
            text = "履歴"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textMain)
            setPadding(dp(6), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        page.addView(header)

        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        histTabHistory = TextView(this).apply {
            text = "履歴"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
            setOnClickListener { historyMode = 0; refreshHistoryPage() }
        }
        histTabArchive = TextView(this).apply {
            text = "アーカイブ"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { historyMode = 1; refreshHistoryPage() }
        }
        switchRow.addView(histTabHistory)
        switchRow.addView(histTabArchive)
        page.addView(switchRow)

        historyListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(historyListBox) }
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

    private fun refreshHistoryPage() {
        if (!::historyListBox.isInitialized) return
        val selBg = rounded(tileSel, 10)
        val plainBg = rounded(Color.argb(0x40, 0x36, 0x3C, 0x5F), 10)
        histTabHistory.background = if (historyMode == 0) selBg else plainBg
        histTabArchive.background = if (historyMode == 1) selBg else plainBg
        histTabHistory.setTextColor(if (historyMode == 0) textMain else muted)
        histTabArchive.setTextColor(if (historyMode == 1) textMain else muted)
        historyListBox.removeAllViews()
        if (historyMode == 0) {
            for (h in state.history) {
                historyListBox.addView(recordRow(h.title, h.url, h.time) {
                    addTabWithUrl(h.url, h.title)
                })
            }
        } else {
            for (a in state.archive) {
                historyListBox.addView(recordRow(a.title, a.url, a.time) {
                    // Reopening consumes the archive entry: it lives
                    // as a tab again.
                    state.archive.remove(a)
                    saveState()
                    addTabWithUrl(a.url, a.title)
                })
            }
        }
    }

    private fun recordRow(title: String, url: String, time: Long, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(9), dp(6), dp(9))
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(this).apply {
            text = title.ifBlank { url }
            textSize = 14.5f
            setTextColor(textMain)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = url
            textSize = 11.5f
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
            setPadding(dp(8), 0, 0, 0)
        })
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
            webView.settings.isAlgorithmicDarkeningAllowed = state.darkMode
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
     * Back / forward through the WebView's own history (v9): the
     * incoming page slides a short distance in the direction of
     * travel — back brings the previous page in from the left (a
     * rightward move), forward brings the next page in from the
     * right — with a light fade over the same 200ms as the fade
     * above, so the two read as one family. A partial slide only:
     * a full-width one would drag a wide strip of the empty window
     * background along with it. One WebView means the swap itself
     * happens in place under the slide; a cached destination (the
     * common case for back) paints fast enough to ride it.
     */
    private fun animateNavSlide(backward: Boolean) {
        val dist = pageWidth() * 0.35f
        webView.animate().cancel()
        webView.translationX = if (backward) -dist else dist
        webView.alpha = 0.55f
        webView.animate().translationX(0f).alpha(1f).setDuration(200)
            .withEndAction {
                webView.translationX = 0f
                webView.alpha = 1f
            }
            .start()
    }

    private fun goBackAnimated() {
        if (!webView.canGoBack()) return
        webView.goBack()
        animateNavSlide(backward = true)
    }

    private fun goForwardAnimated() {
        if (!webView.canGoForward()) return
        webView.goForward()
        animateNavSlide(backward = false)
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
        loadUrlQuietly(tab.url)
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        animatePageFade()
    }

    private fun addTab(folderId: Long? = null) {
        val tab = TabData(state.newId(), "https://example.com/", "Example Domain", folderId = folderId)
        space.tabs += tab
        space.activeTabId = tab.id
        webView.loadUrl(tab.url)
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
        animatePageFade()
    }

    /** A favorite or a history / archive entry opened as a tab (v8). */
    private fun addTabWithUrl(url: String, title: String) {
        val tab = TabData(state.newId(), url, title)
        space.tabs += tab
        space.activeTabId = tab.id
        webView.loadUrl(url)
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
        when {
            sp.tabs.isEmpty() -> {
                val fresh = TabData(state.newId(), "https://example.com/", "Example Domain")
                sp.tabs += fresh
                sp.activeTabId = fresh.id
                loadUrlQuietly(fresh.url)
            }
            wasActive -> {
                val next = sp.tabs[minOf(idx, sp.tabs.lastIndex)]
                sp.activeTabId = next.id
                loadUrlQuietly(next.url)
            }
        }
        saveState()
        refreshSidebarDynamic()
    }

    private fun clearUnpinnedTabs() {
        val sp = space
        val active = sp.activeTab()
        sp.tabs.retainAll { it.pinned || it === active }
        if (active != null) sp.activeTabId = active.id
        saveState()
        refreshSidebarDynamic()
    }

    private fun openInActiveTab(url: String) {
        space.activeTab()?.let {
            it.url = url
            webView.loadUrl(url)
        }
        saveState()
        refreshSidebarDynamic()
        closeSidebar()
    }

    private fun navigateFromAddress() {
        val raw = addressEdit.text.toString().trim()
        if (raw.isEmpty()) return
        val url = when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            raw.contains(" ") || !raw.contains(".") -> "https://www.google.com/search?q=" +
                Uri.encode(raw)
            else -> "https://$raw"
        }
        openInActiveTab(url)
    }
}
