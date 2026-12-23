package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

internal enum class HistoryTabMode {
    HISTORY,
    ARCHIVE
}

// ---- History / archive page & Axis-A horizontal swipes ----------------------

/**
 * Unified Axis-A horizontal swipe on any empty surface of the sidebar:
 *   [ History / Archive ]  <->  [ Space 0 ]  <->  [ Space 1 ] ...  <->  [ Close ]
 * - Rightward from Space 0: tracks the history page in from the left.
 * - Rightward from Space N (N > 0): tracks toward Space N-1.
 * - Leftward from Space N (N < last): tracks toward Space N+1.
 * - Leftward from the last space: tracks the sidebar closed.
 */
internal fun MainActivity.installSidebarHorizontalSwipe(target: View, consumeDown: Boolean) {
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

internal fun MainActivity.installPillSwipe(target: View) {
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

internal fun MainActivity.historyPageWidth(): Float =
    (if (historyPage.width > 0) historyPage.width
    else resources.displayMetrics.widthPixels).toFloat()

internal fun MainActivity.beginHistoryDrag() {
    historyPage.animate().cancel()
    refreshHistoryPage()
    historyPage.visibility = View.VISIBLE
    hideKeyboard()
    historyPage.translationX = -historyPageWidth()
}

internal fun MainActivity.applyHistoryDrag(dx: Float) {
    val w = historyPageWidth()
    historyPage.translationX = (-w + dx).coerceIn(-w, 0f)
}

internal fun MainActivity.finishHistoryDrag(dx: Float) {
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
internal fun MainActivity.slideHistoryOut() {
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
internal fun MainActivity.installHistoryDismissSwipe(target: View, consumeDown: Boolean) {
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

internal fun MainActivity.buildHistoryPage(): LinearLayout {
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
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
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
        setOnClickListener { historyMode = HistoryTabMode.HISTORY; refreshHistoryPage() }
    }
    histTabArchive = TextView(this).apply {
        text = "アーカイブ"
        textSize = 13.5f
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, dp(8))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        setOnClickListener { historyMode = HistoryTabMode.ARCHIVE; refreshHistoryPage() }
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

internal fun MainActivity.hideHistoryPage() {
    if (!isHistoryPageInitialized()) return
    if (historyPage.visibility != View.VISIBLE) return
    if (!historyOpen) return
    slideHistoryOut()
}

internal fun MainActivity.isHistoryPageShown(): Boolean =
    isHistoryPageInitialized() && historyPage.visibility == View.VISIBLE

private fun dateBucketLabel(millis: Long): String {
    if (millis <= 0L) return "以前"
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    ) {
        return "今日"
    }
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    if (yesterday.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        yesterday.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    ) {
        return "昨日"
    }
    return "以前"
}

private fun MainActivity.sectionHeaderView(label: String): TextView = TextView(this).apply {
    text = label
    textSize = 12f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(Color.argb(0xB3, 0xA3, 0xA8, 0xC2))
    setPadding(dp(6), dp(12), dp(6), dp(6))
}

internal fun MainActivity.refreshHistoryPage() {
    if (!isHistoryListBoxInitialized()) return
    val selBg = rounded(tileSel, 9)
    val isHistory = historyMode == HistoryTabMode.HISTORY
    histTabHistory.background = if (isHistory) selBg else null
    histTabArchive.background = if (!isHistory) selBg else null
    histTabHistory.setTextColor(if (isHistory) textMain else muted)
    histTabArchive.setTextColor(if (!isHistory) textMain else muted)
    histTabHistory.typeface = if (isHistory) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    histTabArchive.typeface = if (!isHistory) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    historyListBox.removeAllViews()

    val q = historyQuery.lowercase()
    var lastBucket: String? = null
    var shownCount = 0

    when (historyMode) {
        HistoryTabMode.HISTORY -> {
            for (h in state.history) {
                if (q.isNotEmpty() && !h.title.lowercase().contains(q) && !h.url.lowercase().contains(q)) {
                    continue
                }
                val bucket = dateBucketLabel(h.time)
                if (bucket != lastBucket) {
                    lastBucket = bucket
                    historyListBox.addView(sectionHeaderView(bucket))
                }
                historyListBox.addView(recordRow(
                    h.title, h.url, h.time,
                    onDelete = {
                        state.history.remove(h)
                        saveState()
                        refreshHistoryPage()
                    }
                ) {
                    addTabWithUrl(h.url, h.title)
                })
                shownCount++
            }
        }
        HistoryTabMode.ARCHIVE -> {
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
    }

    if (shownCount == 0) {
        historyListBox.addView(TextView(this).apply {
            text = when {
                q.isNotEmpty() -> "一致する項目がありません"
                historyMode == HistoryTabMode.HISTORY -> "履歴はまだありません"
                else -> "アーカイブされたタブはありません"
            }
            textSize = 14f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(48), 0, dp(24))
        })
    }
}

private fun MainActivity.recordRow(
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
        ellipsize = TextUtils.TruncateAt.END
    })
    texts.addView(TextView(this).apply {
        text = host
        textSize = 12f
        setTextColor(muted)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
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
            contentDescription = "履歴項目を削除"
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
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "M/d HH:mm"
    return SimpleDateFormat(pattern, Locale.JAPAN).format(Date(millis))
}
