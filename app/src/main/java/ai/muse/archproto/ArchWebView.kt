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

    // PiP の実寸にページを縮めると Shorts が停止する。さらに Chromium の
    // 描画サイズだけが一拍遅れるため、元のビューポートを維持したまま
    // 中央の映像を小窓に合わせ、余白を親コンテナの外に逃がす。
    private var pageWidth = 0
    private var pageHeight = 0
    private var pipTransform = false
    internal val isPipTransformed: Boolean get() = pipTransform

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val pip = (context as? android.app.Activity)?.isInPictureInPictureMode == true
        if (pip && w > 0 && h > 0 && pageWidth > 0 && pageHeight > 0 && visibility == VISIBLE) {
            pipTransform = true
            val scale = maxOf(w.toFloat() / pageWidth, h.toFloat() / pageHeight)
            pivotX = 0f
            pivotY = 0f
            scaleX = scale
            scaleY = scale
            translationX = (w - pageWidth * scale) / 2f
            translationY = (h - pageHeight * scale) / 2f
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(pageWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(pageHeight, MeasureSpec.EXACTLY)
            )
        } else {
            if (!pip && w > 0 && h > 0) {
                pageWidth = w
                pageHeight = h
            }
            if (pipTransform) {
                pipTransform = false
                scaleX = 1f
                scaleY = 1f
                translationX = 0f
                translationY = 0f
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
