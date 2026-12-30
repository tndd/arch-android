package ai.muse.archproto

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * Arch Android prototype.
 * A pooled system WebView with an Arc-style sidebar summoned by a rightward
 * horizontal swipe. Framework Views + RecyclerView + WebKit only.
 * State (spaces / tabs / pins / favorites / folders) is persisted as one
 * JSON file in the app's private storage via [StateStore].
 */
class MainActivity : Activity() {

    // Fixed semantic text & swipe-action colors (surface/accent colors come from ThemePalette)
    internal val textMain = Color.rgb(0xEC, 0xEE, 0xF6)
    internal val muted = Color.rgb(0xA3, 0xA8, 0xC2)
    internal val archiveRed = Color.rgb(0xE5, 0x48, 0x4D)
    internal val renameSlate = Color.rgb(0x5F, 0x6B, 0x7A)
    internal val pinBlue = Color.rgb(0x4A, 0x7C, 0xE8)
    internal val favGold = Color.rgb(0xE0, 0x9F, 0x3E)
    internal val tabRowH: Int get() = dp(TAB_ROW_HEIGHT_DP)

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    internal fun dpF(v: Int): Float = v * resources.displayMetrics.density

    internal fun rounded(
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeDp: Int = 2
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpF(radiusDp)
        if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
    }

    // ---- State & persistence ----------------------------------------------
    internal lateinit var state: BrowserState
    internal fun isStateInitialized(): Boolean = ::state.isInitialized
    internal lateinit var faviconCache: FaviconCache
    internal val space: SpaceData get() = state.currentSpace()
    private val stateStore: StateStore by lazy { StateStore(filesDir) }

    internal fun saveState(immediate: Boolean = false) {
        if (!::state.isInitialized) return
        stateStore.save(state, immediate)
    }

    // ---- Crash reporter (last resort, v12) --------------------------------
    internal val crashFile: File get() = File(filesDir, "arch-crash.txt")
    internal var crashReportShown = false

    // ---- Views & controllers ----------------------------------------------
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
    internal lateinit var addressRow: LinearLayout
    internal lateinit var addressSliderIcon: SliderIconView
    internal lateinit var sidebarDividerLine: View
    internal lateinit var addressEdit: EditText
    internal lateinit var favBox: LinearLayout
    internal lateinit var spaceContentBox: LinearLayout
    internal lateinit var spaceHeaderBox: LinearLayout
    internal lateinit var pinnedBox: LinearLayout
    internal lateinit var spaceIndicatorBox: LinearLayout
    internal lateinit var tabRecycler: RecyclerView
    internal lateinit var tabAdapter: TabListAdapter
    internal lateinit var tabScrollWrap: FrameLayout
    internal lateinit var settingsController: SettingsController
    internal lateinit var findInPageController: FindInPageController
    internal lateinit var historyController: HistoryController
    internal lateinit var navGestureController: NavigationGestureController
    internal val overlayPanels = mutableListOf<OverlayPanel>()

