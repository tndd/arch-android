package ai.muse.archproto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View

// 日付の見出しの件数の色。線の色は閲覧したスペースから決める。
private val historyColors = intArrayOf(
    0xFF70B5FF.toInt(), 0xFF51D8AD.toInt(), 0xFFFFA660.toInt(), 0xFFFF7975.toInt()
)
internal fun historyColor(level: Int): Int = historyColors[level]

/** スペースを記録していない履歴と、削除されたスペースの線の色。 */
internal const val UNKNOWN_SPACE_COLOR = 0xFF8A90AC.toInt()

private const val LINE_WIDTH_DP = 2f
/** 色が切り替わる区間の長さ。 */
private const val BLEND_DP = 16f

private fun RailDot.radiusDp(): Float = if (this == RailDot.GROUP) 8.4f else 5.5f

/** [center] を中心に [from] から [to] へ切り替える線を引く。 */
private fun Canvas.drawRailLine(paint: Paint, x: Float, y0: Float, y1: Float, from: Int, to: Int, center: Float, blend: Float) {
    if (y1 <= y0) return
    paint.color = from
    paint.shader = if (from == to) null else {
        LinearGradient(0f, center - blend / 2f, 0f, center + blend / 2f, from, to, Shader.TileMode.CLAMP)
    }
    drawLine(x, y0, x, y1, paint)
}

private fun View.railPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = LINE_WIDTH_DP * resources.displayMetrics.density
}

/** レールの点と、その上下の線の形と色。 */
internal data class RailStyle(
    val dot: RailDot,
    val color: Int,
    val topLine: TimelineLineStyle,
    val bottomLine: TimelineLineStyle,
    /** 線でつながる隣の点。日付の見出しを挟む側は null。 */
    val above: Pair<Int, RailDot>? = null,
    val below: Pair<Int, RailDot>? = null
)

/**
 * Draws the vertical timeline rail and visit dot for a library row.
 * - [TimelineLineStyle.SOLID]: continuous session (< 10 minutes apart, even across midnight)
 * - [TimelineLineStyle.DASHED]: same-day session break
 * - [TimelineLineStyle.NONE]: disconnected across days or timeline edge
 */
internal class TimelineRailView(context: Context) : View(context) {
    var style: RailStyle = RailStyle(RailDot.PLAIN, UNKNOWN_SPACE_COLOR, TimelineLineStyle.NONE, TimelineLineStyle.NONE)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** まとまりを開閉している間の、点の大きさの割合。 */
    var dotScale: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val solidPaint = railPaint()
    private val dashedPaint = railPaint().apply {
        color = Color.argb(148, 159, 166, 183)
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(2f * density, 5f * density), 0f)
    }
    private val linePath = Path()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun drawDashed(canvas: Canvas, cx: Float, y0: Float, y1: Float) {
        if (y1 <= y0) return
        linePath.reset()
        linePath.moveTo(cx, y0)
        linePath.lineTo(cx, y1)
        canvas.drawPath(linePath, dashedPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = style
        val cx = width / 2f
        val h = height.toFloat()
        val cy = h / 2f
        val radius = s.dot.radiusDp()
        val edge = radius * dotScale * density
        val blend = BLEND_DP * density
        // 行の境目が点と点の中央になる。点の大きさが違う分は、見えている線の中央へずらす。
        when (s.topLine) {
            TimelineLineStyle.SOLID -> {
                val (aboveColor, aboveDot) = s.above ?: (s.color to s.dot)
                val center = (aboveDot.radiusDp() - radius) / 2f * density
                canvas.drawRailLine(solidPaint, cx, 0f, cy - edge, aboveColor, s.color, center, blend)
            }
            TimelineLineStyle.DASHED -> drawDashed(canvas, cx, 0f, cy - edge)
            TimelineLineStyle.NONE -> Unit
        }
        when (s.bottomLine) {
            TimelineLineStyle.SOLID -> {
                val (belowColor, belowDot) = s.below ?: (s.color to s.dot)
                val center = h + (radius - belowDot.radiusDp()) / 2f * density
                canvas.drawRailLine(solidPaint, cx, cy + edge, h, s.color, belowColor, center, blend)
            }
            TimelineLineStyle.DASHED -> drawDashed(canvas, cx, cy + edge, h)
            TimelineLineStyle.NONE -> Unit
        }
        if (dotScale <= 0f) return
        dotPaint.color = s.color
        ringPaint.color = s.color
        val unit = dotScale * density
        when (s.dot) {
            RailDot.PLAIN -> canvas.drawCircle(cx, cy, 5.5f * unit, dotPaint)
            RailDot.GROUP -> {
                ringPaint.strokeWidth = 1.8f * unit
                canvas.drawCircle(cx, cy, 7.5f * unit, ringPaint)
                canvas.drawCircle(cx, cy, 3.5f * unit, dotPaint)
            }
            RailDot.CHILD -> {
                ringPaint.strokeWidth = 2.4f * unit
                canvas.drawCircle(cx, cy, 4.3f * unit, ringPaint)
            }
        }
    }
}

/**
 * Left-aligned rail column for a [HistoryTimelineBuilder.LibraryItem.DateHeader].
 * Draws a continuous vertical rail straight past the shifted date pill whenever
 * a browsing session crosses midnight.
 */
internal class TimelineDateRailView(context: Context) : View(context) {
    /** 上下の点の色。線が通らない時は null。 */
    var passThrough: Pair<Int, Int>? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val solidPaint = railPaint()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val (from, to) = passThrough ?: return
        val h = height.toFloat()
        canvas.drawRailLine(solidPaint, width / 2f, 0f, h, from, to, h / 2f, BLEND_DP * resources.displayMetrics.density)
    }
}
