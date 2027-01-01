package ai.muse.archproto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.widget.LinearLayout

internal fun blendColors(base: Int, tint: Int, ratio: Float): Int {
    val r = ((Color.red(base) * (1f - ratio)) + (Color.red(tint) * ratio)).toInt().coerceIn(0, 255)
    val g = ((Color.green(base) * (1f - ratio)) + (Color.green(tint) * ratio)).toInt().coerceIn(0, 255)
    val b = ((Color.blue(base) * (1f - ratio)) + (Color.blue(tint) * ratio)).toInt().coerceIn(0, 255)
    return Color.rgb(r, g, b)
}

internal fun View.dpI(v: Int): Int = (v * resources.displayMetrics.density).toInt()
internal fun View.dpPx(v: Int): Float = v * resources.displayMetrics.density

internal class SliderIconView(
    context: Context,
    initialKnobColor: Int
) : View(context) {
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x9E, 0xA3, 0xA8, 0xC2)
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }
    private val knobFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = initialKnobColor
        style = Paint.Style.FILL
    }
    var lineColor: Int = Color.argb(0x9E, 0xA3, 0xA8, 0xC2)
        set(value) {
            if (field != value) {
                field = value
                linePaint.color = value
                invalidate()
            }
        }
    var knobColor: Int = initialKnobColor
        set(value) {
            if (field != value) {
                field = value
                knobFill.color = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val x0 = w * 0.25f
        val x1 = w * 0.75f
        val ys = floatArrayOf(h * 0.35f, h * 0.50f, h * 0.65f)
        val knobXs = floatArrayOf(w * 0.58f, w * 0.42f, w * 0.52f)
        val r = 2.0f * resources.displayMetrics.density
        for (i in ys.indices) {
            canvas.drawLine(x0, ys[i], x1, ys[i], linePaint)
            canvas.drawCircle(knobXs[i], ys[i], r, knobFill)
            canvas.drawCircle(knobXs[i], ys[i], r, linePaint)
        }
    }
}

/** Custom smooth capsule toggle replacing Android's stock Switch. */
internal class ArcToggleView(
    context: Context,
    private val accentColor: Int,
    private val offColor: Int,
    initialChecked: Boolean,
    private val onHaptic: (View) -> Unit,
    private val onChanged: (Boolean) -> Unit
) : View(context) {
    var isChecked: Boolean = initialChecked
        private set
    private var progress: Float = if (initialChecked) 1f else 0f
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    init {
        layoutParams = LinearLayout.LayoutParams(dpI(46), dpI(26))
        setOnClickListener {
            setChecked(!isChecked, animate = true)
            onHaptic(this)
            onChanged(isChecked)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Switch::class.java.name
        info.isCheckable = true
        info.isChecked = isChecked
    }

    private var progressAnimator: ValueAnimator? = null

    fun setChecked(checked: Boolean, animate: Boolean) {
        if (isChecked == checked && !animate) return
        isChecked = checked
        progressAnimator?.cancel()
        progressAnimator = null
        val target = if (checked) 1f else 0f
        if (!animate) {
            progress = target
            invalidate()
        } else {
            progressAnimator = ValueAnimator.ofFloat(progress, target).apply {
                duration = 170
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        progressAnimator?.cancel()
        progressAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        trackPaint.color = blendColors(offColor, accentColor, progress)
        canvas.drawRoundRect(0f, 0f, w, h, r, r, trackPaint)
        val pad = dpPx(3)
        val knobR = r - pad
        val cx = pad + knobR + (w - (pad + knobR) * 2f) * progress
        canvas.drawCircle(cx, r, knobR, knobPaint)
    }
}

/** Rounded chevron icon drawn on Canvas; rotates 0° (down) to 90° (left). */
internal class ChevronIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val dx = dpPx(5)
        val dy = dpPx(3)
        val path = Path().apply {
            moveTo(cx - dx, cy - dy * 0.6f)
            lineTo(cx, cy + dy)
            lineTo(cx + dx, cy - dy * 0.6f)
        }
        canvas.drawPath(path, paint)
    }
}

/** Compact (+folder) capsule button placed beside the space chevron. */
internal class AddFolderIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = height / 2f
        val px = dpPx(11)
        val pr = dpPx(3)
        canvas.drawLine(px - pr, cy, px + pr, cy, paint)
        canvas.drawLine(px, cy - pr, px, cy + pr, paint)
        val left = dpPx(19)
        val right = dpPx(32)
        val top = cy - dpPx(4)
        val bottom = cy + dpPx(5)
        val path = Path().apply {
            moveTo(left, top - dpPx(1))
            lineTo(left + dpPx(4), top - dpPx(1))
            lineTo(left + dpPx(6), top + dpPx(1))
            lineTo(right, top + dpPx(1))
            lineTo(right, bottom)
            lineTo(left, bottom)
            close()
        }
        canvas.drawPath(path, paint)
    }
}

