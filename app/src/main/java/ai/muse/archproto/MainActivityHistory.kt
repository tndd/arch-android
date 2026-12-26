package ai.muse.archproto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

internal enum class HistoryTabMode {
    HISTORY,
    ARCHIVE
}

/**
 * Draws the vertical timeline rail and session dot for a library row.
 * - [TimelineLineStyle.SOLID]: continuous session (< 1 hour apart, even across midnight)
 * - [TimelineLineStyle.DASHED]: same-day session break (>= 1 hour apart)
 * - [TimelineLineStyle.NONE]: disconnected across days (>= 1 hour apart) or timeline edge
 */
internal class TimelineRailView(context: Context) : View(context) {
    var topLine: TimelineLineStyle = TimelineLineStyle.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var bottomLine: TimelineLineStyle = TimelineLineStyle.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var accentColor: Int = Color.rgb(0x5B, 0x8C, 0xFF)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var topContentOffsetPx: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(3.2f * density, 3.8f * density), 0f)
    }
    private val linePath = Path()
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun drawSegment(canvas: Canvas, style: TimelineLineStyle, cx: Float, y0: Float, y1: Float) {
        if (style == TimelineLineStyle.NONE || y1 <= y0) return
        linePath.reset()
        linePath.moveTo(cx, y0)
        linePath.lineTo(cx, y1)
        when (style) {
            TimelineLineStyle.SOLID -> {
                solidPaint.color = ThemePaletteFactory.withAlpha(accentColor, 0x62)
                canvas.drawPath(linePath, solidPaint)
            }
            TimelineLineStyle.DASHED -> {
                dashedPaint.color = ThemePaletteFactory.withAlpha(accentColor, 0x4E)
                canvas.drawPath(linePath, dashedPaint)
            }
            TimelineLineStyle.NONE -> Unit
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val h = height.toFloat()
        // Center the dot vertically on the card body (accounting for extra session-break top spacing).
        val cy = topContentOffsetPx + (h - topContentOffsetPx) / 2f
        val dotR = 3.8f * density
        val glowR = 7.2f * density
        val gap = 2.8f * density

        drawSegment(canvas, topLine, cx, 0f, cy - dotR - gap)
        drawSegment(canvas, bottomLine, cx, cy + dotR + gap, h)

        val isolated = topLine == TimelineLineStyle.NONE && bottomLine == TimelineLineStyle.NONE
        glowPaint.color = ThemePaletteFactory.withAlpha(accentColor, if (isolated) 0x26 else 0x38)
        dotPaint.color = if (isolated) {
            ThemePaletteFactory.withAlpha(accentColor, 0xCC)
        } else {
            accentColor
        }
        canvas.drawCircle(cx, cy, glowR, glowPaint)
        canvas.drawCircle(cx, cy, dotR, dotPaint)
    }
}

/**
 * Left-aligned rail column for a [HistoryTimelineBuilder.LibraryItem.DateHeader].
 * Draws a continuous vertical rail straight past the shifted date pill whenever
 * a browsing session crosses midnight (< 1 hour between entries across days).
 */
internal class TimelineDateRailView(context: Context) : View(context) {
    var passThroughLine: TimelineLineStyle = TimelineLineStyle.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var accentColor: Int = Color.rgb(0x5B, 0x8C, 0xFF)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.BUTT
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (passThroughLine != TimelineLineStyle.SOLID) return
        val cx = width / 2f
        solidPaint.color = ThemePaletteFactory.withAlpha(accentColor, 0x62)
        canvas.drawLine(cx, 0f, cx, height.toFloat(), solidPaint)
    }
}

// ---- History / Archive full-screen Timeline Library controller (#21) -------

internal class HistoryController(private val activity: MainActivity) : OverlayPanel {

