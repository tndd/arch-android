package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator

// ---- タイルとタブを押した時の演出 (#157) --------------------------------------
// 指に隠れないよう深く沈め、光と波紋は指の外まで広げる。
// 押している間はビュー自身に描き、離した後の波紋はサイドバーに重ねて描く。
// 選択でタイルが作り直されても、波紋は途中で消えない。

/** サイドバーが閉じ始めるまでの間。波紋が見えてから閉じる。 */
internal const val PRESS_SETTLE_DELAY_MS = 160L

private const val SINK_MS = 86L
private const val BURST_MS = 500L

internal enum class PressShape(
    val radiusDp: Int,
    val sinkX: Float,
    val sinkY: Float,
    val bounce: Float,
    val glowRadiusDp: Int,
    val spreadDp: Int
) {
    TILE(15, 0.9f, 0.9f, 1.07f, 90, 14),
    ROW(10, 0.965f, 0.9f, 1.02f, 180, 10)
}

/** [view] に押し込みと光を付ける。押下状態に従うので、スクロールやドラッグで外れれば戻る。 */
internal fun MainActivity.installPressEffect(view: View, shape: PressShape, tint: Int? = null) {
    view.foreground = PressDrawable(this, view, shape, tint)
}

/** 押したことが確定した時の波紋と光沢。 */
internal fun MainActivity.pressBurst(view: View, shape: PressShape) {
    hapticTick(view)
    if (!ValueAnimator.areAnimatorsEnabled() || !view.isAttachedToWindow) return
    val bounds = Rect(0, 0, view.width, view.height)
    sidebar.offsetDescendantRectToMyCoords(view, bounds)
    val tint = (view.foreground as? PressDrawable)?.tint ?: themePalette.accentColor
    val burst = BurstDrawable(this, RectF(bounds), shape, tint)
    val spread = dp(shape.spreadDp + 4)
    burst.setBounds(bounds.left - spread, bounds.top - spread, bounds.right + spread, bounds.bottom + spread)
    sidebar.overlay.add(burst)
    ValueAnimator.ofFloat(0f, 1f).apply {
        duration = BURST_MS
        interpolator = LinearInterpolator()
        addUpdateListener { burst.progress = it.animatedFraction }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { sidebar.overlay.remove(burst) }
        })
        start()
    }
}

/** 暗い配色では白い光、明るい配色ではテーマ色の光。 */
private fun MainActivity.pressLight(alpha: Float): Int = ThemePaletteFactory.withAlpha(
    if (themePalette.isLight) themePalette.accentColor else 0xFFFFFFFF.toInt(),
    (alpha * 255).toInt()
)

private abstract class EffectDrawable : Drawable() {
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private class PressDrawable(
    private val activity: MainActivity,
    private val view: View,
    private val shape: PressShape,
    val tint: Int?
) : EffectDrawable() {
    private var pressed = false
    private var hotX = 0f
    private var hotY = 0f
    private var motion: AnimatorSet? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun isStateful(): Boolean = true

    override fun setHotspot(x: Float, y: Float) {
        hotX = x
        hotY = y
        if (pressed) invalidateSelf()
    }

    override fun onStateChange(state: IntArray): Boolean {
        val now = state.contains(android.R.attr.state_pressed)
        if (now == pressed) return false
        pressed = now
        if (now) sink() else spring()
        invalidateSelf()
        return true
    }

    private fun sink() {
        val fraction = if (view.width > 0) (hotX / view.width).coerceIn(0f, 1f) else 0.5f
        view.cameraDistance = activity.dpF(2000)
        animateTo(
            SINK_MS,
            ObjectAnimator.ofFloat(view, View.SCALE_X, shape.sinkX),
            ObjectAnimator.ofFloat(view, View.SCALE_Y, shape.sinkY),
            ObjectAnimator.ofFloat(view, View.ROTATION_Y, (fraction - 0.5f) * 14f)
        )
    }

    private fun spring() {
        fun bounce(property: android.util.Property<View, Float>, from: Float) =
            ObjectAnimator.ofPropertyValuesHolder(
                view,
                PropertyValuesHolder.ofKeyframe(
                    property,
                    Keyframe.ofFloat(0f, from),
                    Keyframe.ofFloat(0.55f, if (from < 1f) shape.bounce else 1f),
                    Keyframe.ofFloat(1f, 1f)
                )
            )
        animateTo(
            300L,
            bounce(View.SCALE_X, view.scaleX),
            bounce(View.SCALE_Y, view.scaleY),
            ObjectAnimator.ofFloat(view, View.ROTATION_Y, 0f)
        )
    }

    private fun animateTo(durationMs: Long, vararg animators: Animator) {
        motion?.cancel()
        motion = AnimatorSet().apply {
            playTogether(*animators)
            duration = durationMs
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    override fun draw(canvas: Canvas) {
        if (!pressed) return
        val radius = activity.dpF(shape.radiusDp)
        rect.set(bounds)
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            hotX, hotY, activity.dpF(shape.glowRadiusDp),
            activity.pressLight(if (activity.themePalette.isLight) 0.3f else 0.45f),
            activity.pressLight(0f), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = activity.dpF(2)
        paint.color = tint ?: activity.themePalette.accentColor
        rect.inset(activity.dpF(1), activity.dpF(1))
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
}

private class BurstDrawable(
    private val activity: MainActivity,
    private val target: RectF,
    private val shape: PressShape,
    private val tint: Int
) : EffectDrawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    var progress = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        val t = progress
        val radius = activity.dpF(shape.radiusDp)

        // 面の光は波紋より少し早く消える。
        val glow = (1f - t / 0.84f).coerceAtLeast(0f)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = activity.pressLight(0.22f * glow)
        canvas.drawRoundRect(target, radius, radius, paint)

        // 斜めの光沢が左から右へ抜ける。
        val sweep = t / 0.64f
        if (sweep < 1f) {
            val width = target.width()
            val x = target.left + width * (sweep * 2f - 1f)
            paint.shader = LinearGradient(
                x, target.top, x + width, target.top + width * 0.35f,
                intArrayOf(activity.pressLight(0f), activity.pressLight(0.4f * (1f - sweep)), activity.pressLight(0f)),
                floatArrayOf(0.3f, 0.5f, 0.7f), Shader.TileMode.CLAMP
            )
            paint.color = 0xFF000000.toInt()
            canvas.drawRoundRect(target, radius, radius, paint)
            paint.shader = null
        }

        // 輪郭は太さを保ったまま、四辺とも同じ幅だけ外へ広がる。
        val spread = activity.dpF(shape.spreadDp) * (1f - (1f - t) * (1f - t) * (1f - t))
        val fade = if (t < 0.12f) 0.4f + 0.6f * (t / 0.12f) else (1f - t) / 0.88f
        rect.set(target)
        rect.inset(-spread, -spread)
        paint.style = Paint.Style.STROKE
        for ((widthDp, strength) in listOf(6 to 0.25f, 2 to 1f)) {
            paint.strokeWidth = activity.dpF(widthDp)
            paint.color = ThemePaletteFactory.withAlpha(
                tint,
                (255 * strength * fade.coerceIn(0f, 1f)).toInt()
            )
            canvas.drawRoundRect(rect, radius + spread, radius + spread, paint)
        }
    }
}
