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

    var onEdgeOverscroll: ((deltaY: Int, atBottom: Boolean) -> Unit)? = null
    var isManualOverscrollActive: () -> Boolean = { false }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if ((visibility == View.GONE || visibility == View.INVISIBLE) &&
            shouldKeepVisibleInBackground()
        ) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }

    override fun overScrollBy(
        deltaX: Int,
        deltaY: Int,
        scrollX: Int,
        scrollY: Int,
        scrollRangeX: Int,
        scrollRangeY: Int,
        maxOverScrollX: Int,
        maxOverScrollY: Int,
        isTouchEvent: Boolean
    ): Boolean {
        val result = super.overScrollBy(
            deltaX, deltaY, scrollX, scrollY,
            scrollRangeX, scrollRangeY, maxOverScrollX, maxOverScrollY, isTouchEvent
        )
        // Fire a subtle spring rebound only when momentum scrolling hits top/bottom edge.
        if (!isTouchEvent && !isManualOverscrollActive() && deltaY != 0) {
            val hitTop = deltaY < 0 && scrollY <= 0
            val hitBottom = deltaY > 0 && scrollY >= scrollRangeY && scrollRangeY > 0
            if (hitTop || hitBottom) {
                onEdgeOverscroll?.invoke(deltaY, hitBottom)
            }
        }
        return result
    }
}
