package ai.muse.archproto

import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// ---- Find in Page floating bar ---------------------------------------------

internal fun MainActivity.buildFindInPageBar(): LinearLayout {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(
            Color.argb(0xF5, 0x1E, 0x22, 0x3D),
            16,
            Color.argb(0x45, 0xA3, 0xA8, 0xC2),
            1
        )
        elevation = dpF(16)
        setPadding(dp(12), dp(6), dp(6), dp(6))
        visibility = View.GONE
        setOnTouchListener { _, _ -> true }
    }

    bar.addView(SearchIconView(this, muted), LinearLayout.LayoutParams(dp(16), dp(16)).apply {
        rightMargin = dp(8)
    })

    findInput = EditText(this).apply {
        hint = "ページ内を検索..."
        textSize = 14.5f
        setTextColor(textMain)
        setHintTextColor(muted)
        isSingleLine = true
        background = null
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(0, dp(6), dp(6), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                if (text.isNotEmpty() && isWebViewInitialized()) {
                    webView.findNext(true)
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
                if (!findInPageOpen) return
                performFindInPage(s?.toString() ?: "")
            }
        })
    }
    bar.addView(findInput)

    findCountText = TextView(this).apply {
        text = ""
        textSize = 12f
        setTextColor(muted)
        setPadding(dp(4), 0, dp(4), 0)
    }
    bar.addView(findCountText)

    fun actionBtn(label: String, desc: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        contentDescription = desc
        textSize = 13f
        setTextColor(textMain)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        setOnClickListener {
            hapticTick(this)
            onClick()
        }
    }

    bar.addView(actionBtn("▲", "前の候補") {
        if (findInput.text.isNotEmpty() && isWebViewInitialized()) webView.findNext(false)
    })
    bar.addView(actionBtn("▼", "次の候補") {
        if (findInput.text.isNotEmpty() && isWebViewInitialized()) webView.findNext(true)
    })
    bar.addView(actionBtn("✕", "検索を閉じる") {
        hideFindInPage()
    })
    return bar
}

private fun MainActivity.performFindInPage(query: String) {
    if (!isWebViewInitialized()) return
    if (query.isEmpty()) {
        webView.clearMatches()
        findCountText.text = ""
        return
    }
    webView.findAllAsync(query)
}

internal fun MainActivity.showFindInPage() {
    if (!isFindBarInitialized() || !isWebViewInitialized()) return
    if (commandBarVisible) {
        Toast.makeText(this, "ページを開いてから検索してください", Toast.LENGTH_SHORT).show()
        return
    }
    if (sidebarOpen) closeSidebar()
    findInPageOpen = true
    webView.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
        runOnUiThread {
            if (!findInPageOpen) return@runOnUiThread
            val q = findInput.text?.toString() ?: ""
            findCountText.text = when {
                q.isEmpty() -> ""
                numberOfMatches > 0 -> "${activeMatchOrdinal + 1}/$numberOfMatches"
                else -> "0/0"
            }
        }
    }
    findBar.animate().cancel()
    findBar.visibility = View.VISIBLE
    findBar.alpha = 0f
    findBar.translationY = -dpF(18)
    findBar.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(180)
        .setInterpolator(DecelerateInterpolator())
        .start()
    findInput.requestFocus()
    showKeyboard(findInput)
    val existing = findInput.text?.toString() ?: ""
    if (existing.isNotEmpty()) performFindInPage(existing)
}

internal fun MainActivity.hideFindInPage() {
    if (!isFindBarInitialized() || !findInPageOpen) return
    findInPageOpen = false
    if (isWebViewInitialized()) {
        webView.clearMatches()
        webView.setFindListener(null)
    }
    findInput.setText("")
    findCountText.text = ""
    findBar.animate().cancel()
    findBar.visibility = View.GONE
    findBar.translationY = 0f
    findBar.alpha = 1f
    hideKeyboard()
}

internal fun MainActivity.isFindInPageShown(): Boolean =
    isFindBarInitialized() && findInPageOpen
