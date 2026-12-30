package ai.muse.archproto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

// ---- Action, navigation & settings vector icon views -----------------------

/** Desktop-Arc style archive box icon (lid + box + handle slit). */
internal class ArchiveBoxIconView(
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
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val lidW = dpPx(16)
        val lidH = dpPx(4)
        val bodyW = dpPx(14)
        val bodyH = dpPx(10)
        val r = dpPx(2)
        canvas.drawRoundRect(
            cx - lidW / 2f, cy - dpPx(7),
            cx + lidW / 2f, cy - dpPx(7) + lidH,
            r, r, paint
        )
        canvas.drawRoundRect(
            cx - bodyW / 2f, cy - dpPx(3),
            cx + bodyW / 2f, cy - dpPx(3) + bodyH,
            r, r, paint
        )
        canvas.drawLine(cx - dpPx(3), cy + dpPx(1), cx + dpPx(3), cy + dpPx(1), paint)
    }
}

/** Two stacked horizontal bars icon for Stock (outline when unstocked, filled when stocked). */
internal class StockStackIconView(
    context: Context,
    tint: Int = Color.WHITE,
    initialFilled: Boolean = false
) : View(context) {
    var filled: Boolean = initialFilled
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val halfW = 7.6f * s
        val barH = 4.6f * s
        val gap = 2.6f * s
        val r = 1.8f * s
        val top1 = cy - gap / 2f - barH
        val top2 = cy + gap / 2f
        val paint = if (filled) fillPaint else strokePaint
        canvas.drawRoundRect(cx - halfW, top1, cx + halfW, top1 + barH, r, r, paint)
        canvas.drawRoundRect(cx - halfW, top2, cx + halfW, top2 + barH, r, r, paint)
    }
}

/** SF-Symbols-inspired bookmark icon for Stock (outline when unstocked, filled when stocked). */
internal class BookmarkIconView(
    context: Context,
    tint: Int = Color.WHITE,
    initialFilled: Boolean = false
) : View(context) {
    var filled: Boolean = initialFilled
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val left = cx - 6f * s
        val right = cx + 6f * s
        val top = cy - 7.5f * s
        val bottom = cy + 7.5f * s
        val r = 2f * s
        val path = Path().apply {
            moveTo(left + r, top)
            lineTo(right - r, top)
            quadTo(right, top, right, top + r)
            lineTo(right, bottom)
            lineTo(cx, bottom - 4.2f * s)
            lineTo(left, bottom)
            lineTo(left, top + r)
            quadTo(left, top, left + r, top)
            close()
        }
        if (filled) canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
    }
}

/** SF-Symbols-inspired 2x2 grid icon for Tiles (outline when not in grid, filled when added). */
internal class Grid2x2IconView(
    context: Context,
    tint: Int = Color.WHITE,
    initialFilled: Boolean = false
) : View(context) {
    var filled: Boolean = initialFilled
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.55f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val cell = 6.2f * s
        val gap = 3.2f * s
        val total = cell * 2 + gap
        val startX = cx - total / 2f
        val startY = cy - total / 2f
        val r = 1.5f * s
        val p = if (filled) fillPaint else strokePaint
        for (row in 0..1) {
            for (col in 0..1) {
                val l = startX + col * (cell + gap)
                val t = startY + row * (cell + gap)
                canvas.drawRoundRect(l, t, l + cell, t + cell, r, r, p)
            }
        }
    }
}

/** Simple pencil icon for renaming a tab. */
internal class PencilIconView(
    context: Context,
    tint: Int = Color.WHITE
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val path = Path().apply {
            moveTo(cx - 6.5f * s, cy + 6.5f * s)
            lineTo(cx - 5.2f * s, cy + 2.0f * s)
            lineTo(cx + 3.2f * s, cy - 6.4f * s)
            lineTo(cx + 6.4f * s, cy - 3.2f * s)
            lineTo(cx - 2.0f * s, cy + 5.2f * s)
            close()
        }
        canvas.drawPath(path, paint)
        canvas.drawLine(
            cx + 1.2f * s, cy - 4.4f * s,
            cx + 4.4f * s, cy - 1.2f * s,
            paint
        )
    }
}

internal class SearchIconView(
    context: Context,
    initialTint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = initialTint
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    var tintColor: Int = initialTint
        set(value) {
            if (field != value) {
                field = value
                paint.color = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = resources.displayMetrics.density
        val cx = width / 2f - 1.5f * s
        val cy = height / 2f - 1.5f * s
        val r = minOf(width, height) * 0.27f
        canvas.drawCircle(cx, cy, r, paint)
        val off = r * 0.72f
        canvas.drawLine(cx + off, cy + off, cx + off + 4.8f * s, cy + off + 4.8f * s, paint)
    }
}

internal class GlobeIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) * 0.36f
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawOval(cx - r * 0.48f, cy - r, cx + r * 0.48f, cy + r, paint)
        canvas.drawLine(cx - r, cy, cx + r, cy, paint)
    }
}