/** Plus (+) icon drawn on Canvas. */
internal class PlusIconView(
    context: Context,
    tint: Int
) : View(context) {
    var tintColor: Int = tint
        set(value) {
            if (field != value) {
                field = value
                paint.color = value
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = 5.5f * resources.displayMetrics.density
        canvas.drawLine(cx - r, cy, cx + r, cy, paint)
        canvas.drawLine(cx, cy - r, cx, cy + r, paint)
    }
}

/** Small filled corner triangle indicator for Edge-style tab group pills. */
internal class GroupTriangleIconView(
    context: Context,
    tint: Int
) : View(context) {
    var expanded: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var tintColor: Int = tint
        set(value) {
            if (field != value) {
                field = value
                paint.color = value
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.FILL
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = 4.2f * resources.displayMetrics.density
        path.reset()
        if (expanded) {
            // Solid bottom-right corner triangle (◢), flush-balanced inside its bounds.
            path.moveTo(cx + r, cy - r)
            path.lineTo(cx + r, cy + r)
            path.lineTo(cx - r, cy + r)
        } else {
            // Compact right-pointing triangle, visually centered horizontally.
            path.moveTo(cx - r * 0.85f, cy - r)
            path.lineTo(cx + r * 0.85f, cy)
            path.lineTo(cx - r * 0.85f, cy + r)
        }
        path.close()
        canvas.drawPath(path, paint)
    }
}
internal class LockIconView(
    context: Context,
    tint: Int
) : View(context) {
    var tintColor: Int = tint
        set(value) {
            if (field != value) {
                field = value
                paint.color = value
                invalidate()
            }
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.35f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val archRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        archRect.set(cx - 2.6f * s, cy - 5f * s, cx + 2.6f * s, cy + 0.2f * s)
        canvas.drawArc(archRect, 180f, 180f, false, paint)
        canvas.drawLine(cx - 2.6f * s, cy - 2.4f * s, cx - 2.6f * s, cy - 0.5f * s, paint)
        canvas.drawLine(cx + 2.6f * s, cy - 2.4f * s, cx + 2.6f * s, cy - 0.5f * s, paint)
        canvas.drawRoundRect(
            cx - 4.1f * s, cy - 0.5f * s,
            cx + 4.1f * s, cy + 5f * s,
            1.4f * s, 1.4f * s, paint
        )
    }
}

/** Vector circular arrow icon for Reload action. */
internal class ReloadIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.55f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = dpPx(7)
        val rect = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, -55f, 290f, false, paint)
        val s = resources.displayMetrics.density
        val ax = cx + (Math.cos(Math.toRadians(-55.0)) * r).toFloat()
        val ay = cy + (Math.sin(Math.toRadians(-55.0)) * r).toFloat()
        canvas.drawLine(ax, ay, ax - 4.2f * s, ay - 0.4f * s, paint)
        canvas.drawLine(ax, ay, ax + 0.4f * s, ay - 4.2f * s, paint)
    }
}

/**
 * アドレス欄の再読込／停止ボタン。文字の「↻」はフォントの基線の都合で
 * 隣のアイコンより下にずれるため、中央を基準に描く。
 */
internal class AddressReloadIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    var tintColor: Int = tint
        set(value) {
            if (field != value) {
                field = value
                paint.color = value
                invalidate()
            }
        }
    var stopping: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        if (stopping) {
            val d = 4.5f * s
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, paint)
            canvas.drawLine(cx + d, cy - d, cx - d, cy + d, paint)
            return
        }
        val r = 5.8f * s
        canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -55f, 290f, false, paint)
        val ax = cx + (Math.cos(Math.toRadians(-55.0)) * r).toFloat()
        val ay = cy + (Math.sin(Math.toRadians(-55.0)) * r).toFloat()
        canvas.drawLine(ax, ay, ax - 3.4f * s, ay - 0.3f * s, paint)
        canvas.drawLine(ax, ay, ax + 0.3f * s, ay - 3.4f * s, paint)
    }
}

/**
 * iOS-style 12-spoke radial activity indicator for pull-to-refresh.
 *
 * Shows staged clockwise tick reveal as [progress] advances from 0 to 1,
 * switches to [armedColor] when fully pulled, and animates a rotating
 * fading trail while [spinning] is true.
 */
