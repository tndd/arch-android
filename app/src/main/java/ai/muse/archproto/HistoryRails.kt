package ai.muse.archproto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View

// レール本体と日付をまたぐ線で同じ色・太さを使う。
private val sessionColors = intArrayOf(
    0xFFAA98FF.toInt(), 0xFF43CCB0.toInt(), 0xFFFFB76B.toInt(),
    0xFF72B8FF.toInt(), 0xFFFF90B2.toInt()
)
internal fun sessionColor(index: Int): Int = sessionColors[index % sessionColors.size]
private const val SOLID_WIDTH_DP = 3f

/**
 * Draws the vertical timeline rail and session dot for a library row.
 * - [TimelineLineStyle.SOLID]: continuous session (< 1 hour apart, even across midnight)
 * - [TimelineLineStyle.DASHED]: same-day session break (>= 1 hour apart)
 * - [TimelineLineStyle.NONE]: disconnected across days (>= 1 hour apart) or timeline edge
 */
internal class TimelineRailView(context: Context) : View(context) {
    var topLine: TimelineLineStyle = TimelineLineStyle.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var bottomLine: TimelineLineStyle = TimelineLineStyle.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var accentColor: Int = Color.rgb(0x5B, 0x8C, 0xFF)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var topContentOffsetPx: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = SOLID_WIDTH_DP * density
        strokeCap = Paint.Cap.ROUND
    }
    private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(2f * density, 5f * density), 0f)
    }
    private val linePath = Path()
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun drawSegment(canvas: Canvas, style: TimelineLineStyle, cx: Float, y0: Float, y1: Float) {
        if (style == TimelineLineStyle.NONE || y1 <= y0) return
        linePath.reset()
        linePath.moveTo(cx, y0)
        linePath.lineTo(cx, y1)
        when (style) {
            TimelineLineStyle.SOLID -> {
                solidPaint.color = accentColor
                canvas.drawPath(linePath, solidPaint)
            }
            TimelineLineStyle.DASHED -> {
                dashedPaint.color = Color.argb(148, 159, 166, 183)
                canvas.drawPath(linePath, dashedPaint)
            }
            TimelineLineStyle.NONE -> Unit
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val h = height.toFloat()
        // Center the dot vertically on the card body (accounting for extra session-break top spacing).
        val cy = topContentOffsetPx + (h - topContentOffsetPx) / 2f
        val dotR = 4.5f * density
        val glowR = 7.2f * density
        val gap = 2.8f * density

        drawSegment(canvas, topLine, cx, 0f, cy - dotR - gap)
        drawSegment(canvas, bottomLine, cx, cy + dotR + gap, h)

        val isolated = topLine == TimelineLineStyle.NONE && bottomLine == TimelineLineStyle.NONE
        glowPaint.color = ThemePaletteFactory.withAlpha(accentColor, if (isolated) 0x26 else 0x38)
        dotPaint.color = if (isolated) {
            ThemePaletteFactory.withAlpha(accentColor, 0xCC)
        } else {
            accentColor
        }
        canvas.drawCircle(cx, cy, glowR, glowPaint)
        canvas.drawCircle(cx, cy, dotR, dotPaint)
    }
}

/**
 * Left-aligned rail column for a [HistoryTimelineBuilder.LibraryItem.DateHeader].
 * Draws a continuous vertical rail straight past the shifted date pill whenever
 * a browsing session crosses midnight (< 1 hour between entries across days).
 */
internal class TimelineDateRailView(context: Context) : View(context) {
    var passThroughLine: TimelineLineStyle = TimelineLineStyle.NONE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var accentColor: Int = Color.rgb(0x5B, 0x8C, 0xFF)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = SOLID_WIDTH_DP * density
        strokeCap = Paint.Cap.BUTT
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (passThroughLine != TimelineLineStyle.SOLID) return
        val cx = width / 2f
        solidPaint.color = accentColor
        canvas.drawLine(cx, 0f, cx, height.toFloat(), solidPaint)
    }
}
