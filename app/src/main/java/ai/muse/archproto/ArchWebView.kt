package ai.muse.archproto

import android.content.Context
import android.view.View
import android.webkit.WebView

/**
 * WebView subclass that keeps its Chromium window visibility as VISIBLE while
 * background media playback is enabled and active, preventing YouTube and other
 * HTML5 players from suspending audio when the app moves to the background.
 */
internal class ArchWebView(
    context: Context,
    private val shouldKeepVisibleInBackground: () -> Boolean
) : WebView(context) {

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