    internal var fileChooserCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    internal var fullscreenView: View? = null
    internal var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    internal val fileChooserReqCode = 1001
    internal val runtimePermissionQueue: RuntimePermissionQueue by lazy {
        RuntimePermissionQueue(
            isGranted = { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
            launchSystemRequest = { perms ->
                requestPermissions(perms, RUNTIME_PERMISSION_REQ_CODE)
            }
        )
    }
    internal val pendingBlobDownloads = LinkedHashMap<String, String>()
    internal var sheetPresenter: SheetPresenter? = null
    internal var snackbarPresenter: SnackbarPresenter? = null
    internal val activeSheetOverlay: FrameLayout?
        get() = sheetPresenter?.overlay
    internal var readerOverlay: View? = null
    internal var readerWebView: WebView? = null
    internal var lastTopInset = 0
    internal var lastBottomInset = 0
    internal var lastImeInset = 0
    internal var openSwipeView: View? = null

    // Arc-style Command Bar overlay (shown for arch://newtab tabs)
    internal lateinit var commandBarOverlay: FrameLayout
    internal lateinit var commandBarCard: LinearLayout
    internal lateinit var commandBarInputRow: LinearLayout
    internal lateinit var commandBarSearchIcon: SearchIconView
    internal lateinit var commandBarInput: EditText
    internal lateinit var commandBarClearBtn: TextView
    internal lateinit var commandBarResultsBox: LinearLayout
    internal lateinit var commandBarScroll: ScrollView
    internal var commandBarResults: List<CommandResult> = emptyList()
    internal var commandBarSuggestions: List<String> = emptyList()
    internal var commandBarSuggestSeq = 0
    internal val commandBarSuggestHandler = Handler(Looper.getMainLooper())
    internal var commandBarSuggestRunnable: Runnable? = null
    internal val commandBarSuggestExecutor = Executors.newSingleThreadExecutor()
    internal var commandBarVisible = false
    internal var commandBarOriginSpaceId: Long = -1L
    internal var commandBarOriginTabId: Long = -1L
    internal var commandBarOriginFavoriteTabId: Long = -1L

    // Shared UI/gesture fields accessed by MainActivity extension files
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
    internal var newPagePreview: View? = null
    internal var pageAnimBusy = false
    internal var swipeGuardId = -1L
    internal var swipeGuardUrl: String? = null
    internal var suppressNextHistory = false
    internal var navSnapshotView: ImageView? = null
    internal var pullRefreshGeneration = 0
    internal var spaceChevronView: ChevronIconView? = null
    internal var stockExpanded = true
    internal var stockToggleAnimator: android.animation.ValueAnimator? = null
    internal var lastTouchRawX = 0f
    internal var lastTouchRawY = 0f
    internal var activeRowTouchCount = 0
    internal var sidebarRefreshDeferred = false
    internal val dragInProgress: Boolean get() = drag.ghostDragActive
    internal val sidebarInteractionBusy: Boolean get() = dragInProgress || activeRowTouchCount > 0

    private var startupCheckedInCreate = false
    private var pendingViewIntent = false
    private var notifPermissionRequested = false
    private var backInvokedCallback: Any? = null
    private var stopped = false
    private var stopOnPipDismiss: (() -> Unit)? = null
    private var lastAutoEnterEnabled = false
    private var mediaCommandListener: ((String) -> Unit)? = null

    // Lateinit readiness accessors for Kotlin extension files in this package
    internal fun isWebViewInitialized(): Boolean = ::webView.isInitialized
    internal fun isWebViewManagerInitialized(): Boolean = ::webViewManager.isInitialized
    internal fun isFindInPageInitialized(): Boolean = ::findInPageController.isInitialized
    internal fun isSettingsControllerInitialized(): Boolean = ::settingsController.isInitialized
    internal fun isHistoryControllerInitialized(): Boolean = ::historyController.isInitialized
    internal fun isNavGestureControllerInitialized(): Boolean = ::navGestureController.isInitialized
    internal fun isCommandBarOverlayInitialized(): Boolean = ::commandBarOverlay.isInitialized
    internal fun isCommandBarInputRowInitialized(): Boolean = ::commandBarInputRow.isInitialized
    internal fun isCommandBarResultsBoxInitialized(): Boolean = ::commandBarResultsBox.isInitialized
    internal fun isFavBoxInitialized(): Boolean = ::favBox.isInitialized
    internal fun isWebContainerInitialized(): Boolean = ::webContainer.isInitialized
    internal fun isPullRefreshInitialized(): Boolean = ::pullRefreshBadge.isInitialized
    internal fun isPinnedBoxInitialized(): Boolean = ::pinnedBox.isInitialized
    internal fun isTabRecyclerInitialized(): Boolean = ::tabRecycler.isInitialized
    internal fun isTabScrollWrapInitialized(): Boolean = ::tabScrollWrap.isInitialized
    internal fun isSidebarInitialized(): Boolean = ::sidebar.isInitialized
    internal fun isSidebarPinInitialized(): Boolean = ::sidebarPinBtn.isInitialized && ::sidebarPinIcon.isInitialized
    internal fun isAddressRowInitialized(): Boolean = ::addressRow.isInitialized && ::addressSliderIcon.isInitialized
    internal fun isSidebarDividerInitialized(): Boolean = ::sidebarDividerLine.isInitialized
    internal fun isCommandBarSearchIconInitialized(): Boolean = ::commandBarSearchIcon.isInitialized
    internal fun isPageProgressBarInitialized(): Boolean = ::pageProgressBar.isInitialized
    internal fun isSpaceIndicatorBoxInitialized(): Boolean = ::spaceIndicatorBox.isInitialized
    internal fun isSpaceContentBoxInitialized(): Boolean = ::spaceContentBox.isInitialized
    internal fun isFaviconCacheInitialized(): Boolean = ::faviconCache.isInitialized
    internal fun isAddressEditInitialized(): Boolean = ::addressEdit.isInitialized

    internal fun ensureNotificationPermissionForMedia() {
        if (notifPermissionRequested || Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        notifPermissionRequested = true
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1002)
    }

    internal fun stopBackgroundMedia() {
        if (::webViewManager.isInitialized) webViewManager.stopBackgroundMedia()
    }

    internal fun applyBackgroundPlaybackSetting(enabled: Boolean) {
        if (::webViewManager.isInitialized) webViewManager.applyBackgroundPlaybackSetting(enabled)
    }

    internal fun buildPipParams(): PictureInPictureParams {
        val (w, h) = if (::webViewManager.isInitialized) {
            webViewManager.activeVideoAspectRatioPair()
        } else 16 to 9
        val playing = ::webViewManager.isInitialized && webViewManager.isActiveMediaPlayingNow()
        val actions = listOf(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_pip_audio),
                "音声のみ",
                "動画を隠して音声のみ再生",
                MediaPlaybackService.actionPendingIntent(this, MediaPlaybackService.ACTION_PIP_AUDIO, 11)
            ),
            RemoteAction(
                Icon.createWithResource(
                    this,
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                ),
                if (playing) "一時停止" else "再生",
                if (playing) "一時停止" else "再生",
                MediaPlaybackService.actionPendingIntent(this, MediaPlaybackService.ACTION_TOGGLE, 12)
            ),
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_next),
                "進む",
                "次の動画または10秒進む",
                MediaPlaybackService.actionPendingIntent(this, MediaPlaybackService.ACTION_NEXT, 13)
            )
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(w, h))
            .setActions(actions)
        if (::webViewManager.isInitialized && fullscreenView == null) {
            webViewManager.pipSourceRect()?.let { builder.setSourceRectHint(it) }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            builder.setCloseAction(RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "閉じる", "再生を停止して閉じる",
                MediaPlaybackService.actionPendingIntent(this, MediaPlaybackService.ACTION_PIP_CLOSE, 14)
            ))
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val canAutoPip = uiReady && ::webViewManager.isInitialized && webViewManager.canEnterPip()
            builder.setAutoEnterEnabled(canAutoPip)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    internal fun updatePipParams() {
        if (!uiReady || isDestroyed || isFinishing) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val canAutoPip = ::webViewManager.isInitialized && webViewManager.canEnterPip()
        try {
            setPictureInPictureParams(buildPipParams())
            if (Build.VERSION.SDK_INT >= 31) {
                if (lastAutoEnterEnabled != canAutoPip) {
                    val detail = if (::webViewManager.isInitialized) webViewManager.pipDebugState() else "uninitialized"
                    Log.d("ArchPip", "updatePipParams autoEnter=$canAutoPip $detail")
                }
                lastAutoEnterEnabled = canAutoPip
            }
        } catch (e: Exception) {
            lastAutoEnterEnabled = false
            Log.w("ArchPip", "updatePipParams failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    internal fun syncActiveTabPipState(forceReportMedia: Boolean = false) {
        if (::webViewManager.isInitialized) {
            webViewManager.syncActiveTabPipState(forceReportMedia)
        } else {
            updatePipParams()
        }
    }

    internal fun enterPipModeIfVideoPlaying(): Boolean {
        if (!uiReady || !::webViewManager.isInitialized || isInPictureInPictureMode) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        if (!webViewManager.canEnterPip()) {
            Log.d("ArchPip", "enterPip skipped: ${webViewManager.pipDebugState()}")
            return false
        }
        return try {
            // 縮小中は sourceRectHint の元位置に映像を残す。中央配置は PiP 移行完了時に行う。
            // ただし縮小直前の一時停止誤発火だけは CSS を触らずに保護する。
            webViewManager.preparePipEnter()
            val entered = enterPictureInPictureMode(buildPipParams())
            if (!entered) webViewManager.setPipVideoPresentation(false)
            Log.d("ArchPip", "enterPip result=$entered ${webViewManager.pipDebugState()}")
            entered
        } catch (e: Exception) {
            webViewManager.setPipVideoPresentation(false)
            Log.w("ArchPip", "enterPip exception: ${e.javaClass.simpleName}: ${e.message} ${webViewManager.pipDebugState()}")
            false
        }
    }

    private fun dispatchMediaCommand(cmd: String) {
        if (!::webViewManager.isInitialized) return
        when (cmd) {
            "pipAudio" -> if (isInPictureInPictureMode) {
                // タスクを背面に移し、再生中の WebView と通知を維持する。
                val stop = stopOnPipDismiss
                stopOnPipDismiss = null
                if (!moveTaskToBack(true)) stopOnPipDismiss = stop
            }
            "pipClose" -> if (isInPictureInPictureMode) {
                stopOnPipDismiss?.invoke()
                stopOnPipDismiss = null
                finish()
            }
            else -> webViewManager.dispatchMediaCommand(cmd)
        }
    }

    // ---- Lifecycle --------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            val cb = object : android.window.OnBackAnimationCallback {
                override fun onBackStarted(backEvent: android.window.BackEvent) {
                    if (!uiReady || !isStateInitialized() || !isNavGestureControllerInitialized()) return
                    val isRightEdge = backEvent.swipeEdge == android.window.BackEvent.EDGE_RIGHT
                    val dir = NavGestureDecision.resolveDirection(
                        isRightEdge = isRightEdge,
                        rightEdgeForwardEnabled = state.rightEdgeForwardGesture,
                        canGoBack = isWebViewInitialized() && !commandBarVisible && webView.canGoBack(),
                        canGoForward = isWebViewInitialized() && !commandBarVisible && webView.canGoForward(),
                        hasBlockingOverlay = hasBlockingOverlayForNavGesture()
                    )
                    if (dir != null) {
                        navGestureController.beginPeek(dir)
                    }
                }

                override fun onBackProgressed(backEvent: android.window.BackEvent) {
                    if (isNavGestureControllerInitialized() && navGestureController.isPeeking) {
                        navGestureController.updatePeek(backEvent.progress)
                    }
                }

                override fun onBackCancelled() {
                    if (isNavGestureControllerInitialized() && navGestureController.isPeeking) {
                        navGestureController.cancelPeek()
                    }
                }

                override fun onBackInvoked() {
                    if (isNavGestureControllerInitialized() && navGestureController.isPeeking) {
                        navGestureController.commitPeek()
                        return
                    }
                    if (!handleBackAction()) finish()
                }
            }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        } else if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback {
                if (!handleBackAction()) finish()
            }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        }
        CrashReporter.install(crashFile)
        val pendingCrash = CrashReporter.readPending(crashFile)
        if (pendingCrash != null) {
            showCrashReportScreen(pendingCrash) { startApp() }
            return
        }
        startApp()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startApp() {
        state = stateStore.load(seedForTest = intent?.getBooleanExtra(EXTRA_SEED_FOR_TEST, false) == true)
        faviconCache = FaviconCache(this)
        val listener: (String) -> Unit = { cmd -> runOnUiThread { dispatchMediaCommand(cmd) } }
        mediaCommandListener = listener
        MediaPlaybackService.commandListener = listener

        val initialPalette = themePalette
        root = FrameLayout(this).apply { setBackgroundColor(initialPalette.sidebarBottom) }

        webContainer = FrameLayout(this).apply { setBackgroundColor(initialPalette.sidebarBottom) }
        root.addView(webContainer, FrameLayout.LayoutParams(-1, -1))
        navGestureController = NavigationGestureController(this, webContainer)
        webViewManager = WebViewPoolManager(this, webContainer)
        pageProgressBar = View(this).apply {
            setBackgroundColor(initialPalette.progressBarColor)
            pivotX = 0f
            scaleX = 0f
            alpha = 0f
            elevation = dpF(4)
        }
        webContainer.addView(pageProgressBar, FrameLayout.LayoutParams(-1, dp(3)))
        pullRefreshIcon = IOSRefreshSpinnerView(this, muted, initialPalette.accentColor)
        pullRefreshBadge = FrameLayout(this).apply {
            background = rounded(
                initialPalette.tileSelectedBg,
                20,
                ThemePaletteFactory.withAlpha(initialPalette.accentColor, 0x60),
                1
            )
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

        scrim = View(this).apply {
            setBackgroundColor(Color.argb(0x8C, 10, 11, 26))
            visibility = View.GONE
            setOnClickListener { closeSidebar() }
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        sidebar = buildSidebar()
        sidebarWidth = computeSidebarWidth()
        root.addView(sidebar, FrameLayout.LayoutParams(sidebarWidth, -1))
        sidebar.translationX = -sidebarWidth.toFloat()

        settingsController = SettingsController(this)
        settingsController.attachTo(root)
        overlayPanels += settingsController

        historyController = HistoryController(this)
        historyController.attachTo(root)
        overlayPanels += historyController

        sheetPresenter = SheetPresenter(this).also { overlayPanels += it }
        snackbarPresenter = SnackbarPresenter(this).also { overlayPanels += it }

        setContentView(root)
        setupEdgeToEdge()
        uiReady = true
        runAutoCloseTabs()
        applyDarkMode()
        val isViewIntent = intent?.action == Intent.ACTION_VIEW
        startupCheckedInCreate = true
        val hasPriorSession = stateStore.loadedFromDisk || state.lastPausedAt > 0L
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_VIEW) {
            pendingViewIntent = true
        }
        if (uiReady) handleIncomingIntent(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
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
                if (resultCode == RESULT_OK) data?.data?.let { exportStateToUri(it) }
            }
            IMPORT_STATE_REQ_CODE -> {
                if (resultCode == RESULT_OK) data?.data?.let { importStateFromUri(it) }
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
            val allGranted = grantResults.isNotEmpty() &&
                grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            runtimePermissionQueue.onSystemResult(allGranted)
        } else if (requestCode == 1002) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted && ::webViewManager.isInitialized) {
                webViewManager.repostMediaNotificationIfActive()
            }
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
        stateStore.flushAndShutdown(if (::state.isInitialized) state else null)
        if (::faviconCache.isInitialized) faviconCache.shutdown()
        if (MediaPlaybackService.commandListener === mediaCommandListener) {
            MediaPlaybackService.commandListener = null
            MediaPlaybackService.stop(this)
        }
        mediaCommandListener = null
        commandBarSuggestRunnable?.let { commandBarSuggestHandler.removeCallbacks(it) }
        commandBarSuggestExecutor.shutdownNow()
        hideReaderMode()
        if (::navGestureController.isInitialized) navGestureController.clearAll()
        if (::webViewManager.isInitialized) webViewManager.destroyAll()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        stopped = false
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        stopDismissedPip()
    }

    // システムの × が setCloseAction を経由せず直接小窓を閉じる端末もある。
    // 停止と PiP 離脱の両方を確認する。画面消灯や最大化だけでは止めない。
    private fun stopDismissedPip() {
        if (stopped && !isInPictureInPictureMode && !isChangingConfigurations) {
            stopOnPipDismiss?.invoke()
            stopOnPipDismiss = null
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isInPictureInPictureMode) stopOnPipDismiss = null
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

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!uiReady || !isStateInitialized() || !state.backgroundPlayback) return
        // Android 12 以降で autoEnterEnabled が反映済みなら OS の自動移行に任せて競合を避ける。
        val relyOnAutoEnter = Build.VERSION.SDK_INT >= 31 && lastAutoEnterEnabled
        Log.d("ArchPip", "onUserLeaveHint relyOnAutoEnter=$relyOnAutoEnter inPip=$isInPictureInPictureMode")
        if (!relyOnAutoEnter) {
            enterPipModeIfVideoPlaying()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!uiReady) return
        Log.d("ArchPip", "onPipModeChanged=$isInPictureInPictureMode stopped=$stopped")
        if (isInPictureInPictureMode) {
            if (sidebarOpen && !isTwoPaneActive) closeSidebar()
            dismissActiveSheet()
            hideSettingsPage()
            hideHistoryPage()
            hideFindInPage()
            if (isPageProgressBarInitialized()) pageProgressBar.visibility = View.GONE
            if (isWebContainerInitialized()) webContainer.setPadding(0, 0, 0, 0)
            if (::webViewManager.isInitialized) {
                if (fullscreenView == null) webViewManager.setPipVideoPresentation(true)
                stopOnPipDismiss = webViewManager.pipStopAction()
            }
        } else {
            if (isStateInitialized()) {
                state.lastPausedAt = System.currentTimeMillis()
            }
            if (::webViewManager.isInitialized) {
                webViewManager.setPipVideoPresentation(false, restoringAfterStop = stopped)
            }
            if (isPageProgressBarInitialized()) pageProgressBar.visibility = View.VISIBLE
            if (isWebContainerInitialized()) webContainer.setPadding(0, lastTopInset, 0, lastBottomInset)
            if (isWebViewInitialized()) webView.requestLayout()
            applyTwoPaneLayout()
            stopDismissedPip()
            updatePipParams()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::sidebar.isInitialized) return
        applyTwoPaneLayout()
    }

    private fun hasBlockingOverlayForNavGesture(): Boolean =
        crashReportShown ||
            fullscreenView != null ||
            activeSheetOverlay != null ||
            isSettingsPageShown() ||
            isHistoryPageShown() ||
            isFindInPageShown() ||
            isReaderModeShown() ||
            (sidebarOpen && !isTwoPaneActive) ||
            commandBarVisible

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