internal class IOSRefreshSpinnerView(
    context: Context,
    private var idleColor: Int,
    private var armedColor: Int
) : View(context) {
    private val tickCount = 12
    private var progress: Float = 0f
    private var armed: Boolean = false
    private var spinning: Boolean = false
    private var spinStep: Int = 0
    private var spinAnimator: android.animation.ValueAnimator? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    fun updateColors(idleColor: Int, armedColor: Int) {
        this.idleColor = idleColor
        this.armedColor = armedColor
        invalidate()
    }

    fun setProgress(progress: Float, armed: Boolean) {
        if (spinning) return
        val clamped = progress.coerceIn(0f, 1f)
        if (this.progress == clamped && this.armed == armed) return
        this.progress = clamped
        this.armed = armed
        invalidate()
    }

    fun setSpinning(active: Boolean) {
        if (spinning == active) return
        spinning = active
        if (active) {
            progress = 1f
            armed = true
            spinAnimator?.cancel()
            spinAnimator = android.animation.ValueAnimator.ofInt(0, tickCount).apply {
                duration = 780L
                repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { anim ->
                    val next = (anim.animatedValue as Int) % tickCount
                    if (next != spinStep) {
                        spinStep = next
                        invalidate()
                    }
                }
                start()
            }
        } else {
            spinAnimator?.cancel()
            spinAnimator = null
            spinStep = 0
        }
        invalidate()
    }

    fun reset() {
        setSpinning(false)
        progress = 0f
        armed = false
        invalidate()
    }

    override fun onDetachedFromWindow() {
        spinAnimator?.cancel()
        spinAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val outerR = minOf(cx, cy) * 0.90f
        val innerR = outerR * 0.48f
        val d = resources.displayMetrics.density
        paint.strokeWidth = (if (armed || spinning) 2.15f else 1.85f) * d
        val baseColor = if (armed || spinning) armedColor else idleColor
        val baseAlpha = android.graphics.Color.alpha(baseColor).coerceAtLeast(1)

        val exactTicks = progress * tickCount

        for (i in 0 until tickCount) {
            val alphaFraction = if (spinning) {
                val distance = (spinStep - i + tickCount) % tickCount
                // Leading spoke bright, trailing spokes smoothly decay like UIActivityIndicatorView.
                1f - (distance.toFloat() / tickCount) * 0.80f
            } else {
                when {
                    i + 1 <= exactTicks -> 1f
                    i < exactTicks -> (exactTicks - i).coerceIn(0f, 1f)
                    else -> 0f
                }
            }
            if (alphaFraction <= 0.02f) continue

            val angleDeg = -90.0 + i * (360.0 / tickCount)
            val rad = Math.toRadians(angleDeg)
            val cosA = Math.cos(rad).toFloat()
            val sinA = Math.sin(rad).toFloat()

            paint.color = android.graphics.Color.argb(
                (baseAlpha * alphaFraction).toInt().coerceIn(0, 255),
                android.graphics.Color.red(baseColor),
                android.graphics.Color.green(baseColor),
                android.graphics.Color.blue(baseColor)
            )
            canvas.drawLine(
                cx + cosA * innerR,
                cy + sinA * innerR,
                cx + cosA * outerR,
                cy + sinA * outerR,
                paint
            )
        }
    }
}

/** Vector overlapping squares icon for Copy action. */
internal class CopyIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val r = 1.8f * s
        val backPath = Path().apply {
            moveTo(cx - 6.8f * s, cy + 2.2f * s)
            lineTo(cx - 6.8f * s, cy - 5.2f * s)
            quadTo(cx - 6.8f * s, cy - 6.8f * s, cx - 5.2f * s, cy - 6.8f * s)
            lineTo(cx + 2.2f * s, cy - 6.8f * s)
        }
        canvas.drawPath(backPath, paint)
        canvas.drawRoundRect(
            cx - 3.2f * s, cy - 3.2f * s,
            cx + 6.8f * s, cy + 6.8f * s,
            r, r, paint
        )
    }
}

/** Vector iOS-style share icon (box with upward arrow). */
internal class ShareIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.55f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val tray = Path().apply {
            moveTo(cx - 3f * s, cy - 1.5f * s)
            lineTo(cx - 5.5f * s, cy - 1.5f * s)
            quadTo(cx - 6.8f * s, cy - 1.5f * s, cx - 6.8f * s, cy - 0.2f * s)
            lineTo(cx - 6.8f * s, cy + 5.8f * s)
            quadTo(cx - 6.8f * s, cy + 7.2f * s, cx - 5.4f * s, cy + 7.2f * s)
            lineTo(cx + 5.4f * s, cy + 7.2f * s)
            quadTo(cx + 6.8f * s, cy + 7.2f * s, cx + 6.8f * s, cy + 5.8f * s)
            lineTo(cx + 6.8f * s, cy - 0.2f * s)
            quadTo(cx + 6.8f * s, cy - 1.5f * s, cx + 5.5f * s, cy - 1.5f * s)
            lineTo(cx + 3f * s, cy - 1.5f * s)
        }
        canvas.drawPath(tray, paint)
        canvas.drawLine(cx, cy + 3f * s, cx, cy - 6.8f * s, paint)
        canvas.drawLine(cx - 3.4f * s, cy - 3.5f * s, cx, cy - 6.8f * s, paint)
        canvas.drawLine(cx + 3.4f * s, cy - 3.5f * s, cx, cy - 6.8f * s, paint)
    }
}

/** Vector desktop monitor icon for Desktop Site toggle. */
internal class DesktopIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.55f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        canvas.drawRoundRect(
            cx - 7.5f * s, cy - 6.2f * s,
            cx + 7.5f * s, cy + 3.4f * s,
            1.8f * s, 1.8f * s, paint
        )
        canvas.drawLine(cx, cy + 3.4f * s, cx, cy + 6.6f * s, paint)
        canvas.drawLine(cx - 4f * s, cy + 6.6f * s, cx + 4f * s, cy + 6.6f * s, paint)
    }
}
