package ai.muse.archproto

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * ボトムシートおよび中央ポップアップのライフサイクル・インセット・`onDismiss` を一元管理する。
 * [OverlayPanel] として登録することで、IME・システムバー変更時の余白追従を自動化する。
 */
internal class SheetPresenter(private val activity: MainActivity) : OverlayPanel {
    var overlay: FrameLayout? = null
        private set
    private var card: View? = null
    private var isCentered: Boolean = false
    private var isAnchored: Boolean = false
    private var onDismissCallback: (() -> Unit)? = null

    val isShown: Boolean
        get() = overlay != null

    override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
        val activeOverlay = overlay ?: return
        // 指の位置のメニューは画面の座標で置くので、余白で動かさない。
        if (isAnchored) return
        val bottom = maxOf(bottomInset, imeInset)
        if (isCentered) {
            activeOverlay.setPadding(0, topInset, 0, bottom)
        } else {
            activeOverlay.setPadding(0, topInset, 0, 0)
            card?.setPadding(activity.dp(20), activity.dp(4), activity.dp(20), activity.dp(18) + bottom)
        }
    }

    override fun applyTheme(palette: ThemePalette) {
        overlay?.setBackgroundColor(palette.scrimColor)
    }

    fun dismiss() {
        val currentOverlay = overlay ?: return
        val currentCard = card
        val centered = isCentered || isAnchored
        val dismissCb = onDismissCallback
        overlay = null
        card = null
        isCentered = false
        isAnchored = false
        onDismissCallback = null
        // フェードアウト中（150-180ms）のタップを吸い込まないよう即座にクリック判定を切る。
        currentOverlay.isClickable = false
        currentOverlay.setOnClickListener(null)
        currentCard?.setOnTouchListener(null)
        activity.hideKeyboard()
        dismissCb?.invoke()
        activity.syncSystemBarAppearance(animate = true)
        currentOverlay.animate().alpha(0f).setDuration(150).start()
        if (currentCard != null) {
            if (centered) {
                currentCard.animate().scaleX(0.94f).scaleY(0.94f).alpha(0f).setDuration(150)
                    .withEndAction { activity.root.removeView(currentOverlay) }
                    .start()
            } else {
                val h = currentCard.height.toFloat().coerceAtLeast(activity.dpF(260))
                currentCard.animate().translationY(h).setDuration(180)
                    .withEndAction { activity.root.removeView(currentOverlay) }
                    .start()
            }
        } else {
            activity.root.removeView(currentOverlay)
        }
    }

    /** 背景を暗くし、[place] が [FrameLayout] 上の座標へ置いた部品を出す。 */
    fun showAnchored(menu: View, place: (FrameLayout) -> Unit) {
        dismiss()
        val menuOverlay = FrameLayout(activity).apply {
            setBackgroundColor(activity.themePalette.scrimColor)
            elevation = activity.dpF(28)
            alpha = 0f
            setOnClickListener { dismiss() }
        }
        activity.root.addView(menuOverlay, FrameLayout.LayoutParams(-1, -1))
        place(menuOverlay)
        overlay = menuOverlay
        card = menu
        isAnchored = true
        activity.syncSystemBarAppearance(animate = true)
        menuOverlay.animate().alpha(1f).setDuration(120).start()
        menu.scaleX = 0.94f
        menu.scaleY = 0.94f
        menu.animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(DecelerateInterpolator()).start()
    }

    fun showCenterPopup(content: View, onDismiss: (() -> Unit)? = null) {
        dismiss()
        val sheetOverlay = FrameLayout(activity).apply {
            setBackgroundColor(activity.themePalette.scrimColor)
            elevation = activity.dpF(28)
            alpha = 0f
            setPadding(0, activity.lastTopInset, 0, maxOf(activity.lastBottomInset, activity.lastImeInset))
            setOnClickListener { dismiss() }
        }
        val popupCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.centerPopupCardBackground()
            elevation = activity.dpF(18)
            setPadding(activity.dp(22), activity.dp(20), activity.dp(22), activity.dp(18))
            setOnTouchListener { _, _ -> true }
            alpha = 0f
            scaleX = 0.92f
            scaleY = 0.92f
        }
        popupCard.addView(content)

        sheetOverlay.addView(popupCard, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.CENTER
            leftMargin = activity.dp(28)
            rightMargin = activity.dp(28)
        })
        activity.root.addView(sheetOverlay, FrameLayout.LayoutParams(-1, -1))
        overlay = sheetOverlay
        card = popupCard
        isCentered = true
        onDismissCallback = onDismiss
        activity.syncSystemBarAppearance(animate = true)

        sheetOverlay.animate().alpha(1f).setDuration(170).start()
        popupCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun showBottomSheet(content: View, onDismiss: (() -> Unit)? = null) {
        dismiss()
        isCentered = false
        val sheetOverlay = FrameLayout(activity).apply {
            setBackgroundColor(activity.themePalette.scrimColor)
            elevation = activity.dpF(28)
            alpha = 0f
            setPadding(0, activity.lastTopInset, 0, 0)
            setOnClickListener { dismiss() }
        }
        val sheetCard = BottomSheetCardLayout(activity).apply {
            background = activity.sheetCardBackground()
            setPadding(
                activity.dp(20),
                activity.dp(4),
                activity.dp(20),
                activity.dp(18) + maxOf(activity.lastBottomInset, activity.lastImeInset)
            )
            this.onDismiss = { dismiss() }
        }
        val handle = activity.sheetHandleView()
        sheetCard.handleArea = handle
        sheetCard.addView(handle)

        // 項目数が多い一覧ダイアログが画面外へはみ出さないよう ScrollView で包む。
        val maxScrollH = (activity.resources.displayMetrics.heightPixels * 0.72f).toInt()
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(maxScrollH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }
        sheetCard.nestedScrollView = scroll
        sheetCard.addView(scroll, LinearLayout.LayoutParams(-1, -2))

        sheetOverlay.addView(sheetCard, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
        })
        activity.root.addView(sheetOverlay, FrameLayout.LayoutParams(-1, -1))
        overlay = sheetOverlay
        card = sheetCard
        onDismissCallback = onDismiss
        activity.syncSystemBarAppearance(animate = true)

        sheetCard.translationY = activity.dpF(360)
        sheetOverlay.animate().alpha(1f).setDuration(180).start()
        sheetCard.post {
            // post 実行前に閉じられた場合の再アニメ化レースを防ぐ。
            if (overlay !== sheetOverlay) return@post
            sheetCard.translationY = sheetCard.height.toFloat().coerceAtLeast(activity.dpF(220))
            sheetCard.animate().translationY(0f).setDuration(220)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }
}

