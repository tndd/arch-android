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
