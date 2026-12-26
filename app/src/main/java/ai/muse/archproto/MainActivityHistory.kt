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
import android.widget.FrameLayout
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

// ---- History / Archive full-screen overlay controller ----------------------

internal class HistoryController(private val activity: MainActivity) : OverlayPanel {

    val page: LinearLayout
    private val listBox: LinearLayout
    private val searchEdit: EditText
    private val tabHistory: TextView
    private val tabArchive: TextView
    private var query = ""
    private var mode = HistoryTabMode.HISTORY
    var isOpen = false
        private set

    init {
        page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(activity.sbBg, activity.sbBg2)
            )
            setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(12))
            elevation = activity.dpF(12)
            visibility = View.GONE
        }
        installDismissSwipe(page, consumeDown = true)

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), activity.dp(2), activity.dp(4), activity.dp(12))
        }
        header.addView(TextView(activity).apply {
            text = "ライブラリ"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.textMain)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        header.addView(activity.navButton("›") { hide() })
        page.addView(header)

        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activity.rounded(activity.tile, 12)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(12) }
        }
        searchEdit = EditText(activity).apply {
            hint = "履歴・アーカイブを検索..."
            textSize = 14.5f
            setTextColor(activity.textMain)
            setHintTextColor(activity.muted)
            isSingleLine = true
            background = null
            setPadding(activity.dp(14), activity.dp(10), activity.dp(6), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim() ?: ""
                    refresh()
                }
            })
        }
        searchRow.addView(searchEdit)
        searchRow.addView(TextView(activity).apply {
            text = "✕"
            textSize = 13f
            setTextColor(activity.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(34), activity.dp(34))
            setOnClickListener {
                searchEdit.setText("")
                activity.hideKeyboard()
            }
        })
        page.addView(searchRow)

        val switchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = activity.rounded(Color.argb(0x66, 0x10, 0x13, 0x28), 12)
            setPadding(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(12) }
        }
        tabHistory = TextView(activity).apply {
            text = "履歴"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(8), 0, activity.dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { mode = HistoryTabMode.HISTORY; refresh() }
        }
        tabArchive = TextView(activity).apply {
            text = "アーカイブ"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(8), 0, activity.dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { mode = HistoryTabMode.ARCHIVE; refresh() }
        }
        switchRow.addView(tabHistory)
        switchRow.addView(tabArchive)
        page.addView(switchRow)

        listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(listBox)
        }
        installDismissSwipe(scroll, consumeDown = false)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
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

    fun refresh() {
        val selBg = activity.rounded(activity.themePalette.tileSelectedBg, 9)
        val isHistory = mode == HistoryTabMode.HISTORY
        tabHistory.background = if (isHistory) selBg else null
        tabArchive.background = if (!isHistory) selBg else null
        tabHistory.setTextColor(if (isHistory) activity.textMain else activity.muted)
        tabArchive.setTextColor(if (!isHistory) activity.textMain else activity.muted)
        tabHistory.typeface = if (isHistory) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        tabArchive.typeface = if (!isHistory) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        listBox.removeAllViews()

        val q = query.lowercase()
        var lastBucket: String? = null
        var shownCount = 0

        when (mode) {
            HistoryTabMode.HISTORY -> {
                for (h in activity.state.history) {
                    if (q.isNotEmpty() && !h.title.lowercase().contains(q) && !h.url.lowercase().contains(q)) {
                        continue
                    }
                    val bucket = dateBucketLabel(h.time)
                    if (bucket != lastBucket) {
                        lastBucket = bucket
                        listBox.addView(sectionHeaderView(bucket))
                    }
                    listBox.addView(recordRow(
                        h.title, h.url, h.time,
                        onDelete = {
                            activity.state.history.remove(h)
                            activity.saveState()
                            refresh()
                        }
                    ) {
                        activity.addTabWithUrl(h.url, h.title)
                    })
                    shownCount++
                }
            }
            HistoryTabMode.ARCHIVE -> {
                for (a in activity.state.archive) {
                    if (q.isNotEmpty() && !a.title.lowercase().contains(q) && !a.url.lowercase().contains(q)) {
                        continue
                    }
                    val bucket = dateBucketLabel(a.time)
                    if (bucket != lastBucket) {
                        lastBucket = bucket
                        listBox.addView(sectionHeaderView(bucket))
                    }
                    listBox.addView(recordRow(
                        a.title, a.url, a.time,
                        onDelete = {
                            activity.state.archive.remove(a)
                            activity.saveState()
                            refresh()
                        }
                    ) {
                        activity.state.archive.remove(a)
                        activity.saveState()
                        activity.addTabWithUrl(a.url, a.title)
                    })
                    shownCount++
                }
            }
        }

        if (shownCount == 0) {
            listBox.addView(TextView(activity).apply {
                text = when {
                    q.isNotEmpty() -> "一致する項目がありません"
                    mode == HistoryTabMode.HISTORY -> "履歴はまだありません"
                    else -> "アーカイブされたタブはありません"
                }
                textSize = 14f
                setTextColor(activity.muted)
                gravity = Gravity.CENTER
                setPadding(0, activity.dp(48), 0, activity.dp(24))
            })
        }
    }

    private fun sectionHeaderView(label: String): TextView = TextView(activity).apply {
        text = label
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.argb(0xB3, 0xA3, 0xA8, 0xC2))
        setPadding(activity.dp(6), activity.dp(12), activity.dp(6), activity.dp(6))
    }

    private fun recordRow(
        title: String,
        url: String,
        time: Long,
        onDelete: (() -> Unit)?,
        onClick: () -> Unit
    ): View {
        val host = Uri.parse(url).host?.ifBlank { null } ?: url
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activity.rounded(
                ThemePaletteFactory.withAlpha(activity.themePalette.tileBg, 0x48),
                11
            )
            setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(6) }
            setOnClickListener { onClick() }
        }
        row.addView(activity.faviconDot(url))
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(11), 0, activity.dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(activity).apply {
            text = title.ifBlank { host }
            textSize = 14.5f
            setTextColor(activity.textMain)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        texts.addView(TextView(activity).apply {
            text = host
            textSize = 12f
            setTextColor(activity.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, activity.dp(2), 0, 0)
        })
        row.addView(texts)
        row.addView(TextView(activity).apply {
            text = formatRecordTime(time)
            textSize = 11.5f
            setTextColor(activity.muted)
            setPadding(activity.dp(4), 0, if (onDelete != null) activity.dp(4) else 0, 0)
        })
        if (onDelete != null) {
            row.addView(TextView(activity).apply {
                text = "✕"
                contentDescription = "履歴項目を削除"
                textSize = 12f
                setTextColor(activity.muted)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(activity.dp(28), activity.dp(28))
                setOnClickListener { onDelete() }
            })
        }
        return row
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

private fun formatRecordTime(millis: Long): String {
    if (millis <= 0L) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "M/d HH:mm"
    return SimpleDateFormat(pattern, Locale.JAPAN).format(Date(millis))
}
