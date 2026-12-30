package ai.muse.archproto

import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Arc 風コマンドバー（新規タブ／URL 検索オーバーレイ）のビュー参照・検索状態・
 * サジェスト非同期実行を一元管理する [OverlayPanel] コントローラ。
 */
internal class CommandBarController(private val activity: MainActivity) : OverlayPanel {
    lateinit var overlay: FrameLayout
    lateinit var card: LinearLayout
    lateinit var inputRow: LinearLayout
    lateinit var searchIcon: SearchIconView
    lateinit var modeChip: TextView
    lateinit var hintRow: TextView
    lateinit var input: EditText
    lateinit var clearBtn: TextView
    lateinit var resultsBox: LinearLayout
    lateinit var scroll: ScrollView

    var mode: CommandSearchMode = CommandSearchMode.NORMAL
    var updatingInput: Boolean = false
    var results: List<CommandResult> = emptyList()
    var suggestions: List<String> = emptyList()
    var suggestSeq: Int = 0
    val suggestHandler: Handler = Handler(Looper.getMainLooper())
    var suggestRunnable: Runnable? = null

    private var _suggestExecutor: ExecutorService? = null
    val suggestExecutor: ExecutorService
        get() = _suggestExecutor ?: Executors.newSingleThreadExecutor().also { _suggestExecutor = it }

    var visible: Boolean = false
    var originSpaceId: Long = -1L
    var originTabId: Long = -1L
    var originFavoriteTabId: Long = -1L

    fun attachTo(root: FrameLayout) {
        overlay = activity.buildCommandBarOverlay()
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
        activity.updateCommandBarInsets(topInset, bottomInset, imeInset)
    }

    override fun applyTheme(palette: ThemePalette) {
        activity.applyCommandBarTheme()
    }

    fun shutdown() {
        suggestSeq++
        suggestRunnable?.let { suggestHandler.removeCallbacks(it) }
        suggestRunnable = null
        _suggestExecutor?.shutdownNow()
        _suggestExecutor = null
    }
}

// CommandBar 拡張関数群のための内部委譲アクセサ（MainActivity 本体から22フィールドを除去）
internal var MainActivity.commandBarOverlay: FrameLayout
    get() = commandBar.overlay
    set(v) { commandBar.overlay = v }
internal var MainActivity.commandBarCard: LinearLayout
    get() = commandBar.card
    set(v) { commandBar.card = v }
internal var MainActivity.commandBarInputRow: LinearLayout
    get() = commandBar.inputRow
    set(v) { commandBar.inputRow = v }
internal var MainActivity.commandBarSearchIcon: SearchIconView
    get() = commandBar.searchIcon
    set(v) { commandBar.searchIcon = v }
internal var MainActivity.commandBarModeChip: TextView
    get() = commandBar.modeChip
    set(v) { commandBar.modeChip = v }
internal var MainActivity.commandBarHintRow: TextView
    get() = commandBar.hintRow
    set(v) { commandBar.hintRow = v }
internal var MainActivity.commandBarInput: EditText
    get() = commandBar.input
    set(v) { commandBar.input = v }
internal var MainActivity.commandBarClearBtn: TextView
    get() = commandBar.clearBtn
    set(v) { commandBar.clearBtn = v }
internal var MainActivity.commandBarResultsBox: LinearLayout
    get() = commandBar.resultsBox
    set(v) { commandBar.resultsBox = v }
internal var MainActivity.commandBarScroll: ScrollView
    get() = commandBar.scroll
    set(v) { commandBar.scroll = v }
internal var MainActivity.commandBarMode: CommandSearchMode
    get() = commandBar.mode
    set(v) { commandBar.mode = v }
internal var MainActivity.commandBarUpdatingInput: Boolean
    get() = commandBar.updatingInput
    set(v) { commandBar.updatingInput = v }
internal var MainActivity.commandBarResults: List<CommandResult>
    get() = commandBar.results
    set(v) { commandBar.results = v }
internal var MainActivity.commandBarSuggestions: List<String>
    get() = commandBar.suggestions
    set(v) { commandBar.suggestions = v }
internal var MainActivity.commandBarSuggestSeq: Int
    get() = commandBar.suggestSeq
    set(v) { commandBar.suggestSeq = v }
internal val MainActivity.commandBarSuggestHandler: Handler
    get() = commandBar.suggestHandler
internal var MainActivity.commandBarSuggestRunnable: Runnable?
    get() = commandBar.suggestRunnable
    set(v) { commandBar.suggestRunnable = v }
internal val MainActivity.commandBarSuggestExecutor: ExecutorService
    get() = commandBar.suggestExecutor
internal var MainActivity.commandBarOriginSpaceId: Long
    get() = commandBar.originSpaceId
    set(v) { commandBar.originSpaceId = v }
internal var MainActivity.commandBarOriginTabId: Long
    get() = commandBar.originTabId
    set(v) { commandBar.originTabId = v }
internal var MainActivity.commandBarOriginFavoriteTabId: Long
    get() = commandBar.originFavoriteTabId
    set(v) { commandBar.originFavoriteTabId = v }
