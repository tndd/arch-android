package ai.muse.archproto

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

private const val TONE_ANIM_MS = 220L

/**
 * ページの明暗を切り替える1行。「このサイトのみ」が点いている間は、
 * 同じアイコンとスイッチがこのサイトだけの設定になる。
 */
internal class PageToneRow(
    private val activity: MainActivity,
    private val url: String?,
    trackColor: Int
) : LinearLayout(activity) {
    private val segment = ToneSegment(activity, trackColor) { mode -> update { copy(mode = mode, enabled = true) } }
    private val sitePill = SitePill(activity, trackColor)
    private val toggle = ArcToggleView(
        activity, activity.themePalette.accentColor, activity.themePalette.switchOffTrack,
        current().enabled, activity::hapticTick
    ) { on -> update { copy(enabled = on) } }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(8), activity.dp(7), activity.dp(14), activity.dp(7))
        addView(segment, LayoutParams(0, activity.dp(TOUCH_TARGET_DP), 1f))
        if (url != null) {
            addView(sitePill, LayoutParams(-2, activity.dp(TOUCH_TARGET_DP)).apply { leftMargin = activity.dp(8) })
            sitePill.setOnClickListener {
                activity.hapticTick(it)
                activity.state.setSitePageToneEnabled(url, !isSiteOnly())
                changed()
            }
        }
        toggle.contentDescription = "ページの明暗"
        addView(toggle, LayoutParams(activity.dp(46), activity.dp(26)).apply { leftMargin = activity.dp(12) })
        sync(animate = false)
    }

    private fun isSiteOnly() = activity.state.sitePageTone(url) != null

    private fun current(): PageTone = activity.state.pageToneForUrl(url)

    private fun update(change: PageTone.() -> PageTone) {
        activity.state.updatePageTone(url, current().change())
        changed()
    }

    private fun changed() {
        activity.saveState()
        activity.applyPageTone()
        sync(animate = true)
    }

    private fun sync(animate: Boolean) {
        val tone = current()
        segment.show(tone.mode, tone.enabled, animate)
        sitePill.show(isSiteOnly(), animate)
        if (toggle.isChecked != tone.enabled) toggle.setChecked(tone.enabled, animate)
    }
}

/** 0〜1 の値を今の位置から滑らかに動かす。 */
private class Glide(private val onChange: (Float) -> Unit) {
    var value = 0f
        private set
    private var animator: ValueAnimator? = null

    fun to(target: Float, animate: Boolean) {
        animator?.cancel()
        animator = null
        if (!animate) {
            value = target
            onChange(target)
            return
        }
        animator = ValueAnimator.ofFloat(value, target).apply {
            duration = TONE_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                value = it.animatedValue as Float
                onChange(value)
            }
            start()
        }
    }

    fun cancel() = animator?.cancel() ?: Unit
}

/** アイコン3つの切り替え。選択の背景が横に滑って移る。 */
private class ToneSegment(
    private val activity: MainActivity,
    trackColor: Int,
    onSelect: (PageToneMode) -> Unit
) : LinearLayout(activity) {
    private val inset = activity.dpF(3)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = activity.themePalette.tileSelectedBg }
    private val icons = PageToneMode.entries.map { ToneIconView(activity, it, activity.textMain) }
    private val position = Glide { at ->
        icons.forEachIndexed { i, icon ->
            icon.alpha = 1f - 0.45f * kotlin.math.abs(at - i).coerceAtMost(1f)
        }
        invalidate()
    }

    init {
        background = activity.rounded(trackColor, 11)
        setPadding(inset.toInt(), inset.toInt(), inset.toInt(), inset.toInt())
        PageToneMode.entries.forEachIndexed { i, mode ->
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER
                contentDescription = mode.label
                addView(icons[i], LayoutParams(activity.dp(22), activity.dp(22)))
                setOnClickListener {
                    activity.hapticTick(it)
                    onSelect(mode)
                }
            }, LayoutParams(0, -1, 1f))
        }
    }

    fun show(mode: PageToneMode, enabled: Boolean, animate: Boolean) {
        position.to(mode.ordinal.toFloat(), animate)
        for (i in 0 until childCount) getChildAt(i).isSelected = enabled && i == mode.ordinal
        val target = if (enabled) 1f else 0.45f
        animate().cancel()
        if (animate) animate().alpha(target).setDuration(TONE_ANIM_MS).start() else alpha = target
    }

    override fun dispatchDraw(canvas: Canvas) {
        val cell = (width - inset * 2) / childCount
        val left = inset + cell * position.value
        val r = activity.dpF(9)
        canvas.drawRoundRect(left, inset, left + cell, height - inset, r, r, thumb)
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        position.cancel()
        super.onDetachedFromWindow()
    }
}

private class SitePill(activity: MainActivity, private val offColor: Int) : TextView(activity) {
    private val accent = activity.themePalette.accentColor
    private val onText = activity.textMain
    private val offText = activity.muted
    private val stroke = activity.dp(1)
    private val argb = ArgbEvaluator()
    private val shape: GradientDrawable = activity.rounded(offColor, 11)
    private val amount = Glide { f ->
        fun mix(from: Int, to: Int) = argb.evaluate(f, from, to) as Int
        shape.setColor(mix(offColor, ThemePaletteFactory.withAlpha(accent, 0x3D)))
        shape.setStroke(stroke, mix(ThemePaletteFactory.withAlpha(accent, 0), accent))
        setTextColor(mix(offText, onText))
    }

    init {
        text = "このサイトのみ"
        textSize = TextSize.SMALL
        maxLines = 1
        gravity = Gravity.CENTER
        background = shape
        setPadding(activity.dp(10), 0, activity.dp(10), 0)
    }

    fun show(active: Boolean, animate: Boolean) {
        isSelected = active
        amount.to(if (active) 1f else 0f, animate)
    }

    override fun onDetachedFromWindow() {
        amount.cancel()
        super.onDetachedFromWindow()
    }
}

private class ToneIconView(context: Context, private val mode: PageToneMode, tint: Int) : View(context) {
    private val s = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * s
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val moon = android.graphics.Path().apply {
        // 円から、右上にずらした円を切り欠いた三日月。
        addCircle(0f, 0f, 7.2f * s, android.graphics.Path.Direction.CW)
        op(android.graphics.Path().apply {
            addCircle(4.2f * s, -3.4f * s, 6.2f * s, android.graphics.Path.Direction.CW)
        }, android.graphics.Path.Op.DIFFERENCE)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        when (mode) {
            PageToneMode.LIGHT -> {
                canvas.drawCircle(0f, 0f, 3.6f * s, paint)
                for (i in 0 until 8) {
                    val a = Math.PI * i / 4
                    val dx = cos(a).toFloat() * s
                    val dy = sin(a).toFloat() * s
                    canvas.drawLine(dx * 6.4f, dy * 6.4f, dx * 8.4f, dy * 8.4f, paint)
                }
            }
            PageToneMode.DARK -> canvas.drawPath(moon, paint)
            PageToneMode.DEVICE -> {
                canvas.drawRoundRect(-4.8f * s, -8f * s, 4.8f * s, 8f * s, 2f * s, 2f * s, paint)
                canvas.drawLine(-1.2f * s, 5.4f * s, 1.2f * s, 5.4f * s, paint)
            }
        }
    }
}