/** Undo 付きフローティングスナックバーの表示と自動消去を一元管理する。 */
internal class SnackbarPresenter(private val activity: MainActivity) : OverlayPanel {
    private var view: View? = null
    private var dismissRunnable: Runnable? = null

    override fun applyInsets(topInset: Int, bottomInset: Int, imeInset: Int) {
        val bar = view ?: return
        (bar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.bottomMargin = maxOf(bottomInset, imeInset, activity.dp(12)) + activity.dp(14)
            bar.layoutParams = lp
        }
    }

    override fun applyTheme(palette: ThemePalette) = Unit

    fun dismiss() {
        dismissRunnable?.let { activity.root.removeCallbacks(it) }
        dismissRunnable = null
        val current = view ?: return
        view = null
        current.animate().cancel()
        current.animate().alpha(0f).translationY(activity.dpF(24)).setDuration(150)
            .withEndAction { activity.root.removeView(current) }
            .start()
    }

    fun show(
        message: String,
        actionLabel: String? = null,
        durationMs: Long = if (actionLabel != null) 4_000L else 2_600L,
        onAction: (() -> Unit)? = null
    ) {
        dismiss()
        val palette = activity.themePalette
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = activity.rounded(palette.snackbarBg, 14, palette.snackbarBorder, strokeDp = 1)
            elevation = activity.dpF(26)
            setPadding(activity.dp(16), activity.dp(12), activity.dp(12), activity.dp(12))
            alpha = 0f
            translationY = activity.dpF(24)
        }
        bar.addView(TextView(activity).apply {
            text = message
            textSize = TextSize.LABEL
            setTextColor(activity.textMain)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (actionLabel != null) rightMargin = activity.dp(12)
            }
        })
        if (actionLabel != null && onAction != null) {
            bar.addView(TextView(activity).apply {
                text = actionLabel
                textSize = TextSize.LABEL
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentColor)
                setPadding(activity.dp(10), activity.dp(4), activity.dp(10), activity.dp(4))
                background = activity.rippleRounded(
                    ThemePaletteFactory.withAlpha(palette.accentColor, 0x28),
                    8
                )
                setOnClickListener {
                    activity.hapticTick(this)
                    dismiss()
                    onAction()
                }
            })
        }
        val lp = FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            leftMargin = activity.dp(16)
            rightMargin = activity.dp(16)
            bottomMargin = maxOf(activity.lastBottomInset, activity.lastImeInset, activity.dp(12)) + activity.dp(14)
        }
        activity.root.addView(bar, lp)
        view = bar
        bar.animate().alpha(1f).translationY(0f).setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .start()
        val task = Runnable { dismiss() }
        dismissRunnable = task
        activity.root.postDelayed(task, durationMs)
    }

    fun show(message: String, actionLabel: String = "元に戻す", onUndo: () -> Unit) {
        show(message = message, actionLabel = actionLabel, durationMs = 4_000L, onAction = onUndo)
    }
}