    val page: LinearLayout
    private val searchRow: LinearLayout
    private val searchIcon: SearchIconView
    private val searchEdit: EditText
    private val searchClearBtn: TextView
    private val switchRow: LinearLayout
    private val tabHistoryWrap: LinearLayout
    private val tabHistoryLabel: TextView
    private val tabHistoryBadge: TextView
    private val tabArchiveWrap: LinearLayout
    private val tabArchiveLabel: TextView
    private val tabArchiveBadge: TextView
    private val organizeBtn: TextView
    private val recycler: RecyclerView
    private val adapter: LibraryAdapter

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
        header.addView(TextView(activity).apply {
            text = "ライブラリ"
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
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
        header.addView(activity.navButton("›") { hide() })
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
            hint = "履歴・アーカイブを検索..."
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

        switchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(10) }
        }
        fun buildTabPill(label: String, onClick: () -> Unit): Triple<LinearLayout, TextView, TextView> {
            val pill = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(8))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { onClick() }
            }
            val tv = TextView(activity).apply {
                text = label
                textSize = 13.5f
            }
            val badge = TextView(activity).apply {
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(activity.dp(6), activity.dp(1), activity.dp(6), activity.dp(1))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = activity.dp(6) }
            }
            pill.addView(tv)
            pill.addView(badge)
            return Triple(pill, tv, badge)
        }
        val (hWrap, hLbl, hBdg) = buildTabPill("履歴") {
            if (mode != HistoryTabMode.HISTORY) {
                mode = HistoryTabMode.HISTORY
                refresh()
            }
        }
        val (aWrap, aLbl, aBdg) = buildTabPill("アーカイブ") {
            if (mode != HistoryTabMode.ARCHIVE) {
                mode = HistoryTabMode.ARCHIVE
                refresh()
            }
        }
        tabHistoryWrap = hWrap; tabHistoryLabel = hLbl; tabHistoryBadge = hBdg
        tabArchiveWrap = aWrap; tabArchiveLabel = aLbl; tabArchiveBadge = aBdg
        switchRow.addView(tabHistoryWrap)
        switchRow.addView(tabArchiveWrap)
        page.addView(switchRow)

        adapter = LibraryAdapter()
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
            activity.dp(10) + bottomInset
        )
    }

    override fun applyTheme(palette: ThemePalette) {
        page.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.sidebarTop, palette.sidebarBottom)
        )
        organizeBtn.background = activity.rounded(
            ThemePaletteFactory.withAlpha(palette.tileBg, 0x66),
            10
        )
        searchRow.background = activity.rounded(palette.commandBarCard, 13, palette.commandBarBorder, 1)
        switchRow.background = activity.rounded(
            ThemePaletteFactory.withAlpha(palette.commandBarCard, 0xCC),
            12
        )
        updateTabChrome(palette)
        if (isShown()) {
            adapter.notifyDataSetChanged()
        }
    }

    private fun updateTabChrome(palette: ThemePalette) {
        val isHistory = mode == HistoryTabMode.HISTORY
        val selBg = activity.rounded(palette.tileSelectedBg, 9)
        tabHistoryWrap.background = if (isHistory) selBg else null
        tabArchiveWrap.background = if (!isHistory) selBg else null
        tabHistoryLabel.setTextColor(if (isHistory) activity.textMain else activity.muted)
        tabArchiveLabel.setTextColor(if (!isHistory) activity.textMain else activity.muted)
        tabHistoryLabel.typeface = if (isHistory) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        tabArchiveLabel.typeface = if (!isHistory) Typeface.DEFAULT_BOLD else Typeface.DEFAULT

        val activeBadgeBg = activity.rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x36), 9)
        val idleBadgeBg = activity.rounded(ThemePaletteFactory.withAlpha(activity.muted, 0x22), 9)
        tabHistoryBadge.background = if (isHistory) activeBadgeBg else idleBadgeBg
        tabHistoryBadge.setTextColor(if (isHistory) palette.accentColor else activity.muted)
        tabArchiveBadge.background = if (!isHistory) activeBadgeBg else idleBadgeBg
        tabArchiveBadge.setTextColor(if (!isHistory) palette.accentColor else activity.muted)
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

    fun finishDrag(dx: Float) {
        val threshold = minOf(pageWidth() * 0.35f, activity.dpF(260))
        if (dx >= threshold) {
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
        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    swipeMode = HistoryDismissMode.UNDECIDED
                    consumeDown
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val wasDismissing = swipeMode == HistoryDismissMode.DISMISSING
                    if (wasDismissing) {
                        page.animate().translationX(0f).setDuration(150).start()
                    }
                    swipeMode = HistoryDismissMode.IGNORED
                    wasDismissing || consumeDown
                }
                MotionEvent.ACTION_MOVE -> {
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
                    val wasDismissing = swipeMode == HistoryDismissMode.DISMISSING
                    swipeMode = HistoryDismissMode.UNDECIDED
                    if (wasDismissing) {
                        val dx = if (ev.actionMasked == MotionEvent.ACTION_UP) ev.rawX - downRawX else 0f
                        val threshold = minOf(pageWidth() * 0.25f, activity.dpF(90))
                        if (-dx >= threshold) {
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
    }

    private fun showOrganizeMenu() {
        val isArchive = mode == HistoryTabMode.ARCHIVE
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (!isArchive) {
            if (query.isNotEmpty()) {
                actions += "検索結果をすべて削除" to {
                    val q = query.lowercase(Locale.ROOT)
                    val removed = activity.state.history.filter {
                        it.title.lowercase(Locale.ROOT).contains(q) || it.url.lowercase(Locale.ROOT).contains(q)
                    }
                    if (removed.isNotEmpty()) {
                        activity.state.history.removeAll(removed.toSet())
                        activity.saveState()
                        refresh()
                        activity.showUndoSnackbar("${removed.size} 件の履歴を削除しました") {
                            activity.state.history.addAll(0, removed)
                            activity.state.history.sortByDescending { it.time }
                            activity.saveState()
                            refresh()
                        }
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
                val removed = activity.state.history.filter { it.time >= startOfDay }
                if (removed.isNotEmpty()) {
                    activity.state.history.removeAll(removed.toSet())
                    activity.saveState()
                    refresh()
                    activity.showUndoSnackbar("今日の履歴（${removed.size} 件）を消去しました") {
                        activity.state.history.addAll(0, removed)
                        activity.state.history.sortByDescending { it.time }
                        activity.saveState()
                        refresh()
                    }
                }
            }
            actions += "すべての履歴を消去" to {
                val snapshot = activity.state.history.toList()
                if (snapshot.isNotEmpty()) {
                    activity.state.history.clear()
                    activity.saveState()
                    refresh()
                    activity.showUndoSnackbar("すべての履歴を消去しました") {
                        activity.state.history.addAll(snapshot)
                        activity.saveState()
                        refresh()
                    }
                }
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

    private fun deleteHistoryEntry(url: String, time: Long) {
        val idx = activity.state.history.indexOfFirst { it.url == url && it.time == time }
        if (idx < 0) return
        val removed = activity.state.history.removeAt(idx)
        activity.saveState()
        refresh()
        activity.showUndoSnackbar("履歴を削除しました") {
            activity.state.history.add(idx.coerceIn(0, activity.state.history.size), removed)
            activity.saveState()
            refresh()
        }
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
                if (entry.isArchive) deleteArchiveEntry(entry.url, entry.time)
                else deleteHistoryEntry(entry.url, entry.time)
            }
        )
        activity.showDarkMenuDialog(entry.title, actions.map { it.first }) { which ->
            actions[which].second()
        }
    }

    fun refresh() {
        val palette = activity.themePalette
        tabHistoryBadge.text = activity.state.history.size.toString()
        tabArchiveBadge.text = activity.state.archive.size.toString()
        updateTabChrome(palette)

        val isArchive = mode == HistoryTabMode.ARCHIVE
        val rawRecords = if (isArchive) {
            activity.state.archive.map {
                HistoryTimelineBuilder.RawRecord(it.title, it.url, it.time, isArchive = true)
            }
        } else {
            activity.state.history.map {
                HistoryTimelineBuilder.RawRecord(it.title, it.url, it.time, isArchive = false)
            }
        }
        val favVer: (String) -> Int = { host ->
            if (activity.isFaviconCacheInitialized()) activity.faviconCache.getVersion(host) else 0
        }
        val built = HistoryTimelineBuilder.build(
            records = rawRecords,
            isArchive = isArchive,
            rawQuery = query,
            nowMillis = System.currentTimeMillis(),
            faviconVersionProvider = favVer
        )
        adapter.submit(built)
    }

    // ---- Highlight helper --------------------------------------------------

    private fun highlightQuery(text: String, q: String, accent: Int): CharSequence {
        if (q.isEmpty()) return text
        val lowText = text.lowercase(Locale.ROOT)
        val lowQ = q.lowercase(Locale.ROOT)
        var idx = lowText.indexOf(lowQ)
        if (idx < 0) return text
        val span = SpannableString(text)
        val bg = ThemePaletteFactory.withAlpha(accent, 0x2E)
        while (idx >= 0) {
            val end = (idx + lowQ.length).coerceAtMost(text.length)
            span.setSpan(ForegroundColorSpan(accent), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(BackgroundColorSpan(bg), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(StyleSpan(Typeface.BOLD), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            idx = lowText.indexOf(lowQ, end)
        }
        return span
    }

    // ---- RecyclerView Adapter & ViewHolders --------------------------------

    private inner class LibraryAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<HistoryTimelineBuilder.LibraryItem> = emptyList()

        fun submit(next: List<HistoryTimelineBuilder.LibraryItem>) {
            val old = items
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = old.size
                override fun getNewListSize(): Int = next.size
                override fun areItemsTheSame(o: Int, n: Int): Boolean {
                    val a = old[o]
                    val b = next[n]
                    return when {
                        a is HistoryTimelineBuilder.LibraryItem.QuickShelf &&
                            b is HistoryTimelineBuilder.LibraryItem.QuickShelf -> a.sectionTitle == b.sectionTitle
                        a is HistoryTimelineBuilder.LibraryItem.DateHeader &&
                            b is HistoryTimelineBuilder.LibraryItem.DateHeader -> a.bucketKey == b.bucketKey
                        a is HistoryTimelineBuilder.LibraryItem.TimelineEntry &&
                            b is HistoryTimelineBuilder.LibraryItem.TimelineEntry -> a.itemKey == b.itemKey
                        a is HistoryTimelineBuilder.LibraryItem.EmptyState &&
                            b is HistoryTimelineBuilder.LibraryItem.EmptyState -> true
                        else -> false
                    }
                }
                override fun areContentsTheSame(o: Int, n: Int): Boolean = old[o] == next[n]
            })
            items = next
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is HistoryTimelineBuilder.LibraryItem.QuickShelf -> VIEW_SHELF
            is HistoryTimelineBuilder.LibraryItem.DateHeader -> VIEW_DATE
            is HistoryTimelineBuilder.LibraryItem.TimelineEntry -> VIEW_ENTRY
            is HistoryTimelineBuilder.LibraryItem.EmptyState -> VIEW_EMPTY
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                VIEW_SHELF -> ShelfHolder(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                        bottomMargin = activity.dp(10)
                    }
                })
                VIEW_DATE -> DateHeaderHolder(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                })
                VIEW_ENTRY -> EntryHolder(createTimelineRowView())
                else -> EmptyHolder(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(activity.dp(24), activity.dp(56), activity.dp(24), activity.dp(32))
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                })
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is HistoryTimelineBuilder.LibraryItem.QuickShelf -> (holder as ShelfHolder).bind(item)
                is HistoryTimelineBuilder.LibraryItem.DateHeader -> (holder as DateHeaderHolder).bind(item)
                is HistoryTimelineBuilder.LibraryItem.TimelineEntry -> (holder as EntryHolder).bind(item)
                is HistoryTimelineBuilder.LibraryItem.EmptyState -> (holder as EmptyHolder).bind(item)
            }
        }
    }

    private inner class ShelfHolder(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        private val titleView = TextView(activity).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.muted)
            setPadding(activity.dp(4), activity.dp(2), activity.dp(4), activity.dp(8))
        }
        private val cardRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        private val scroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(cardRow)
        }

        init {
            box.addView(titleView)
            box.addView(scroll)
        }

        fun bind(item: HistoryTimelineBuilder.LibraryItem.QuickShelf) {
            val palette = activity.themePalette
            val cache = if (activity.isFaviconCacheInitialized()) activity.faviconCache else null
            titleView.text = item.sectionTitle
            cardRow.removeAllViews()
            item.cards.forEachIndexed { idx, card ->
                val brandTint = ThemePaletteFactory.favoriteBrandTint(card.host)
                val baseBg = if (brandTint != null) {
                    ThemePaletteFactory.blendArgb(palette.tileBg, brandTint, 0.16f)
                } else {
                    ThemePaletteFactory.withAlpha(palette.tileBg, 0x6E)
                }
                val stroke = if (brandTint != null) {
                    ThemePaletteFactory.withAlpha(brandTint, 0x52)
                } else {
                    palette.tileBorder
                }
                val tile = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = activity.rounded(baseBg, 15, stroke, 1)
                    setPadding(activity.dp(11), activity.dp(10), activity.dp(11), activity.dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        activity.dp(if (card.isArchive) 148 else 118),
                        -2
                    ).apply {
                        if (idx < item.cards.lastIndex) rightMargin = activity.dp(9)
                    }
                    setOnClickListener {
                        if (card.isArchive) restoreArchiveEntry(card.url, card.title, card.archiveTime)
                        else activity.addTabWithUrl(card.url, card.title)
                    }
                }
                val topRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val fav = FaviconBadgeView(activity, sizeDp = 26, outerCornerDp = 7, innerCornerDp = 5).apply {
                    layoutParams = LinearLayout.LayoutParams(activity.dp(26), activity.dp(26))
                    bind(card.url, cache)
                }
                topRow.addView(fav)
                topRow.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
                if (card.isArchive) {
                    topRow.addView(TextView(activity).apply {
                        text = "復元"
                        textSize = 11f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(palette.accentColor)
                        background = activity.rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x2E), 7)
                        setPadding(activity.dp(7), activity.dp(2), activity.dp(7), activity.dp(2))
                    })
                }
                tile.addView(topRow)
                tile.addView(TextView(activity).apply {
                    text = card.title
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(activity.textMain)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, activity.dp(7), 0, 0)
                })
                tile.addView(TextView(activity).apply {
                    text = if (card.isArchive) card.host else "${card.visitCount}回訪問"
                    textSize = 11f
                    setTextColor(activity.muted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, activity.dp(2), 0, 0)
                })
                cardRow.addView(tile)
            }
        }
    }

    private inner class DateHeaderHolder(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        private val rail = TimelineDateRailView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(22), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        private val labelRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), activity.dp(10), activity.dp(2), activity.dp(6))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        private val pill = TextView(activity).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(activity.dp(10), activity.dp(4), activity.dp(10), activity.dp(4))
        }
        private val countView = TextView(activity).apply {
            textSize = 11.5f
            setTextColor(ThemePaletteFactory.withAlpha(activity.muted, 0xB8))
            setPadding(activity.dp(8), 0, 0, 0)
        }

        init {
            labelRow.addView(pill)
            labelRow.addView(countView)
            box.addView(rail)
            box.addView(labelRow)
        }

        fun bind(item: HistoryTimelineBuilder.LibraryItem.DateHeader) {
            val palette = activity.themePalette
            rail.passThroughLine = item.passThroughLine
            rail.accentColor = palette.accentColor
            // Tighter vertical padding when a solid session line runs across midnight so the flow feels continuous.
            val topPad = if (item.passThroughLine == TimelineLineStyle.SOLID) activity.dp(6) else activity.dp(12)
            labelRow.setPadding(activity.dp(4), topPad, activity.dp(2), activity.dp(6))
            pill.text = item.label
            pill.setTextColor(palette.accentColor)
            pill.background = activity.rounded(ThemePaletteFactory.withAlpha(palette.accentColor, 0x26), 12)
            countView.text = "${item.count}件"
        }
    }

    private fun createTimelineRowView(): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        val rail = TimelineRailView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(22), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val cardWrap = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(10), activity.dp(9), activity.dp(8), activity.dp(9))
        }
        val timeText = TextView(activity).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(activity.muted)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(activity.dp(42), -2)
        }
        val fav = FaviconBadgeView(activity, sizeDp = 24, outerCornerDp = 6, innerCornerDp = 4).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(24), activity.dp(24)).apply {
                rightMargin = activity.dp(10)
            }
        }
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = activity.dp(6) }
        }
        val titleText = TextView(activity).apply {
            textSize = 14f
            setTextColor(activity.textMain)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val hostText = TextView(activity).apply {
            textSize = 11.5f
            setTextColor(activity.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, activity.dp(2), 0, 0)
        }
        texts.addView(titleText)
        texts.addView(hostText)

        val restoreBtn = TextView(activity).apply {
            text = "復元"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(activity.dp(9), activity.dp(5), activity.dp(9), activity.dp(5))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = activity.dp(2) }
            visibility = View.GONE
        }
        val deleteBtn = TextView(activity).apply {
            text = "✕"
            contentDescription = "履歴項目を削除"
            textSize = 12f
            setTextColor(ThemePaletteFactory.withAlpha(activity.muted, 0xB8))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(28), activity.dp(28))
        }

        card.addView(timeText)
        card.addView(fav)
        card.addView(texts)
        card.addView(restoreBtn)
        card.addView(deleteBtn)
        cardWrap.addView(card, FrameLayout.LayoutParams(-1, -2))
        row.addView(rail)
        row.addView(cardWrap)
        return row
    }

    private inner class EntryHolder(val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        private val rail: TimelineRailView = row.getChildAt(0) as TimelineRailView
        private val cardWrap: FrameLayout = row.getChildAt(1) as FrameLayout
        private val card: LinearLayout = cardWrap.getChildAt(0) as LinearLayout
        private val timeText: TextView = card.getChildAt(0) as TextView
        private val fav: FaviconBadgeView = card.getChildAt(1) as FaviconBadgeView
        private val texts: LinearLayout = card.getChildAt(2) as LinearLayout
        private val titleText: TextView = texts.getChildAt(0) as TextView
        private val hostText: TextView = texts.getChildAt(1) as TextView
        private val restoreBtn: TextView = card.getChildAt(3) as TextView
        private val deleteBtn: TextView = card.getChildAt(4) as TextView

        fun bind(item: HistoryTimelineBuilder.LibraryItem.TimelineEntry) {
            val palette = activity.themePalette
            // Give extra breathing room on >=1h dashed gaps so the dashed rail segment reads clearly.
            val topPad = when (item.topLine) {
                TimelineLineStyle.SOLID -> activity.dp(3)
                TimelineLineStyle.DASHED -> activity.dp(9)
                TimelineLineStyle.NONE -> activity.dp(4)
            }
            val bottomPad = when (item.bottomLine) {
                TimelineLineStyle.SOLID -> activity.dp(3)
                TimelineLineStyle.DASHED -> activity.dp(5)
                TimelineLineStyle.NONE -> activity.dp(4)
            }
            cardWrap.setPadding(activity.dp(4), topPad, 0, bottomPad)

            rail.topLine = item.topLine
            rail.bottomLine = item.bottomLine
            rail.accentColor = palette.accentColor
            rail.topContentOffsetPx = (topPad - bottomPad).toFloat()

            card.background = activity.rounded(
                ThemePaletteFactory.withAlpha(palette.tileBg, 0x46),
                12,
                ThemePaletteFactory.withAlpha(palette.tileBorder, 0x26),
                1
            )
            timeText.text = item.timeLabel
            fav.bind(item.url, if (activity.isFaviconCacheInitialized()) activity.faviconCache else null)
            titleText.text = highlightQuery(item.title, item.query, palette.accentColor)
            hostText.text = highlightQuery(item.host, item.query, palette.accentColor)

            if (item.isArchive) {
                restoreBtn.visibility = View.VISIBLE
                restoreBtn.setTextColor(palette.accentColor)
                restoreBtn.background = activity.rounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x2B),
                    8
                )
                restoreBtn.setOnClickListener { restoreArchiveEntry(item.url, item.title, item.time) }
            } else {
                restoreBtn.visibility = View.GONE
                restoreBtn.setOnClickListener(null)
            }

            deleteBtn.setOnClickListener {
                if (item.isArchive) deleteArchiveEntry(item.url, item.time)
                else deleteHistoryEntry(item.url, item.time)
            }
            card.setOnClickListener {
                if (item.isArchive) restoreArchiveEntry(item.url, item.title, item.time)
                else activity.addTabWithUrl(item.url, item.title)
            }
            card.setOnLongClickListener {
                activity.hapticTick(card)
                showEntryContextMenu(item)
                true
            }
        }
    }

    private inner class EmptyHolder(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        private val iconBox = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(52), activity.dp(52)).apply {
                bottomMargin = activity.dp(14)
            }
        }
        private val titleView = TextView(activity).apply {
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            gravity = Gravity.CENTER
        }
        private val subView = TextView(activity).apply {
            textSize = 13f
            setTextColor(activity.muted)
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(6), 0, 0)
        }

        init {
            box.addView(iconBox)
            box.addView(titleView)
            box.addView(subView)
        }

        fun bind(item: HistoryTimelineBuilder.LibraryItem.EmptyState) {
            val palette = activity.themePalette
            iconBox.removeAllViews()
            iconBox.background = activity.rounded(
                ThemePaletteFactory.withAlpha(palette.tileBg, 0x62),
                16,
                palette.tileBorder,
                1
            )
            val iconView: View = when {
                item.hasQuery -> SearchIconView(activity, palette.accentColor)
                item.isArchive -> ArchiveBoxIconView(activity, palette.accentColor)
                else -> GlobeIconView(activity, palette.accentColor)
            }
            iconBox.addView(iconView, FrameLayout.LayoutParams(activity.dp(24), activity.dp(24), Gravity.CENTER))
            when {
                item.hasQuery -> {
                    titleView.text = "一致する項目がありません"
                    subView.text = "別のキーワードやドメイン名で試してみてください"
                }
                item.isArchive -> {
                    titleView.text = "アーカイブはまだありません"
                    subView.text = "サイドバーでタブを左スワイプしてアーカイブするとここに残ります"
                }
                else -> {
                    titleView.text = "閲覧履歴はまだありません"
                    subView.text = "ページを開くと、時間ごとのタイムラインでここに記録されます"
                }
            }
        }
    }

    companion object {
        private const val VIEW_SHELF = 0
        private const val VIEW_DATE = 1
        private const val VIEW_ENTRY = 2
        private const val VIEW_EMPTY = 3
    }
}

// ---- MainActivity compatibility entry points -------------------------------

internal fun MainActivity.beginHistoryDrag() {
    if (isHistoryControllerInitialized()) historyController.beginDrag()
}

internal fun MainActivity.applyHistoryDrag(dx: Float) {
    if (isHistoryControllerInitialized()) historyController.applyDrag(dx)
}

internal fun MainActivity.finishHistoryDrag(dx: Float) {
    if (isHistoryControllerInitialized()) historyController.finishDrag(dx)
}

internal fun MainActivity.slideHistoryOut() {
    if (isHistoryControllerInitialized()) historyController.slideOut()
}

internal fun MainActivity.hideHistoryPage() {
    if (isHistoryControllerInitialized()) historyController.hide()
}

internal fun MainActivity.isHistoryPageShown(): Boolean =
    isHistoryControllerInitialized() && historyController.isShown()

internal fun MainActivity.refreshHistoryPage() {
    if (isHistoryControllerInitialized()) historyController.refresh()
}
