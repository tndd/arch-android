package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import android.view.animation.DecelerateInterpolator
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

    // Shelf-row view registry for drag & drop hit-testing, cleared
    // and rebuilt with the shelf (see rebuildPinned). List rows and
    // folder headers are NOT registered: they are RecyclerView
    // children, found live by walking the children and matching the
    // holder's bound item (listRowView / folderHeaderView). A
    // registry for recycled views rots — an entry left by a view
    // that has since been rebound to another item points the drop
    // zone at the wrong row (v21).
    private val tabRowWraps = mutableMapOf<Long, View>()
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
                insertNewTab(tab)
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
            // Swipes on the sidebar itself: leftward closes it,
            // rightward opens the history page over it (v20 — the
            // same direction that summoned the sidebar from the
            // page, one layer deeper). The listener must consume
            // the touch (return true): it only runs when no child
            // took the DOWN (background, padding, gaps between
            // tiles), and returning false there both lets the tap
            // fall through to the scrim underneath — tapping the
            // sidebar's own background closed it — and means the UP
            // of a swipe gesture is never delivered here at all.
            var dX = 0f; var dY = 0f
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dX = ev.x; dY = ev.y }
                    MotionEvent.ACTION_UP -> {
                        val dx = ev.x - dX; val dy = ev.y - dY
                        if (dx < -dpF(60) && abs(dx) > abs(dy) * 1.5f) closeSidebar()
                        else if (dx > dpF(60) && abs(dx) > abs(dy) * 1.5f) {
                            swipeToHistory()
                        }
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
        // New-folder entry (v22): the line-drawn folder at the
        // LEFT end of this divider bar — the horizontal bar that
        // says "Clear", between the shelf above and the flow
        // below. The user named this spot for it after the 📁
        // emoji in the space header read as blatant; the glyph is
        // FolderIconView, a thin outline in the sidebar's line
        // language. Its click opens the name dialog, as the
        // header button's did.
        divider.addView(FolderIconView().apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(28))
            contentDescription = "フォルダを作成"
            setOnClickListener { promptNewFolder() }
        })
        divider.addView(View(this).apply {
            setBackgroundColor(line)
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply {
                leftMargin = dp(6)
            }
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
        // dropping it there moves it onto the grid as a tile (v22).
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
        // Observation only, never consumes: the list drag's ghost is
        // anchored to the finger's raw coordinates (see
        // positionListGhost). The row faces record the stream on its
        // way down (installTabRowTouch); once the RecyclerView has
        // intercepted the stream for the helper, it arrives here.
        var histSwipeX = 0f
        var histSwipeY = 0f
        // Armed only by a DOWN this listener itself saw (v21). A
        // stream a row took for itself delivers no DOWN here, but
        // once the RecyclerView intercepts it (the drag, a scroll)
        // its MOVE/UP arrive here all the same — judging those
        // against a stale DOWN point (0,0 before the first real
        // one) read a row drag released at the top of the list as
        // a rightward swipe and opened the history page over the
        // drop.
        var histSwipeArmed = false
        tabRecycler.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN ||
                e.actionMasked == MotionEvent.ACTION_MOVE
            ) {
                lastTouchRawX = e.rawX
                lastTouchRawY = e.rawY
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    histSwipeX = e.x; histSwipeY = e.y
                    histSwipeArmed = true
                }
                // Touch-coupled ghost update (v19): the ghost follows
                // the finger on the touch event itself, not only on
                // the helper's draw passes (onChildDraw), whose
                // cadence depends on the list invalidating — with the
                // finger carried outside the list (over the grid or
                // the shelf) those passes are not a reliable clock
                // for the carried element.
                if (e.actionMasked == MotionEvent.ACTION_MOVE &&
                    listDragActive && !listLanding
                ) {
                    positionListGhost(e.rawX, e.rawY)
                }
            }
            // The sidebar's rightward swipe to history (v20), judged
            // here too so the list's own surface carries it. Only a
            // stream whose DOWN landed on the list's own surface
            // (histSwipeArmed) is judged: a row's stream — its
            // rightward swipe is the button reveal, its long-press
            // drag is the helper's — reaches this listener only
            // after interception, DOWN-less, and must never be
            // re-read as a history swipe (v21). A vertical scroll
            // is not horizontally dominant, so it cannot fire
            // either. Observation only, like everything in this
            // listener: never consumed.
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                if (histSwipeArmed) {
                    val dx = e.x - histSwipeX
                    val dy = e.y - histSwipeY
                    if (dx > dpF(60) && abs(dx) > abs(dy) * 1.5f) swipeToHistory()
                }
                histSwipeArmed = false
            }
            if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                histSwipeArmed = false
            }
            false
        }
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

    /**
     * The new-folder mark (v22): a folder drawn as a thin outline —
     * the tab bump on the top-left shoulder, straight sides, no
     * fill. It replaces the 📁 emoji that sat in the space header
     * until v21: a stock emoji glyph in full colour shouted against
     * the sidebar's own line language, so this follows the slider
     * icon's (above): one muted stroke colour, round caps and
     * joins, drawn on a Canvas. The button itself sits at the left
     * end of the Clear divider, under the shelf (see buildSidebar).
     */
    private inner class FolderIconView : View(this) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val x0 = w * 0.15f
            val x1 = w * 0.85f
            val tabTop = h * 0.24f
            val shoulder = h * 0.40f
            val bottom = h * 0.78f
            val path = Path().apply {
                moveTo(x0, shoulder)
                lineTo(x0, tabTop)
                lineTo(w * 0.40f, tabTop)
                lineTo(w * 0.50f, shoulder)
                lineTo(x1, shoulder)
                lineTo(x1, bottom)
                lineTo(x0, bottom)
                close()
            }
            canvas.drawPath(path, stroke)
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
            tag = fav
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
            .setItems(arrayOf("グリッドから外す")) { _, _ ->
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
        // Folder creation is NOT here (v22): it began as a text
        // row at the list's end, moved here in v20 as a 📁 emoji
        // button left of the chevron, and left again when the user
        // found the emoji blatant and named its new home — the
        // left end of the Clear divider under the shelf, where
        // the button is built (see buildSidebar / FolderIconView).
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
            addView(swipeActionButton("📌", if (tab.pinned) "外す" else "ストック", tileSel) {
                togglePin(tab)
            })
            addView(swipeActionButton("★", if (isFav) "外す" else "グリッド", favGold) {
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
                        // Vertical travel starts the drag on the
                        // movement threshold alone (v16): the shelf
                        // sits in no scroll container, and the
                        // long-press is no longer a gate for picking
                        // a stocked tab up — press and move, and it
                        // follows. Horizontal travel stays the
                        // swipe-reveal's (the else branch below).
                        !decided && abs(dy) > dpF(10) && abs(dy) > abs(dx) * 1.5f -> {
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
        // The wrap registry must name exactly the live shelf rows.
        // An entry left behind by a tab that has since left the
        // shelf points at a detached view, and a drop zone built
        // from it sits nowhere near the tab's real row: drops onto
        // that row fell through to the bare-list zone and landed
        // at the end of the flow, wherever the finger let go (the
        // stock → flow bug — on a device where tabs round-trip
        // between the shelf and the flow, most flow rows were
        // poisoned this way; a fresh seed has no stale entries,
        // which is why the path read as working in tests).
        tabRowWraps.clear()
        space.tabs.filter { it.pinned }.forEach { pinnedBox.addView(tabRow(it)) }
    }

    /** The tab list's data is the adapter's flattened item list
     *  (v10): folder headers with their visible children, then the
     *  unfiled tabs. (Until v20 a create-folder text row sat at the
     *  very end; folder creation moved to the icon button in the
     *  space header, and the footer is gone.) Rebuilding means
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
    // - Dropping a dragged row on the grid moves it there as a
    //   tile (v22), and on the shelf stocks the tab: the verdicts
    //   are hit-tested from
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
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> {
                    val row = createFolderRowView()
                    FolderRowHolder(row).also { row.tag = it }
                }
                else -> {
                    val wrap = createTabRowView()
                    TabRowHolder(wrap).also { wrap.tag = it }
                }
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is TabListItem.FolderItem -> (holder as FolderRowHolder).bind(item.folder)
                is TabListItem.TabItem -> (holder as TabRowHolder).bind(item)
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
            // No header registry (v21): this row will be recycled
            // onto other folders, so a stored reference would rot
            // into pointing at a different folder's header. Zone
            // building finds the live header by holder match
            // instead (folderHeaderView).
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
            // previous occupant was doing. Alpha likewise: a row whose
            // drag handed it to the ghost (alpha 0) must never come
            // back invisible under a new tab.
            wrap.alpha = 1f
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
                if (space.favorites.any { it.url == t.url }) "外す" else "グリッド"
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
            addView(swipeActionButton("📌", "ストック", tileSel) {
                holder()?.tab?.let { togglePin(it) }
            })
            addView(swipeActionButton("★", "グリッド", favGold) {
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
                    lastTouchRawX = ev.rawX; lastTouchRawY = ev.rawY
                    startTx = v.translationX
                    decided = false; horizontal = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    lastTouchRawX = ev.rawX; lastTouchRawY = ev.rawY
                    if (listDragActive && !listLanding) {
                        positionListGhost(ev.rawX, ev.rawY)
                    }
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

    // Cross-area landing for the list drag (v19): at finger-release
    // over the grid or the shelf, the ghost is taken over by the
    // landing animation (see landGhost) instead of riding the
    // helper's settle back to the list slot and vanishing there.
    // The drop itself runs only when BOTH the landing and the
    // helper's clearView have finished, in whichever order.
    private var listLanding = false
    private var listLandingDone = false
    private var listClearViewDone = false
    private var listDragView: View? = null

    /** True while either drag system holds a gesture: the
     *  ItemTouchHelper list drag or the hand-rolled ghost drag
     *  (pinned rows / favorite tiles, see the drag controller below).
     *  Sidebar rebuilds are suspended for the duration, because a
     *  rebuild detaches the views the drag is holding. */
    private val dragInProgress: Boolean get() =
        listDragActive || ghostDragActive || landingActive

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
                listLanding = false
                listLandingDone = false
                listClearViewDone = false
                listDragView = null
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
                // Cross-area drop (v19): take the ghost over NOW, at
                // release, and fly it from where the finger let go
                // into the exact slot it will occupy — the new
                // tile's grid cell, or the stocked row's place at
                // the end of the shelf. Before v19 the ghost rode
                // the helper's settle back down to its list slot,
                // vanished at clearView, and the tile / stocked row
                // popped into existence where it belonged: the
                // teleport the user reported, whatever morphing had
                // happened on the way up.
                val ghost = listGhost
                val tab = dragTabItem?.tab
                if (ghost != null && tab != null && (dragOverFav || dragOverShelf)) {
                    listLanding = true
                    listLandingDone = false
                    listClearViewDone = false
                    val slot: Rect?
                    val targetMorph: Float
                    if (dragOverFav) {
                        val existing = space.favorites.indexOfFirst { it.url == tab.url }
                        slot = gridSlotRect(
                            if (existing >= 0) existing else space.favorites.size
                        )
                        targetMorph = 1f
                    } else {
                        slot = shelfSlotRect(space.tabs.count { it.pinned })
                        targetMorph = 0f
                    }
                    if (slot != null) {
                        landGhost(ghost, slot, targetMorph) {
                            listLandingDone = true
                            maybeFinishListDrag()
                        }
                    } else {
                        listLandingDone = true
                    }
                    // Safety net: the state change must not be lost
                    // even if an animation callback never arrives.
                    root.postDelayed({
                        if (listLanding && !listLandingDone) {
                            listLandingDone = true
                            maybeFinishListDrag()
                        }
                    }, 1500)
                }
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
            // A cross-area landing owns the ghost from release on;
            // the settle geometry must not drag it back to the slot.
            if (listLanding) return
            val ghost = listGhost ?: return
            if (isCurrentlyActive) {
                positionListGhost(lastTouchRawX, lastTouchRawY)
            } else {
                val rvLoc = IntArray(2)
                recyclerView.getLocationOnScreen(rvLoc)
                ghost.x = (rvLoc[0] + viewHolder.itemView.left + dX - dragRootX)
                ghost.y = (rvLoc[1] + viewHolder.itemView.top + dY - dragRootY)
                // Settling back into the list: the shape follows the
                // ghost's own travel away from the grid, so a row
                // that had begun to tile-shape on the way up flows
                // back into the row shape as it lands (v19; before,
                // the morph value froze at release and the tile
                // shape rode all the way down into the row slot).
                ghost.applyMorph(
                    morphForPoint(
                        dragRootX + ghost.x + ghost.morphW / 2f,
                        dragRootY + ghost.y + ghost.morphH / 2f
                    )
                )
            }
        }

        override fun clearView(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder
        ) {
            super.clearView(recyclerView, viewHolder)
            if (listLanding) {
                // The helper is done, but the ghost is still flying
                // to its slot; the hand-back waits for the landing.
                listClearViewDone = true
                listDragView = viewHolder.itemView
                maybeFinishListDrag()
                return
            }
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

    /** Run a cross-area list drop once both the landing animation
     *  and the helper's clearView have finished (v19). The ghost is
     *  removed and the state change + rebuild happen in the same
     *  frame, with the real tile / stocked row appearing exactly
     *  where the ghost came to rest. */
    private fun maybeFinishListDrag() {
        if (!listLanding || !listLandingDone || !listClearViewDone) return
        listLanding = false
        listGhost?.let { root.removeView(it) }
        listGhost = null
        listDragView?.alpha = 1f
        listDragView = null
        listDragActive = false
        finishTabListDrag()
    }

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
    }

    /** Track whether the finger is over the grid while a row is
     *  dragged — a drop target the helper itself cannot know about.
     *  Judged by the finger, not the row's centre (v16). No frame or
     *  fill is drawn on the target (v19): the carried element's own
     *  morph is the landing expression, and a box drawn around the
     *  destination read as unnatural on the device. */
    private fun updateDragFavHover(rawX: Float, rawY: Float) {
        if (!::favBox.isInitialized || !favBox.isAttachedToWindow) return
        dragOverFav = screenRect(favBox).contains(rawX.toInt(), rawY.toInt())
    }

    /** The shelf's drop rect. An empty shelf has no height of its
     *  own, so its rect is extended downward — but only as far as
     *  the divider under it, never into the list (v21). The old
     *  one-row extension reached past the divider into the first
     *  flow row's upper half, and because the shelf is judged
     *  before the rows, a drop aimed at the head of the flow was
     *  read as stocking. The divider strip stays a shelf target,
     *  so an empty shelf keeps a real place to drop onto. */
    private fun shelfDropRect(): Rect {
        val r = screenRect(pinnedBox)
        if (r.height() == 0) {
            val listTop = if (::tabScrollWrap.isInitialized) {
                screenRect(tabScrollWrap).top
            } else {
                r.top + tabRowH
            }
            r.bottom = minOf(r.top + tabRowH, listTop)
            if (r.bottom <= r.top) r.bottom = r.top + tabRowH
        }
        return r
    }

    /** The shelf as a drop target (v16): track the finger over it,
     *  drawing nothing on it (v19, see updateDragFavHover). */
    private fun updateDragShelfHover(rawX: Float, rawY: Float) {
        if (!::pinnedBox.isInitialized || !pinnedBox.isAttachedToWindow) return
        dragOverShelf = shelfDropRect().contains(rawX.toInt(), rawY.toInt())
    }

    /** Drop handling for a tab-list drag. Over the grid — judged by
     *  the verdict latched at finger-release, not by where the
     *  settle animation left the row (v11) — the tab MOVES onto
     *  the grid as a tile (moveTabToGrid, v22) and the drag's
     *  reordering is discarded. Over the shelf (v16, likewise latched) the tab is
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
        val overShelf = shelfDropLatched
        shelfDropLatched = false
        dragOverShelf = false
        if (dragged == null) return
        val tab = dragged.tab
        if (overFav) {
            moveTabToGrid(tab)
            return
        }
        if (overShelf) {
            // Stocked (v16): the tab leaves the list for the shelf,
            // at the end of the stocked group. The drag's reordering
            // is discarded, as with the grid drop.
            tab.pinned = true
            tab.folderId = null
            val listed = tabAdapter.items.filterIsInstance<TabListItem.TabItem>()
                .map { it.tab.id }.toHashSet()
            val newTabs = mutableListOf<TabData>()
            newTabs += space.tabs.filter { it.pinned && it.id != tab.id }
            newTabs += tab
            newTabs += tabAdapter.items.filterIsInstance<TabListItem.TabItem>()
                .map { it.tab }.filter { it.id != tab.id }
            newTabs += space.tabs.filter { !it.pinned && it.id !in listed && it.id != tab.id }
            space.tabs.clear()
            space.tabs.addAll(newTabs)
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
        items += if (tab.pinned) "ストックを外す" else "ストックする"
        items += if (isFav) "グリッドから外す" else "グリッドに追加"
        if (!tab.pinned) items += "フォルダへ移動"
        if (!tab.pinned) items += "タブを閉じる"
        AlertDialog.Builder(this)
            .setTitle(tab.title.ifBlank { tab.url })
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "ストックする", "ストックを外す" -> togglePin(tab)
                    "グリッドに追加", "グリッドから外す" -> toggleFavorite(tab)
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
    // on the grid (MOVES: the tab leaves and lives on as a tile,
    // v22), on another row (reorder to that spot, taking that
    // row's side and folder — crossing between the shelf and the
    // flow moves the tab across), on a folder's header or body
    // (un-stock, into it, at its end), on the flow area
    // (un-stock, at the end).
    // Drop paths for a tile: on another tile (reorder within the
    // grid, v16), on an empty grid cell (to the grid's end, v22),
    // on the shelf (stocked: the tile is consumed and lives on
    // as a stocked tab), on the flow (MOVES: the tile leaves the
    // grid and opens as a new tab, v11).
    // Nothing is drawn on the drop target (v19): the carried
    // element's morph and its landing flight into the exact slot
    // are the whole expression.
    // Known limit: the ghost drag does not auto-scroll the flow
    // (the ItemTouchHelper drag does).

    private class DropZone(
        val rect: Rect,
        val kind: Int,
        val folder: FolderData?,
        val rowTab: TabData?,
        val view: View?,
        val favItem: FavoriteData? = null,
        // Folder zones only: the header's own rect, before [rect]
        // was stretched over the expanded folder's child rows for
        // hit-testing. The landing slot is computed from the
        // header, not from the stretched rect — feeding the
        // stretched rect to folderSlotRect counted the children
        // twice and landed the ghost below the folder (v21).
        val headerRect: Rect? = null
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

    private fun screenRect(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    // ---- Landing (v19) -----------------------------------------------------
    // A cross-area drop does not end at finger-release: the carried
    // ghost flies from the release point and shape into the exact
    // slot it will occupy (position and shape), and only then does
    // the state change + rebuild hand over to the real element,
    // which appears where the ghost came to rest. The thing being
    // carried is itself the landing expression — no frame is drawn
    // around the destination. While a landing runs, dragInProgress
    // stays true (rebuilds suspended, the ghost cannot be detached
    // by one) and a transparent blocker over the root eats touches,
    // so no second drag or double drop can start mid-flight.

    private var landingActive = false
    private var landingBlocker: View? = null

    private fun landGhost(
        ghost: MorphGhost,
        slot: Rect,
        targetMorph: Float,
        onLanded: () -> Unit
    ) {
        val startX = ghost.x
        val startY = ghost.y
        val startMorph = ghost.morphValue
        val targetX = (slot.left - dragRootX).toFloat()
        val targetY = (slot.top - dragRootY).toFloat()
        val dx = targetX - startX
        val dy = targetY - startY
        val distDp = sqrt(dx * dx + dy * dy) / resources.displayMetrics.density
        // Already there (adjacent reorder, sloppy release): hand
        // over at once rather than animating a few pixels.
        if (distDp < 24f && abs(targetMorph - startMorph) < 0.05f) {
            ghost.applyMorph(targetMorph)
            ghost.x = targetX
            ghost.y = targetY
            onLanded()
            return
        }
        landingActive = true
        val blocker = View(this).apply {
            setOnTouchListener { _, _ -> true }
            elevation = dpF(25)
        }
        landingBlocker = blocker
        root.addView(blocker, FrameLayout.LayoutParams(-1, -1))
        var done = false
        fun finish() {
            if (done) return
            done = true
            ghost.applyMorph(targetMorph)
            ghost.x = targetX
            ghost.y = targetY
            landingActive = false
            landingBlocker?.let { root.removeView(it) }
            landingBlocker = null
            onLanded()
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (170f + distDp * 0.35f).toLong().coerceIn(170L, 340L)
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                ghost.applyMorph(startMorph + (targetMorph - startMorph) * t)
                ghost.x = startX + dx * t
                ghost.y = startY + dy * t
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish()
                override fun onAnimationCancel(animation: Animator) = finish()
            })
        }
        animator.start()
        // Safety net: a stalled animator must not swallow the drop.
        root.postDelayed({ if (!done) animator.cancel() }, 1200)
    }

    /** The grid cell a tile at [index] occupies, in screen coords.
     *  Computed from the grid's own geometry (two per row, 11dp
     *  gaps, 64dp tiles), so it also names cells past the current
     *  last row — where a newly arrived tile lands before the
     *  rebuild grows the grid to hold it. */
    private fun gridSlotRect(index: Int): Rect? {
        if (!::favBox.isInitialized || favBox.width == 0) return null
        val r = screenRect(favBox)
        val tileW = (favBox.width - dp(11)) / 2
        val col = index % 2
        val row = index / 2
        val left = r.left + col * (tileW + dp(11))
        val top = r.top + row * (dp(64) + dp(11))
        return Rect(left, top, left + tileW, top + dp(64))
    }

    /** The shelf slot at [index] among the stocked rows. Works for
     *  an empty shelf too: its width is laid out even at height 0,
     *  and the first stocked row appears at its top. */
    private fun shelfSlotRect(index: Int): Rect? {
        if (!::pinnedBox.isInitialized || pinnedBox.width == 0) return null
        val r = screenRect(pinnedBox)
        val top = r.top + index * tabRowH
        return Rect(r.left, top, r.left + pinnedBox.width, top + tabRowH)
    }

    /** Where a tab appended to the end of the flow will sit: one
     *  past the current last list position, clamped into the
     *  visible list area (a long list's true end is below the
     *  fold; the ghost lands at the bottom edge instead of flying
     *  off-screen). Folder headers are shorter than rows, so with
     *  folders present this is an approximation — the clamp keeps
     *  it on the list either way. */
    private fun listEndSlotRect(): Rect? {
        if (!::tabScrollWrap.isInitialized || tabScrollWrap.width == 0) return null
        val wrap = screenRect(tabScrollWrap)
        val lm = tabRecycler.layoutManager as? LinearLayoutManager
        val first = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val firstView = if (first >= 0) lm?.findViewByPosition(first) else null
        val newPos = tabAdapter.items.size
        val top = when {
            // An empty flow's first row appears at the top of the
            // list area (v21); the bottom-edge fallback below
            // landed the ghost at the far end from the real row.
            newPos == 0 -> wrap.top
            firstView != null ->
                screenRect(firstView).top + (newPos - first) * tabRowH
            else -> wrap.bottom - tabRowH
        }
        val clamped = top.coerceIn(wrap.top, wrap.bottom - tabRowH)
        return Rect(wrap.left, clamped, wrap.left + wrap.width(), clamped + tabRowH)
    }

    /** The slot beside an anchor row: the anchor's own rect when
     *  landing before it (the anchor shifts down at rebuild), one
     *  row below it when landing after. Clamped into the list area
     *  when the anchor is a list row, so an after-the-last-row
     *  landing stays on screen. */
    private fun rowSlotRect(anchor: Rect, before: Boolean): Rect {
        val top = if (before) anchor.top else anchor.top + tabRowH
        val wrap = if (::tabScrollWrap.isInitialized) screenRect(tabScrollWrap) else null
        val clamped = if (wrap != null && anchor.centerY() in wrap.top..wrap.bottom) {
            top.coerceIn(wrap.top, wrap.bottom - tabRowH)
        } else {
            top
        }
        return Rect(anchor.left, clamped, anchor.right, clamped + tabRowH)
    }

    /** Where a tab filed into a folder lands: the end of the
     *  folder's visible children, or the header itself when the
     *  folder is collapsed (the row disappears into it). */
    private fun folderSlotRect(folder: FolderData, header: Rect): Rect {
        if (!folder.expanded) {
            return Rect(header.left, header.top, header.right, header.top + tabRowH)
        }
        val children = space.tabs.count { it.folderId == folder.id && !it.pinned }
        val top = header.bottom + children * tabRowH
        val wrap = if (::tabScrollWrap.isInitialized) screenRect(tabScrollWrap) else null
        val clamped = if (wrap != null) {
            top.coerceIn(wrap.top, wrap.bottom - tabRowH)
        } else {
            top
        }
        return Rect(header.left, clamped, header.right, clamped + tabRowH)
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
            text = tab.title.ifBlank { tab.url }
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
        inner.addView(TextView(this).apply {
            text = fav.name.ifBlank { Uri.parse(fav.url).host?.removePrefix("www.") ?: fav.url }
            textSize = 10.5f
            setTextColor(muted)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), dp(3), dp(6), 0)
        })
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

        /** Current morph value, for the landing animation's start. */
        val morphValue: Float get() = morph.coerceIn(0f, 1f)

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
        if (landingActive) return
        val wrap = face.parent as? View ?: return
        ghostDragActive = true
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
        positionDragGhost(downRawX, downRawY)
        wrap.alpha = 0.3f
        dragSource = wrap
        dragTab = tab
        dragFav = null
        dragZones = buildTabZones(tab)
        dragZone = null
    }

    private fun beginFavDrag(tile: View, fav: FavoriteData, downRawX: Float, downRawY: Float) {
        if (landingActive) return
        ghostDragActive = true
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
        positionDragGhost(downRawX, downRawY)
        tile.alpha = 0.3f
        dragSource = tile
        dragFav = fav
        dragTab = null
        dragZones = buildFavZones(fav)
        dragZone = null
    }

    /** Drop zones for a tile drag (v16): the other tiles (dropping
     *  on one reorders within the grid — this path did not exist
     *  before v16, so a tile could be picked up but had nowhere to
     *  land inside its own grid) and the grid's empty cells
     *  (dropping on one moves the tile to the end, v22), the shelf
     *  (dropping there stocks
     *  the tile), then the flow: its rows and folders are targets
     *  in their own right (v20 — a tile dropped into the flow takes
     *  the position it is dropped at, like every other drag; only
     *  the bare list area means the end), and the list area itself
     *  last. An empty shelf's zone is the divider strip above the
     *  list (shelfDropRect), never reaching into the first flow
     *  row. The shelf zone precedes the row zones so a drop on
     *  a stocked row reads as a shelf drop (stocking), never as a
     *  flow insertion. */
    private fun buildFavZones(dragged: FavoriteData): List<DropZone> {
        val zones = mutableListOf<DropZone>()
        for (i in 0 until favBox.childCount) {
            val rowBox = favBox.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until rowBox.childCount) {
                val v = rowBox.getChildAt(j)
                val f = v.tag as? FavoriteData
                if (f === dragged) continue
                // An occupied cell (favItem set) reorders beside
                // that tile; an EMPTY cell (favItem null — the
                // grid pads itself to at least 2x2) is the grid's
                // end: dropping there moves the tile to the last
                // place (v22). Until v21 an empty cell had no zone
                // at all, so a tile carried onto one flew home —
                // and a reorder whose target cell was empty read
                // as the reorder not working.
                zones += DropZone(screenRect(v), zoneTile, null, null, v, f)
            }
        }
        zones += DropZone(shelfDropRect(), zoneShelf, null, null, pinnedBox)
        // Flow rows before folders, as in buildTabZones, so a
        // folder's own child rows resolve to a position inside
        // that folder rather than its end.
        for (t in space.tabs) {
            if (t.pinned) continue
            val wrap = rowViewFor(t) ?: continue
            zones += DropZone(screenRect(wrap), zoneRow, null, t, wrap)
        }
        for (folder in space.folders) {
            folderZone(folder)?.let { zones += it }
        }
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

        tile.setOnLongClickListener {
            armed = true
            tile.scaleX = 1.03f; tile.scaleY = 1.03f
            true
        }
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
                        abs(dx) > dpF(10) || abs(dy) > dpF(10) -> {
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
        // Grid first: dropping a tab here moves it onto the grid
        // as a tile (v22).
        zones += DropZone(screenRect(favBox), zoneFav, null, null, favBox)
        // Rows before folders, so a folder's own child rows resolve
        // to a position inside that folder rather than its end. Both
        // areas' rows are targets (v16): a stocked tab dropped on a
        // list row leaves the shelf and takes that row's place, just
        // as a stocked tab dropped on a shelf row reorders there.
        for (t in space.tabs) {
            if (t.id == tab.id) continue
            val wrap = rowViewFor(t) ?: continue
            zones += DropZone(screenRect(wrap), zoneRow, null, t, wrap)
        }
        for (folder in space.folders) {
            folderZone(folder)?.let { zones += it }
        }
        // The list area itself last (its rect contains the rows
        // above): dropping a stocked tab here un-stocks it, at the
        // end of the list.
        zones += DropZone(screenRect(tabScrollWrap), zoneList, null, null, tabScrollWrap)
        return zones
    }

    /** The live row view for a tab, in whichever area currently
     *  shows it: the shelf wrap for a stocked tab, the
     *  RecyclerView's child for a flow tab. The tab's current area
     *  decides the source — never the registry alone, so a stale
     *  entry cannot stand in for the live row. */
    private fun rowViewFor(t: TabData): View? =
        if (t.pinned) tabRowWraps[t.id] else listRowView(t.id)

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

    /** The laid-out folder header for a folder, if it is currently
     *  on screen — found the same way as listRowView, by matching
     *  the holder's bound folder among the RecyclerView's live
     *  children (v21). The previous registry (folderHeaderViews,
     *  written at bind, never cleared) rotted under recycling: an
     *  off-screen folder's entry could point at a row since
     *  rebound to another folder, and its zone — built earlier in
     *  folder order — won the hit-test over the folder actually
     *  under the finger. Verifying at zone-build time against
     *  the live children cannot go stale, and an off-screen
     *  folder simply has no zone, as with off-screen rows. */
    private fun folderHeaderView(folderId: Long): View? {
        if (!::tabRecycler.isInitialized) return null
        for (i in 0 until tabRecycler.childCount) {
            val child = tabRecycler.getChildAt(i)
            val holder =
                tabRecycler.getChildViewHolder(child) as? FolderRowHolder ?: continue
            if (holder.folder?.id == folderId) return child
        }
        return null
    }

    /** A folder's drop zone: hit-tested over the header plus, when
     *  expanded, its visible child rows (dropping anywhere on the
     *  folder files at its end; the child rows' own zones precede
     *  this one, so a drop on a child still resolves beside that
     *  child). The header's own rect rides along separately for
     *  the landing slot — see DropZone.headerRect. */
    private fun folderZone(folder: FolderData): DropZone? {
        val header = folderHeaderView(folder.id) ?: return null
        val headerRect = screenRect(header)
        val r = Rect(headerRect)
        if (folder.expanded) {
            var bottom = r.bottom
            for (t in space.tabs) {
                if (t.folderId == folder.id && !t.pinned) {
                    rowViewFor(t)?.let { w ->
                        val wr = screenRect(w)
                        if (wr.bottom > bottom) bottom = wr.bottom
                    }
                }
            }
            r.bottom = bottom
        }
        return DropZone(r, zoneFolder, folder, null, header, headerRect = headerRect)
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
        if (landingActive) return
        positionDragGhost(rawX, rawY)
        updateDragZone(rawX, rawY)
    }

    /** Track the drop zone under the finger. Nothing is drawn on
     *  the target (v19): no accent frame, no fill. The carried
     *  element's shape says which area it is entering, and the
     *  landing flight into the exact slot is the confirmation. */
    private fun updateDragZone(rawX: Float, rawY: Float) {
        dragZone = dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }
    }

    private fun cleanupDragViews() {
        // The flag drops here, before the drop itself runs, so the
        // drop's own rebuild is not suspended by the guard. On a
        // landing path this runs inside the landed callback, after
        // landingActive has already dropped, so the guard is never
        // down while the ghost is still in flight.
        ghostDragActive = false
        dragGhost?.let { root.removeView(it) }
        dragGhost = null
        dragSource?.alpha = 1f
        dragSource = null
        dragTab = null
        dragFav = null
        dragZones = emptyList()
        dragZone = null
    }

    /** A cancelled drag flies home: the ghost returns to its
     *  source slot and shape, then the source view (held at reduced
     *  alpha) takes over again. No state changes. */
    private fun cancelDrag() {
        if (landingActive) return
        val ghost = dragGhost
        val source = dragSource
        if (ghost != null && source != null && source.isAttachedToWindow) {
            val homeMorph = if (dragFav != null) 1f else 0f
            landGhost(ghost, screenRect(source), homeMorph) { cleanupDragViews() }
        } else {
            cleanupDragViews()
        }
    }

    private fun zoneAt(rawX: Float, rawY: Float): DropZone? =
        dragZones.firstOrNull { it.rect.contains(rawX.toInt(), rawY.toInt()) }

    /** The slot a tab drop lands in, with the shape it lands as:
     *  the new (or already-existing) tile's grid cell as a tile,
     *  everywhere else as a row — beside the anchor row, at the
     *  folder's end, or at the end of the flow. */
    private fun tabDropSlot(tab: TabData, zone: DropZone, rawY: Float): Pair<Rect, Float>? =
        when (zone.kind) {
            zoneFav -> {
                val existing = space.favorites.indexOfFirst { it.url == tab.url }
                gridSlotRect(if (existing >= 0) existing else space.favorites.size)
                    ?.let { it to 1f }
            }
            zoneRow -> rowSlotRect(zone.rect, rawY < zone.rect.centerY()) to 0f
            zoneFolder -> zone.folder?.let {
                folderSlotRect(it, zone.headerRect ?: zone.rect) to 0f
            }
            zoneList -> listEndSlotRect()?.let { it to 0f }
            else -> null
        }

    /** The slot a tile drop lands in, with its landing shape: its
     *  new grid cell as a tile on a reorder, its stocked row's
     *  place on the shelf (an existing tab's place when stocking
     *  stocks that tab, the end of the shelf for a new one), or
     *  the place it was dropped at in the flow as a row — beside
     *  the anchor row, at a folder's end, or at the flow's end
     *  for the bare list area (v20). */
    private fun favDropSlot(
        fav: FavoriteData,
        zone: DropZone,
        rawX: Float,
        rawY: Float
    ): Pair<Rect, Float>? = when (zone.kind) {
        zoneTile -> {
            val anchor = zone.favItem
            if (anchor == null) {
                // Empty cell: the tile lands in the grid's last
                // cell — the place it occupies once the move to
                // the end has run (v22).
                gridSlotRect(space.favorites.size - 1)?.let { it to 1f }
            } else {
                // Simulate the reorder to name the final cell.
                val order = space.favorites.toMutableList()
                order.remove(fav)
                var insert = order.indexOf(anchor)
                if (insert < 0) insert = order.size
                else if (rawX >= zone.rect.centerX()) insert += 1
                gridSlotRect(insert)?.let { it to 1f }
            }
        }
        zoneShelf -> {
            val existing = space.tabs.firstOrNull { it.url == fav.url }
            val index = when {
                existing == null -> space.tabs.count { it.pinned }
                existing.pinned ->
                    space.tabs.filter { it.pinned }.indexOf(existing)
                else -> space.tabs.filter { it.pinned || it === existing }
                    .indexOf(existing)
            }
            shelfSlotRect(index.coerceAtLeast(0))?.let { it to 0f }
        }
        zoneRow -> rowSlotRect(zone.rect, rawY < zone.rect.centerY()) to 0f
        zoneFolder -> zone.folder?.let {
            folderSlotRect(it, zone.headerRect ?: zone.rect) to 0f
        }
        zoneList -> listEndSlotRect()?.let { it to 0f }
        else -> null
    }

    private fun endDrag(rawX: Float, rawY: Float, startRawX: Float, startRawY: Float) {
        if (landingActive) return
        val zone = zoneAt(rawX, rawY)
        val tab = dragTab
        val fav = dragFav
        val moved = abs(rawX - startRawX) > dpF(12) || abs(rawY - startRawY) > dpF(12)
        // A drop on a zone lands first (v19): the ghost flies into
        // the exact slot, then cleanup + the state change hand over
        // to the real element in the same frame. The semantics of
        // each path are unchanged; only the arrival is animated.
        fun landThen(slot: Pair<Rect, Float>?, execute: () -> Unit) {
            val ghost = dragGhost
            if (ghost != null && slot != null) {
                landGhost(ghost, slot.first, slot.second) {
                    cleanupDragViews()
                    execute()
                }
            } else {
                cleanupDragViews()
                execute()
            }
        }
        when {
            tab != null && zone != null ->
                landThen(tabDropSlot(tab, zone, rawY)) {
                    executeTabDrop(tab, zone, rawY)
                }
            fav != null && zone != null && zone.kind == zoneShelf -> {
                // Dropped on the shelf: the tile is stocked (v16).
                landThen(favDropSlot(fav, zone, rawX, rawY)) { executeTileToShelf(fav) }
            }
            fav != null && zone != null && zone.kind == zoneTile && zone.favItem != null -> {
                // Dropped on another tile: reorder within the grid
                // (v16; this drop target did not exist before).
                val anchor = zone.favItem
                landThen(favDropSlot(fav, zone, rawX, rawY)) {
                    executeTileReorder(fav, anchor, rawX, zone.rect)
                }
            }
            fav != null && zone != null && zone.kind == zoneTile -> {
                // Dropped on an empty grid cell: the tile takes
                // the grid's last place (v22, see buildFavZones).
                landThen(favDropSlot(fav, zone, rawX, rawY)) {
                    executeTileToEnd(fav)
                }
            }
            fav != null && zone != null -> {
                // Dropping a tile on the flow MOVES it (v11): the
                // favorite is consumed and lives on as a tab —
                // "put it back", the same shape as reopening an
                // archive entry. (It used to be copied, so the tile
                // stayed behind.) The reverse drop (tab → grid) is
                // a move too since v22: the tab leaves and lives on
                // as a tile. (Until v21 the tab stayed behind as a
                // registration — the drag system's one asymmetry,
                // removed when the user reversed that rule.) The
                // tab takes the position the tile was
                // dropped at (v20): on a row, beside that row; on a
                // folder, at its end; on the bare list area, at the
                // flow's end. The ghost lands in that exact slot
                // first; then the tab opens and the sidebar closes
                // over it, as before.
                landThen(favDropSlot(fav, zone, rawX, rawY)) {
                    executeTileToFlow(fav, zone, rawY)
                }
            }
            // Released (nearly) in place after a long-press: the menu
            // the long-press used to open directly.
            tab != null && !moved -> {
                cleanupDragViews()
                showTabMenu(tab)
            }
            fav != null && !moved -> {
                cleanupDragViews()
                showFavoriteMenu(fav)
            }
            // Released over nothing after travelling: fly home.
            moved -> cancelDrag()
            else -> cleanupDragViews()
        }
    }

    private fun executeTabDrop(tab: TabData, zone: DropZone, rawY: Float) {
        when (zone.kind) {
            zoneFav -> moveTabToGrid(tab)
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
            zoneRow -> {
                val anchor = zone.rowTab ?: return
                val before = rawY < zone.rect.centerY()
                val sp = space
                sp.tabs.remove(tab)
                // Crossing between the shelf and the list (v16): the
                // dragged tab takes the anchor row's side. Within the
                // shelf it stays stocked; landing on a list row
                // un-stocks it and it takes that row's folder.
                if (!anchor.pinned) tab.pinned = false
                if (!tab.pinned) tab.folderId = anchor.folderId
                val idx = sp.tabs.indexOf(anchor)
                if (idx < 0) sp.tabs += tab else sp.tabs.add(if (before) idx else idx + 1, tab)
                saveState()
                refreshSidebarDynamic()
            }
            zoneList -> {
                // Dropped on the list area but not on a row: a
                // stocked tab leaves the shelf, at the end (v16).
                if (tab.pinned) {
                    val sp = space
                    sp.tabs.remove(tab)
                    tab.pinned = false
                    tab.folderId = null
                    sp.tabs += tab
                    saveState()
                    refreshSidebarDynamic()
                }
            }
        }
    }

    /** Reorder within the grid (v16): the dragged tile takes the
     *  anchor tile's place, landing before or after it by which half
     *  of the anchor the finger was over. */
    private fun executeTileReorder(
        fav: FavoriteData,
        anchor: FavoriteData,
        rawX: Float,
        anchorRect: Rect
    ) {
        val sp = space
        if (fav === anchor) return
        if (!sp.favorites.remove(fav)) return
        var insert = sp.favorites.indexOf(anchor)
        if (insert < 0) {
            sp.favorites += fav
        } else {
            if (rawX >= anchorRect.centerX()) insert += 1
            sp.favorites.add(insert, fav)
        }
        saveState()
        refreshSidebarDynamic()
    }

    /** Move a tile to the end of the grid (v22): the drop an
     *  empty grid cell names. The padding cells are drawn places
     *  in the grid's geometry, so a tile carried onto one lands
     *  there — the last place — instead of flying home for want
     *  of a zone, as it did until v21. */
    private fun executeTileToEnd(fav: FavoriteData) {
        val sp = space
        if (!sp.favorites.remove(fav)) return
        sp.favorites += fav
        saveState()
        refreshSidebarDynamic()
    }

    /** Move a tile into the flow (v11; drop position, v20): the
     *  tile is consumed and a tab with its URL is created at the
     *  position the tile was dropped at — beside the anchor row
     *  (taking that row's folder), at a folder's end, or at the
     *  flow's end for the bare list area — and opened, as a tile
     *  dropped into the flow has always opened. A drop that
     *  resolves to a stocked row is a shelf drop, not this (the
     *  shelf zone precedes the row zones, so this is only a
     *  guard). Tap paths that create a tab name no position and
     *  take the head of the flow instead (insertNewTab); a drag
     *  always names its position. */
    private fun executeTileToFlow(fav: FavoriteData, zone: DropZone, rawY: Float) {
        if (zone.kind == zoneRow && zone.rowTab?.pinned == true) {
            executeTileToShelf(fav)
            return
        }
        val sp = space
        sp.favorites.remove(fav)
        val tab = TabData(state.newId(), fav.url, fav.name)
        when (zone.kind) {
            zoneRow -> {
                val anchor = zone.rowTab
                if (anchor == null) {
                    sp.tabs += tab
                } else {
                    tab.folderId = anchor.folderId
                    val idx = sp.tabs.indexOf(anchor)
                    if (idx < 0) sp.tabs += tab
                    else sp.tabs.add(if (rawY < zone.rect.centerY()) idx else idx + 1, tab)
                }
            }
            zoneFolder -> {
                tab.folderId = zone.folder?.id
                sp.tabs += tab
            }
            else -> sp.tabs += tab
        }
        sp.activeTabId = tab.id
        saveState()
        webView.loadUrl(tab.url)
        refreshSidebarDynamic()
        closeSidebar()
        animatePageFade()
    }

    /** Stock a tile (v16): the tile leaves the grid and lives on as
     *  a stocked tab — the same MOVE semantics as tile → list (the
     *  tile is consumed by the transformation), one shelf up. If a
     *  tab with the tile's URL already exists it is stocked in
     *  place; if it is already stocked, nothing happens and the tile
     *  stays. A newly created stocked tab does not take over the
     *  page — stocking is organising, not navigating. */
    private fun executeTileToShelf(fav: FavoriteData) {
        val sp = space
        val existing = sp.tabs.firstOrNull { it.url == fav.url }
        when {
            existing != null && existing.pinned -> Unit
            existing != null -> {
                existing.pinned = true
                existing.folderId = null
                sp.favorites.remove(fav)
            }
            else -> {
                val tab = TabData(state.newId(), fav.url, fav.name, pinned = true)
                sp.tabs += tab
                if (sp.activeTab() == null) sp.activeTabId = tab.id
                sp.favorites.remove(fav)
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
            openHistoryPage()
        } else {
            slideHistoryOut()
        }
    }

    /** The committed entrance, shared by the pill drag and the
     *  sidebar's own rightward swipe (v20): the page slides in
     *  from the left to rest. The direction language is one
     *  system — rightward on the page summons the sidebar,
     *  rightward on the sidebar brings the history page over it,
     *  each step going one layer deeper in the same direction. */
    private fun openHistoryPage() {
        historyOpen = true
        historyPage.animate().translationX(0f).setDuration(160).start()
    }

    /** The sidebar's rightward swipe, judged with the same shape
     *  as its leftward close: past 60dp and horizontally dominant.
     *  Prepares the page off-screen (as a pill drag's start does)
     *  and commits it in one motion — the swipe itself was the
     *  travel, so there is no finger left to track. */
    private fun swipeToHistory() {
        if (historyOpen) return
        beginHistoryDrag()
        openHistoryPage()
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

    /** Insert a newly created tab at the head of the flow (v20):
     *  a new tab appears at the TOP of the flow, where the eye
     *  starts — it is not appended at the bottom. The flow's
     *  display order is the folder groups first, then the unfiled
     *  tabs in state order, so the head of the flow is the slot of
     *  the first unpinned tab of the same filing (unfiled, or the
     *  same folder); with no such tab the new one is simply
     *  appended, being the only one of its kind. Every creation
     *  path goes through here — the New Tab button, the page
     *  swipe, a tile or a history / archive entry opened as a tab.
     *  Drag moves and reorders do NOT: they keep their
     *  drop-position semantics. */
    private fun insertNewTab(tab: TabData) {
        val tabs = space.tabs
        val idx = tabs.indexOfFirst { !it.pinned && it.folderId == tab.folderId }
        if (idx < 0) tabs += tab else tabs.add(idx, tab)
    }

    private fun addTab(folderId: Long? = null) {
        val tab = TabData(state.newId(), "https://example.com/", "Example Domain", folderId = folderId)
        insertNewTab(tab)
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
        insertNewTab(tab)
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

    /** Move a tab onto the grid (v22): the tab leaves the flow /
     *  the shelf and lives on as a tile. Until v21 this drop was a
     *  registration — the tile appeared and the tab stayed behind —
     *  but a drag carries the thing itself: what the hand moves
     *  must leave the place it was picked up from, the same rule
     *  the reverse trips (tile → flow, tile → shelf) have always
     *  had. The user reversed the registration rule; the ★ swipe
     *  BUTTON keeps its toggle semantics (toggleFavorite), being a
     *  button — a decided outcome is a button's nature, not a
     *  drag's. A tab whose URL already has a tile simply leaves:
     *  it merges into that tile. The removal itself — and the
     *  active tab's inheritance — is removeTab's, shared with
     *  close and archive. Both drag paths land here: the list
     *  drag in finishTabListDrag, the shelf drag in
     *  executeTabDrop. */
    private fun moveTabToGrid(tab: TabData) {
        val sp = space
        if (sp.favorites.none { it.url == tab.url }) {
            val host = Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
            sp.favorites += FavoriteData(tab.title.ifBlank { host }, tab.url)
        }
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
