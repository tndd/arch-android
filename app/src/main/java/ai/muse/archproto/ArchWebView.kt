package ai.muse.archproto

import android.content.Context
import android.view.View
import android.webkit.WebView

/** バックグラウンド再生中は Chromium に非表示を通知しない。 */
internal class ArchWebView(
    context: Context,
    private val shouldKeepVisibleInBackground: () -> Boolean
) : WebView(context) {
    init {
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    var onScrollProbeEvaluation: (() -> Unit)? = null

    // 小窓の実寸にページを縮めると Shorts が再生を止めるため、ページの解像度を
    // 維持し、PiP の比率に合わせた WebView 全体を同じ比率で縮小表示する。
    private var pageLongEdge = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val edge = maxOf(w, h)
        val pip = (context as? android.app.Activity)?.isInPictureInPictureMode == true
        if (pip && w > 0 && h > 0 && pageLongEdge > edge && visibility == VISIBLE) {
            val scale = edge.toFloat() / pageLongEdge
            pivotX = 0f
            pivotY = 0f
            scaleX = scale
            scaleY = scale
            super.onMeasure(
                MeasureSpec.makeMeasureSpec((w / scale).toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((h / scale).toInt(), MeasureSpec.EXACTLY)
            )
        } else {
            if (!pip && edge > 0) pageLongEdge = edge
            if (scaleX != 1f) {
                scaleX = 1f
                scaleY = 1f
                if (android.os.Build.VERSION.SDK_INT >= 28) resetPivot()
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if ((visibility == View.GONE || visibility == View.INVISIBLE) &&
            shouldKeepVisibleInBackground()
        ) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }
}
