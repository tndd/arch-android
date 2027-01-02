package ai.muse.archproto

import android.animation.ValueAnimator
import android.animation.AnimatorListenerAdapter
import android.animation.Animator
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

internal enum class HistoryTabMode {
    HISTORY,
    ARCHIVE
}

// ---- History / Archive full-screen Timeline Library controller (#21) -------

internal class HistoryController(private val activity: MainActivity) : OverlayPanel {

    val page: LinearLayout
    private val searchRow: LinearLayout
    private lateinit var closeBtn: TextView
    private var searchIcon: SearchIconView
    private val searchEdit: EditText
    private val searchClearBtn: TextView
    private val headings: Map<HistoryTabMode, TextView>
    private val organizeBtn: TextView
    private val recycler: RecyclerView
    private val adapter: HistoryAdapter

    private val expandedShelves = mutableSetOf<HistoryTabMode>()
    private val expandedGroups = mutableSetOf<String>()
    private var query = ""
    private var mode = HistoryTabMode.HISTORY
    var isOpen = false
        private set

    init {
        page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(12))
            elevation = activity.dpF(12)
            visibility = View.GONE
        }
        installDismissSwipe(page, consumeDown = true)

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), activity.dp(2), activity.dp(2), activity.dp(12))
        }
        headings = HistoryTabMode.values().associateWith { tab ->
            TextView(activity).apply {
                text = if (tab == HistoryTabMode.HISTORY) "履歴" else "アーカイブ"
                minHeight = activity.dp(48)
                gravity = Gravity.CENTER
                setOnClickListener {
                    if (mode != tab) {
                        selectTab(tab)
                    }
                }
                header.addView(this, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = activity.dp(13) })
            }
        }
        header.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        organizeBtn = TextView(activity).apply {
            text = "整理"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.muted)
            gravity = Gravity.CENTER
            setPadding(activity.dp(12), activity.dp(6), activity.dp(12), activity.dp(6))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = activity.dp(8) }
            setOnClickListener { showOrganizeMenu() }
        }
        header.addView(organizeBtn)
        closeBtn = TextView(activity).apply {
            text = "›"
            contentDescription = "履歴を閉じる"
            textSize = 30f
            setTextColor(activity.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(46), activity.dp(46))
            setOnClickListener { hide() }
        }
        header.addView(closeBtn)
        page.addView(header)

        searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(12), 0, activity.dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(10) }
        }
        searchIcon = SearchIconView(activity, activity.themePalette.accentColor)
        searchRow.addView(searchIcon, LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply {
            rightMargin = activity.dp(8)
        })
        searchEdit = EditText(activity).apply {
            textSize = 14.5f
            setTextColor(activity.textMain)
            setHintTextColor(activity.muted)
            isSingleLine = true
            background = null
            setPadding(0, activity.dp(10), activity.dp(6), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val next = s?.toString()?.trim() ?: ""
                    searchClearBtn.visibility = if (next.isEmpty()) View.GONE else View.VISIBLE
                    if (next != query) {
                        query = next
                        refresh()
                    }
                }
            })
        }
        searchRow.addView(searchEdit)
        searchClearBtn = TextView(activity).apply {
            text = "✕"
            textSize = 13f
            setTextColor(activity.muted)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(activity.dp(32), activity.dp(32))
            setOnClickListener {
                searchEdit.setText("")
                activity.hideKeyboard()
            }
        }
        searchRow.addView(searchClearBtn)
        page.addView(searchRow)

        adapter = HistoryAdapter(
            activity,
            { url, title -> activity.addTabWithUrl(url, title) },
            ::restoreArchiveEntry,
            ::toggleArchiveHistoryEntry,
            ::deleteHistoryEntry,
            ::deleteArchiveEntry,
            ::showEntryContextMenu,
            ::deleteHistoryRecords,
            ::toggleGroup,
            ::showGroupMenu
        )
        recycler = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            adapter = this@HistoryController.adapter
        }
        installDismissSwipe(recycler, consumeDown = false)
        page.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))

        applyTheme(activity.themePalette)
    }

    fun attachTo(root: FrameLayout) {
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
    }

    override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
        page.setPadding(
            activity.dp(16),
            activity.dp(12) + topInset,
            activity.dp(16),
            activity.dp(10) + maxOf(bottomInset, imeInset)
        )
    }

    override fun applyTheme(palette: ThemePalette) {
        page.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.sidebarTop, palette.sidebarBottom)
        )
        organizeBtn.setTextColor(palette.textMuted)
        closeBtn.setTextColor(palette.textMuted)
        // 検索アイコンは色を後から変えられないので作り直す。
        val icon = SearchIconView(activity, palette.accentColor)
        searchRow.removeView(searchIcon)
        searchRow.addView(icon, 0, searchIcon.layoutParams)
        searchIcon = icon
        searchRow.background = activity.rounded(palette.commandBarCard, 13, palette.commandBarBorder, 1)
        searchEdit.setTextColor(palette.textMain)
        searchEdit.setHintTextColor(palette.textMuted)
        searchClearBtn.setTextColor(palette.textMuted)
        updateHeading()
        // 文字色は行を作る時に決まるため、使い回さずに作り直す。
        recycler.swapAdapter(adapter, true)
        recycler.recycledViewPool.clear()
    }

    private fun updateHeading() {
        val title = if (mode == HistoryTabMode.HISTORY) "履歴" else "アーカイブ"
        headings.forEach { (tab, view) ->
            val active = tab == mode
            view.isSelected = active
            view.textSize = if (active) 21f else 14f
            view.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            view.setTextColor(if (active) activity.textMain else activity.muted)
            val underline = GradientDrawable().apply {
                setColor(if (active) activity.themePalette.accentColor else android.graphics.Color.TRANSPARENT)
                setSize(activity.dp(22), activity.dp(3))
                cornerRadius = activity.dpF(2)
            }
            view.setCompoundDrawablesWithIntrinsicBounds(null, null, null, underline)
        }
        searchEdit.hint = title + "を検索"
    }

    private fun selectTab(tab: HistoryTabMode) {
        mode = tab
        refresh()
        recycler.scrollToPosition(0)
    }

    fun pageWidth(): Float =
        (if (page.width > 0) page.width else activity.resources.displayMetrics.widthPixels).toFloat()

    fun isShown(): Boolean = page.visibility == View.VISIBLE

    fun openAnimated() {
        page.animate().cancel()
        refresh()
        page.visibility = View.VISIBLE
        activity.hideKeyboard()
        page.translationX = -pageWidth()
        isOpen = true
        page.animate().translationX(0f).setDuration(200).start()
        activity.syncSystemBarAppearance(animate = true)
    }

    fun beginDrag() {
        page.animate().cancel()
        refresh()
        page.visibility = View.VISIBLE
        activity.hideKeyboard()
        page.translationX = -pageWidth()
    }

    fun applyDrag(dx: Float) {
        val w = pageWidth()
        page.translationX = (-w + dx).coerceIn(-w, 0f)
    }

    fun finishDrag(dx: Float, vx: Float = 0f) {
        val threshold = minOf(pageWidth() * 0.35f, activity.dpF(260))
        val commit = activity.shouldCommitSwipe(dx, vx, threshold)
        if (commit) {
            isOpen = true
            page.animate().translationX(0f).setDuration(160).start()
        } else {
            slideOut()
        }
    }

    fun slideOut() {
        isOpen = false
        page.animate().cancel()
        page.animate().translationX(-pageWidth()).setDuration(200)
            .withEndAction {
                page.visibility = View.GONE
                page.translationX = 0f
                activity.syncSystemBarAppearance(animate = true)
            }
            .start()
    }

    fun hide() {
        if (page.visibility != View.VISIBLE || !isOpen) return
        slideOut()
    }

    private fun installDismissSwipe(target: View, consumeDown: Boolean) {
        var downRawX = 0f
        var downRawY = 0f
        var swipeMode = HistoryDismissMode.UNDECIDED
        val velocity = HorizontalSwipeTracker()
        fun handle(ev: MotionEvent): Boolean {
            return when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    swipeMode = HistoryDismissMode.UNDECIDED
                    velocity.begin(ev)
                    consumeDown
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    velocity.release()
                    val wasDismissing = swipeMode == HistoryDismissMode.DISMISSING
                    if (wasDismissing) {
                        page.animate().translationX(0f).setDuration(150).start()
                    }
                    swipeMode = HistoryDismissMode.IGNORED
                    wasDismissing || consumeDown
                }
                MotionEvent.ACTION_MOVE -> {
                    velocity.track(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when (swipeMode) {
                        HistoryDismissMode.UNDECIDED -> when {
                            dx < -activity.dpF(GestureThresholds.SWIPE_SLOP_DP) &&
                                abs(dx) > abs(dy) * GestureThresholds.HORIZONTAL_DOMINANCE_RELAXED -> {
                                swipeMode = HistoryDismissMode.DISMISSING
                                activity.hideKeyboard()
                                page.animate().cancel()
                                page.translationX = dx.coerceIn(-pageWidth(), 0f)
                                true
                            }
                            abs(dy) > activity.dpF(GestureThresholds.VERTICAL_CANCEL_SLOP_DP) ||
                                dx > activity.dpF(GestureThresholds.VERTICAL_CANCEL_SLOP_DP) -> {
                                swipeMode = HistoryDismissMode.IGNORED
                                consumeDown
                            }
                            else -> consumeDown
                        }
                        HistoryDismissMode.DISMISSING -> {
                            page.translationX = dx.coerceIn(-pageWidth(), 0f)
                            true
                        }
                        HistoryDismissMode.IGNORED -> consumeDown
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val vx = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        velocity.finishAndGetXVelocity(ev)
                    } else {
                        velocity.release()
                        0f
                    }
                    val wasDismissing = swipeMode == HistoryDismissMode.DISMISSING
                    swipeMode = HistoryDismissMode.UNDECIDED
                    if (wasDismissing) {
                        val dx = if (ev.actionMasked == MotionEvent.ACTION_UP) ev.rawX - downRawX else 0f
                        val threshold = minOf(pageWidth() * 0.25f, activity.dpF(90))
                        val commit = activity.shouldCommitSwipe(-dx, -vx, threshold)
                        if (commit) {
                            slideOut()
                        } else {
                            page.animate().translationX(0f).setDuration(150).start()
                        }
                        true
                    } else consumeDown
                }
                else -> consumeDown
            }
        }
        // 履歴行の上は左スワイプ＝アーカイブを優先し、横スクロール可能な QuickShelf 上でも画面閉じを抑止する。
        if (target is RecyclerView) {
            target.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                private fun touchesSwipeableHistoryRow(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (mode != HistoryTabMode.HISTORY) return false
                    val child = rv.findChildViewUnder(e.x, e.y) as? android.view.ViewGroup ?: return false
                    return child.childCount >= 2 && child.getChildAt(1) is HistorySwipeRow
                }

                private fun containsScrollableHorizontalView(view: View, rawX: Float, rawY: Float): Boolean {
                    val loc = IntArray(2)
                    view.getLocationOnScreen(loc)
                    if (rawX < loc[0] || rawX > loc[0] + view.width ||
                        rawY < loc[1] || rawY > loc[1] + view.height
                    ) return false
                    if (view is android.widget.HorizontalScrollView &&
                        (view.canScrollHorizontally(1) || view.canScrollHorizontally(-1))
                    ) {
                        return true
                    }
                    if (view is android.view.ViewGroup) {
                        for (i in 0 until view.childCount) {
                            if (containsScrollableHorizontalView(view.getChildAt(i), rawX, rawY)) return true
                        }
                    }
                    return false
                }

                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        val child = rv.findChildViewUnder(e.x, e.y)
                        val ignoreForChild = touchesSwipeableHistoryRow(rv, e) ||
                            (child != null && containsScrollableHorizontalView(child, e.rawX, e.rawY))
                        if (ignoreForChild) {
                            swipeMode = HistoryDismissMode.IGNORED
                            velocity.release()
                            return false
                        }
                    }
                    if (swipeMode == HistoryDismissMode.IGNORED) return false
                    return handle(e)
                }

                override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
                    if (swipeMode != HistoryDismissMode.IGNORED) handle(e)
                }
            })
        } else {
            target.setOnTouchListener { _, event -> handle(event) }
        }
    }

    private fun showOrganizeMenu() {
        val isArchive = mode == HistoryTabMode.ARCHIVE
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (query.isEmpty()) {
            val name = if (isArchive) "最近アーカイブ" else "よく見るサイト"
            val expanded = mode in expandedShelves
            val label = if (expanded) "「$name」を隠す" else "「$name」を表示"
            actions += label to {
                if (expanded) expandedShelves.remove(mode) else expandedShelves.add(mode)
                refresh()
                recycler.scrollToPosition(0)
            }
        }
        if (!isArchive) {
            if (query.isNotEmpty()) {
                actions += "検索結果をすべて削除" to {
                    val q = query.lowercase(Locale.ROOT)
                    removeHistory({ "$it 件の履歴を削除しました" }) {
                        it.title.lowercase(Locale.ROOT).contains(q) || it.url.lowercase(Locale.ROOT).contains(q)
                    }
                }
            }
            actions += "今日の履歴を消去" to {
                val startOfDay = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                removeHistory({ "今日の履歴（$it 件）を消去しました" }) { it.time >= startOfDay }
            }
            actions += "すべての履歴を消去" to {
                removeHistory({ "すべての履歴を消去しました" }) { true }
            }
        } else {
            actions += "すべてのアーカイブを消去" to {
                val snapshot = activity.state.archive.toList()
                if (snapshot.isNotEmpty()) {
                    activity.state.archive.clear()
                    activity.saveState()
                    refresh()
                    activity.showUndoSnackbar("すべてのアーカイブを消去しました") {
                        activity.state.archive.addAll(snapshot)
                        activity.saveState()
                        refresh()
                    }
                }
            }
        }
        activity.showDarkMenuDialog(if (isArchive) "アーカイブを整理" else "履歴を整理", actions.map { it.first }) { idx ->
            actions[idx].second()
        }
    }

    private fun toggleArchiveHistoryEntry(url: String, title: String, time: Long) {
        val norm = normalizeComparableUrl(url)
        val existingIdx = activity.state.archive.indexOfFirst {
            normalizeComparableUrl(it.url) == norm
        }
        if (existingIdx >= 0) {
            val removed = activity.state.archive.removeAt(existingIdx)
            activity.saveState()
            refresh()
            activity.showUndoSnackbar("アーカイブを解除しました") {
                activity.state.archive.add(existingIdx.coerceIn(0, activity.state.archive.size), removed)
                activity.saveState()
                refresh()
            }
        } else {
            val ts = System.currentTimeMillis()
            val spaceId = activity.state.history.firstOrNull { it.url == url && it.time == time }?.spaceId ?: 0L
            activity.state.addArchive(title.ifBlank { url }, url, ts, spaceId)
            activity.saveState()
            refresh()
            activity.showUndoSnackbar("アーカイブに追加しました") {
                activity.state.archive.removeAll { it.url == url && it.time == ts }
                activity.saveState()
                refresh()
            }
        }
    }

    private fun removeHistory(
        message: (Int) -> String,
        matches: (HistoryEntry) -> Boolean
    ) {
        val state = activity.state
        val removed = state.removeHistoryEntries(matches)
        if (removed.isEmpty()) return
        activity.saveState()
        refresh()
        activity.showUndoSnackbar(message(removed.size)) {
            if (activity.state === state) {
                state.restoreHistoryEntries(removed)
                activity.saveState()
                refresh()
            }
        }
    }

    private fun deleteHistoryEntry(url: String, time: Long) {
        val entry = activity.state.history.firstOrNull { it.url == url && it.time == time } ?: return
        removeHistory({ "履歴を削除しました" }) { it === entry }
    }

    private fun deleteArchiveEntry(url: String, time: Long) {
        val idx = activity.state.archive.indexOfFirst { it.url == url && it.time == time }
        if (idx < 0) return
        val removed = activity.state.archive.removeAt(idx)
        activity.saveState()
        refresh()
        activity.showUndoSnackbar("アーカイブを削除しました") {
            activity.state.archive.add(idx.coerceIn(0, activity.state.archive.size), removed)
            activity.saveState()
            refresh()
        }
    }

    private fun restoreArchiveEntry(url: String, title: String, time: Long) {
        val idx = activity.state.archive.indexOfFirst { it.url == url && it.time == time }
        if (idx >= 0) {
            activity.state.archive.removeAt(idx)
            activity.saveState()
        }
        activity.addTabWithUrl(url, title)
    }

    private fun showEntryContextMenu(entry: HistoryTimelineBuilder.LibraryItem.TimelineEntry) {
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            (if (entry.isArchive) "タブとして復元" else "新しいタブで開く") to {
                if (entry.isArchive) restoreArchiveEntry(entry.url, entry.title, entry.time)
                else activity.addTabWithUrl(entry.url, entry.title)
            },
            "バックグラウンドで開く" to {
                activity.addBackgroundTabWithUrl(entry.url, entry.title)
            },
            "URL をコピー" to {
                activity.copyTextToClipboard("URL", entry.url)
            },
            "削除" to {
                when {
                    entry.isArchive -> deleteArchiveEntry(entry.url, entry.time)
                    entry.records.size > 1 -> deleteHistoryRecords(entry.records)
                    else -> deleteHistoryEntry(entry.url, entry.time)
                }
            }
        )
        val icons = listOf(MenuIcon.NEW_TAB, MenuIcon.BACKGROUND_TAB, MenuIcon.COPY, MenuIcon.DELETE)
        activity.showPointMenu(actions.mapIndexed { i, a -> PointMenuItem(a.first, icons[i], a.second) })
    }

    private var revealAnimator: ValueAnimator? = null

    /** まとまりの中の行は、高さを伸び縮みさせて出し入れする。線は行の配置に追従して切れない。 */
    private fun toggleGroup(key: String) {
        revealAnimator?.end()
        val opening = key !in expandedGroups
        if (opening) {
            expandedGroups.add(key)
            adapter.setReveal(recycler, key, 0f)
            refresh()
        }
        revealAnimator = ValueAnimator.ofFloat(if (opening) 0f else 1f, if (opening) 1f else 0f).apply {
            duration = GROUP_REVEAL_MS
            addUpdateListener { adapter.setReveal(recycler, key, it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    revealAnimator = null
                    if (!opening) expandedGroups.remove(key)
                    adapter.setReveal(recycler, null, 1f)
                    if (!opening) refresh()
                }
            })
            start()
        }
    }

    private fun showGroupMenu(group: HistoryTimelineBuilder.LibraryItem.DomainGroup) {
        val actions = listOf<Pair<String, () -> Unit>>(
            (if (group.expanded) "閉じる" else "開く") to { toggleGroup(group.itemKey) },
            "${group.records.size} 件を削除" to { deleteHistoryRecords(group.records) }
        )
        activity.showPointMenu(actions.map { PointMenuItem(it.first, run = it.second) })
    }

    private fun deleteHistoryRecords(records: List<HistoryTimelineBuilder.RecordKey>) {
        val keys = records.toHashSet()
        removeHistory({ "$it 件の履歴を削除しました" }) {
            HistoryTimelineBuilder.RecordKey(it.url, it.time) in keys
        }
    }

    fun refresh() {
        updateHeading()
        val isArchive = mode == HistoryTabMode.ARCHIVE
        val rawRecords = if (isArchive) {
            activity.state.archive.map {
                HistoryTimelineBuilder.RawRecord(
                    it.title, it.url, it.time, isArchive = true, isArchived = true, spaceId = it.spaceId
                )
            }
        } else {
            val archivedUrls = activity.state.archive.mapTo(HashSet()) { normalizeComparableUrl(it.url) }
            activity.state.history.map {
                val archived = normalizeComparableUrl(it.url) in archivedUrls
                HistoryTimelineBuilder.RawRecord(
                    it.title, it.url, it.time, isArchive = false, isArchived = archived, spaceId = it.spaceId
                )
            }
        }
        val favVer: (String) -> Int = { host ->
            if (activity.uiReady) activity.faviconCache.getVersion(host) else 0
        }
        val built = HistoryTimelineBuilder.build(
            records = rawRecords,
            showShelf = mode in expandedShelves,
            isArchive = isArchive,
            rawQuery = query,
            nowMillis = System.currentTimeMillis(),
            faviconVersionProvider = favVer,
            groupByHost = true,
            expandedGroups = expandedGroups
        )
        adapter.submit(built)
    }

}

// ---- MainActivity compatibility entry points -------------------------------

internal fun MainActivity.beginHistoryDrag() {
    if (uiReady) historyController.beginDrag()
}

internal fun MainActivity.applyHistoryDrag(dx: Float) {
    if (uiReady) historyController.applyDrag(dx)
}

internal fun MainActivity.finishHistoryDrag(dx: Float, vx: Float = 0f) {
    if (uiReady) historyController.finishDrag(dx, vx)
}

internal fun MainActivity.slideHistoryOut() {
    if (uiReady) historyController.slideOut()
}

internal fun MainActivity.hideHistoryPage() {
    if (uiReady) historyController.hide()
}

internal fun MainActivity.isHistoryPageShown(): Boolean =
    uiReady && historyController.isShown()

internal fun MainActivity.refreshHistoryPage() {
    if (uiReady) historyController.refresh()
}

private const val GROUP_REVEAL_MS = 130L