/** Minimalist gear icon for opening Detailed Settings. */
internal class SettingsGearIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val innerR = 2.6f * s
        val outerR = 5.6f * s
        val toothOuter = 7.4f * s
        canvas.drawCircle(cx, cy, innerR, paint)
        canvas.drawCircle(cx, cy, outerR, paint)
        for (i in 0 until 8) {
            val angle = Math.toRadians(i * 45.0)
            val cos = Math.cos(angle).toFloat()
            val sin = Math.sin(angle).toFloat()
            canvas.drawLine(
                cx + cos * outerR, cy + sin * outerR,
                cx + cos * toothOuter, cy + sin * toothOuter,
                paint
            )
        }
    }
}

/** Crisp shield icon for Ad Blocker quick toggle chip. */
internal class ShieldIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val path = Path().apply {
            moveTo(cx, cy - 7.2f * s)
            lineTo(cx + 6.0f * s, cy - 4.6f * s)
            lineTo(cx + 6.0f * s, cy + 0.4f * s)
            quadTo(cx + 5.6f * s, cy + 5.2f * s, cx, cy + 7.4f * s)
            quadTo(cx - 5.6f * s, cy + 5.2f * s, cx - 6.0f * s, cy + 0.4f * s)
            lineTo(cx - 6.0f * s, cy - 4.6f * s)
            close()
        }
        canvas.drawPath(path, paint)
    }
}

/** Crescent moon icon for Dark Mode quick toggle chip. */
internal class MoonIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val r = 6.4f * s
        val outer = RectF(cx - r, cy - r, cx + r, cy + r)
        val path = Path().apply {
            arcTo(outer, 52f, 224f, true)
            quadTo(
                cx - 1.2f * s,
                cy + 1.2f * s,
                cx + r * Math.cos(Math.toRadians(52.0)).toFloat(),
                cy + r * Math.sin(Math.toRadians(52.0)).toFloat()
            )
        }
        canvas.drawPath(path, paint)
    }
}

/** Overflow three-dots icon for Space actions menu. */
internal class MoreDotsIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = 1.9f * resources.displayMetrics.density
        val gap = 6.2f * resources.displayMetrics.density
        canvas.drawCircle(cx - gap, cy, r, paint)
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawCircle(cx + gap, cy, r, paint)
    }
}

/** Left arrow icon for full-screen Detailed Settings back button. */
internal class BackArrowIconView(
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
        strokeWidth = 1.85f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        canvas.drawLine(cx - 6f * s, cy, cx + 6f * s, cy, paint)
        canvas.drawLine(cx - 6f * s, cy, cx - 0.8f * s, cy - 5.2f * s, paint)
        canvas.drawLine(cx - 6f * s, cy, cx - 0.8f * s, cy + 5.2f * s, paint)
    }
}

/** Crisp document lines icon for Reader Mode toggle. */
internal class ReaderIconView(
    context: Context,
    tint: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        canvas.drawRoundRect(
            cx - 6.2f * s, cy - 7.4f * s,
            cx + 6.2f * s, cy + 7.4f * s,
            2f * s, 2f * s, paint
        )
        canvas.drawLine(cx - 3.4f * s, cy - 3.2f * s, cx + 3.4f * s, cy - 3.2f * s, paint)
        canvas.drawLine(cx - 3.4f * s, cy, cx + 3.4f * s, cy, paint)
        canvas.drawLine(cx - 3.4f * s, cy + 3.2f * s, cx + 1.4f * s, cy + 3.2f * s, paint)
    }
}

/** Minimalist split-pane sidebar toggle icon (filled left pane when pinned). */
internal class SidebarPinIconView(
    context: Context,
    tint: Int,
    initialPinned: Boolean = false
) : View(context) {
    var pinned: Boolean = initialPinned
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
                strokePaint.color = value
                fillPaint.color = value
                invalidate()
            }
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.55f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val left = cx - 8.2f * s
        val right = cx + 8.2f * s
        val top = cy - 6.4f * s
        val bottom = cy + 6.4f * s
        val splitX = left + 5.8f * s
        if (pinned) {
            canvas.drawRoundRect(left, top, splitX + 1.2f * s, bottom, 2f * s, 2f * s, fillPaint)
        }
        canvas.drawRoundRect(left, top, right, bottom, 2.2f * s, 2.2f * s, strokePaint)
        canvas.drawLine(splitX, top, splitX, bottom, strokePaint)
    }
}

/** Compact speaker icon for tabs playing audio (tap to pause/mute). */
internal class SpeakerIconView(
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
        strokeWidth = 1.55f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = resources.displayMetrics.density
        val body = Path().apply {
            moveTo(cx - 6.2f * s, cy - 2.3f * s)
            lineTo(cx - 3.2f * s, cy - 2.3f * s)
            lineTo(cx + 0.4f * s, cy - 5.2f * s)
            lineTo(cx + 0.4f * s, cy + 5.2f * s)
            lineTo(cx - 3.2f * s, cy + 2.3f * s)
            lineTo(cx - 6.2f * s, cy + 2.3f * s)
            close()
        }
        canvas.drawPath(body, paint)
        val innerWave = RectF(cx - 0.5f * s, cy - 3.0f * s, cx + 4.3f * s, cy + 3.0f * s)
        val outerWave = RectF(cx + 0.4f * s, cy - 5.2f * s, cx + 6.8f * s, cy + 5.2f * s)
        canvas.drawArc(innerWave, -45f, 90f, false, paint)
        canvas.drawArc(outerWave, -48f, 96f, false, paint)
    }
}
