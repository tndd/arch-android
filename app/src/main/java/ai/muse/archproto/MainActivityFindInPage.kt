package ai.muse.archproto

import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// ---- Find in Page floating bar controller ----------------------------------

internal class FindInPageController(private val activity: MainActivity) : OverlayPanel {

    val bar: LinearLayout
    private val findInput: EditText
    private val findCountText: TextView
    var isOpen: Boolean = false
        private set

    init {
        bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = barBackground(activity.themePalette)
            elevation = activity.dpF(16)
            setPadding(activity.dp(12), activity.dp(6), activity.dp(6), activity.dp(6))
            visibility = View.GONE
            setOnTouchListener { _, _ -> true }
        }

        bar.addView(
            SearchIconView(activity, activity.muted),
            LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply {
                rightMargin = activity.dp(8)
            }
        )

        findInput = EditText(activity).apply {
            hint = "ページ内を検索..."
            textSize = 14.5f
            setTextColor(activity.textMain)
            setHintTextColor(activity.muted)
            isSingleLine = true
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, activity.dp(6), activity.dp(6), activity.dp(6))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    if (text.isNotEmpty() && activity.isWebViewInitialized()) {
                        activity.webView.findNext(true)
                    }
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (!isOpen) return
                    performFind(s?.toString() ?: "")
                }
            })
        }
        bar.addView(findInput)

        findCountText = TextView(activity).apply {
            text = ""
            textSize = 12f
            setTextColor(activity.muted)
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
        }
        bar.addView(findCountText)

        fun actionBtn(label: String, desc: String, onClick: () -> Unit): TextView = TextView(activity).apply {
            text = label
            contentDescription = desc
            textSize = 13f
            setTextColor(activity.textMain)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(34), activity.dp(34))
            setOnClickListener {
                activity.hapticTick(this)
                onClick()
            }
        }

        bar.addView(actionBtn("▲", "前の候補") {
            if (findInput.text.isNotEmpty() && activity.isWebViewInitialized()) activity.webView.findNext(false)
        })
        bar.addView(actionBtn("▼", "次の候補") {
            if (findInput.text.isNotEmpty() && activity.isWebViewInitialized()) activity.webView.findNext(true)
        })
        bar.addView(actionBtn("✕", "検索を閉じる") {
            hide()
        })
    }

    private fun barBackground(palette: ThemePalette) = activity.rounded(
        ThemePaletteFactory.withAlpha(palette.sheetBg, 0xF5),
        16,
        palette.sheetBorder,
        1
    )

    private var twoPaneLeftOffset = 0

    fun attachTo(root: FrameLayout) {
        root.addView(bar, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.TOP
            leftMargin = twoPaneLeftOffset + activity.dp(12)
            rightMargin = activity.dp(12)
            topMargin = activity.dp(10) + activity.lastTopInset
        })
    }

    /** 2ペイン表示時は固定サイドバーの幅だけ右へずらし、検索バーの重なりを防ぐ。 */
    fun applyTwoPaneOffset(leftOffsetPx: Int) {
        twoPaneLeftOffset = leftOffsetPx
        (bar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val desiredLeft = leftOffsetPx + activity.dp(12)
            if (lp.leftMargin != desiredLeft) {
                lp.leftMargin = desiredLeft
                bar.layoutParams = lp
            }
        }
    }

    override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
        (bar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.topMargin = activity.dp(10) + topInset
            bar.layoutParams = lp
        }
    }

    override fun applyTheme(palette: ThemePalette) {
        bar.background = barBackground(palette)
        findInput.setTextColor(palette.textMain)
        findInput.setHintTextColor(palette.textMuted)
        findCountText.setTextColor(palette.textMuted)
    }

    private fun performFind(query: String) {
        if (!activity.isWebViewInitialized()) return
        if (query.isEmpty()) {
            activity.webView.clearMatches()
            findCountText.text = ""
            return
        }
        activity.webView.findAllAsync(query)
    }

    fun show() {
        if (!activity.isWebViewInitialized()) return
        if (activity.commandBarVisible) {
            activity.showInfoSnackbar("ページを開いてから検索してください")
            return
        }
        if (activity.sidebarOpen) activity.closeSidebar()
        isOpen = true
        activity.webView.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            activity.runOnUiThread {
                if (!isOpen) return@runOnUiThread
                val q = findInput.text?.toString() ?: ""
                findCountText.text = when {
                    q.isEmpty() -> ""
                    numberOfMatches > 0 -> "${activeMatchOrdinal + 1}/$numberOfMatches"
                    else -> "0/0"
                }
            }
        }
        bar.animate().cancel()
        bar.visibility = View.VISIBLE
        bar.alpha = 0f
        bar.translationY = -activity.dpF(18)
        bar.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .start()
        findInput.requestFocus()
        activity.showKeyboard(findInput)
        val existing = findInput.text?.toString() ?: ""
        if (existing.isNotEmpty()) performFind(existing)
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        if (activity.isWebViewInitialized()) {
            activity.webView.clearMatches()
            activity.webView.setFindListener(null)
        }
        findInput.setText("")
        findCountText.text = ""
        bar.animate().cancel()
        bar.visibility = View.GONE
        bar.translationY = 0f
        bar.alpha = 1f
        activity.hideKeyboard()
    }
}

internal fun MainActivity.showFindInPage() {
    if (uiReady) findInPageController.show()
}

internal fun MainActivity.hideFindInPage() {
    if (uiReady) findInPageController.hide()
}

internal fun MainActivity.isFindInPageShown(): Boolean =
    uiReady && findInPageController.isOpen
