package ai.muse.archproto

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** 長押しメニューの項目アイコン。開く項目は形が行き先(タブ／フォルダ)、破線が「裏で開く」を表す。 */
internal enum class MenuIcon { NEW_TAB, FOLDER, BACKGROUND_TAB, BACKGROUND_FOLDER, SAVE_IMAGE, COPY, PIN, RENAME, CLOSE, DELETE }

internal class MenuIconView(context: Context, private val icon: MenuIcon, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val dashed = Paint(paint).apply {
        strokeCap = Paint.Cap.BUTT
        pathEffect = DashPathEffect(floatArrayOf(3f, 2.6f), 0f)
    }

    /** 座標は 24×24。 */
    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / 24f, height / 24f)
        when (icon) {
            MenuIcon.NEW_TAB, MenuIcon.BACKGROUND_TAB -> {
                val outline = if (icon == MenuIcon.NEW_TAB) paint else dashed
                canvas.drawRoundRect(4f, 4f, 20f, 20f, 3f, 3f, outline)
                canvas.drawLine(12f, 9f, 12f, 15f, paint)
                canvas.drawLine(9f, 12f, 15f, 12f, paint)
            }
            MenuIcon.FOLDER, MenuIcon.BACKGROUND_FOLDER -> {
                val folder = Path().apply {
                    moveTo(3f, 18f)
                    lineTo(3f, 7f)
                    quadTo(3f, 5f, 5f, 5f)
                    lineTo(9f, 5f)
                    lineTo(11f, 8f)
                    lineTo(19f, 8f)
                    quadTo(21f, 8f, 21f, 10f)
                    lineTo(21f, 18f)
                    quadTo(21f, 20f, 19f, 20f)
                    lineTo(5f, 20f)
                    quadTo(3f, 20f, 3f, 18f)
                    close()
                }
                canvas.drawPath(folder, if (icon == MenuIcon.FOLDER) paint else dashed)
                canvas.drawLine(12f, 11f, 12f, 17f, paint)
                canvas.drawLine(9f, 14f, 15f, 14f, paint)
            }
            MenuIcon.SAVE_IMAGE -> {
                canvas.drawLine(12f, 4f, 12f, 15f, paint)
                canvas.drawLine(8f, 11f, 12f, 15f, paint)
                canvas.drawLine(16f, 11f, 12f, 15f, paint)
                canvas.drawLine(5f, 20f, 19f, 20f, paint)
            }
            MenuIcon.PIN -> {
                canvas.drawLine(8f, 4f, 16f, 4f, paint)
                canvas.drawPath(Path().apply {
                    moveTo(9.5f, 4f); lineTo(9.5f, 10f); lineTo(6f, 14.5f); lineTo(18f, 14.5f); lineTo(14.5f, 10f); lineTo(14.5f, 4f)
                }, paint)
                canvas.drawLine(12f, 14.5f, 12f, 21f, paint)
            }
            MenuIcon.RENAME -> {
                canvas.drawPath(Path().apply {
                    moveTo(4f, 20f); lineTo(5f, 15.5f); lineTo(16f, 4.5f); lineTo(19.5f, 8f); lineTo(8.5f, 19f); close()
                }, paint)
                canvas.drawLine(13.5f, 7f, 17f, 10.5f, paint)
            }
            MenuIcon.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, paint)
                canvas.drawLine(18f, 6f, 6f, 18f, paint)
            }
            MenuIcon.DELETE -> {
                canvas.drawLine(4f, 7f, 20f, 7f, paint)
                canvas.drawLine(9.5f, 4f, 14.5f, 4f, paint)
                canvas.drawPath(Path().apply { moveTo(6f, 7f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 7f) }, paint)
            }
            MenuIcon.COPY -> {
                canvas.drawRoundRect(9f, 9f, 20f, 20f, 2f, 2f, paint)
                val back = Path().apply {
                    moveTo(5f, 15f)
                    lineTo(5f, 6f)
                    quadTo(5f, 4f, 7f, 4f)
                    lineTo(15f, 4f)
                }
                canvas.drawPath(back, paint)
            }
        }
    }
}
