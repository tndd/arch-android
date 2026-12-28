package ai.muse.archproto

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

internal class HistoryAdapter(
    private val activity: MainActivity,
    private val openTab: (String, String) -> Unit,
    private val restoreArchiveEntry: (String, String, Long) -> Unit,
    private val deleteHistoryEntry: (String, Long) -> Unit,
    private val deleteArchiveEntry: (String, Long) -> Unit,
    private val showEntryContextMenu: (HistoryTimelineBuilder.LibraryItem.TimelineEntry) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    // ---- Highlight helper --------------------------------------------------

    private fun highlightQuery(text: String, q: String, accent: Int): CharSequence {
        if (q.isEmpty()) return text
        val matches = historyMatchRanges(text, q)
        if (matches.isEmpty()) return text
        val span = SpannableString(text)
        val bg = ThemePaletteFactory.withAlpha(accent, 0x2E)
        for (match in matches) {
            val idx = match.first
            val end = match.last + 1
            span.setSpan(ForegroundColorSpan(accent), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(BackgroundColorSpan(bg), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(StyleSpan(Typeface.BOLD), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return span
    }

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
                        else openTab(card.url, card.title)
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
                else openTab(item.url, item.title)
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
