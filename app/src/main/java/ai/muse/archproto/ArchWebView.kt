package ai.muse.archproto

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.webkit.WebView

/** バックグラウンド再生中は Chromium に非表示を通知しない。 */
internal class ArchWebView(
    context: Context,
    private val isActivityStopped: () -> Boolean = { false },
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
    internal val isRestoringAfterPip: Boolean get() = pipRestore != null

    // 停止中に DOM を戻しても、復帰直後は PiP の描画が残り得る。
    // WebView は描画し続け、通常ページのフレームが用意できるまで覆う。
    private var pipRestore: PipRestore? = null

    fun resetPipTransform() {
        if (!pipTransform) return
        pipTransform = false
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        if (android.os.Build.VERSION.SDK_INT >= 28) resetPivot()
    }

    fun restoreAfterPipDismiss(
        script: String,
        restoreToken: Long = 0L,
        onScriptEvaluated: (() -> Unit)? = null
    ) {
        cancelPipRestore()
        val restore = PipRestore(token = restoreToken)
        pipRestore = restore
        invalidate()
        evaluateJavascript(script) { raw ->
            if (pipRestore === restore && raw != "\"pending\"") {
                restore.layoutRestored = true
                restore.requestFrameIfReady()
            }
            onScriptEvaluated?.invoke()
        }
    }

    fun maskUntilNextFrame(pendingToken: Long = 0L) {
        val current = pipRestore
        if (current != null && (pendingToken == 0L || current.token == pendingToken)) return
        cancelPipRestore()
        val restore = PipRestore(token = pendingToken).apply {
            layoutRestored = pendingToken == 0L
        }
        pipRestore = restore
        invalidate()
    }

    fun markPipLayoutRestored(token: Long) {
        val restore = pipRestore ?: return
        if (token != 0L && restore.token != token) return
        restore.layoutRestored = true
        restore.requestFrameIfReady()
    }

    fun cancelPipRestore() {
        val restore = pipRestore ?: return
        removeCallbacks(restore)
        pipRestore = null
        invalidate()
    }

    private inner class PipRestore(val token: Long) : VisualStateCallback(), Runnable {
        var layoutRestored = false
        var drawing = false
        private var requested = false

        fun requestFrameIfReady() {
            if (requested || !layoutRestored || !drawing) return
            requested = true
            postVisualStateCallback(0L, this)
        }

        override fun onComplete(requestId: Long) = run()

        override fun run() {
            if (pipRestore === this) cancelPipRestore()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val restore = pipRestore ?: return
        val parentColor = ((parent as? View)?.background as? ColorDrawable)?.color
            ?.takeIf { android.graphics.Color.alpha(it) > 0 }
            ?: android.graphics.Color.BLACK
        canvas.drawColor(parentColor)
        val isVisibleWindowDraw = isAttachedToWindow &&
            windowVisibility == View.VISIBLE &&
            !isActivityStopped() &&
            (!isHardwareAccelerated || canvas.isHardwareAccelerated)
        if (!restore.drawing && isVisibleWindowDraw) {
            restore.drawing = true
            // レンダラーが応答しない場合の保険。停止中の時間は含めない。
            postDelayed(restore, 1500L)
            restore.requestFrameIfReady()
        }
    }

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
            resetPipTransform()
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
