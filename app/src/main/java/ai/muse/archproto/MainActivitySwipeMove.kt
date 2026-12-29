package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.OneShotPreDrawListener

/** 一覧更新後の実際の移動先を使い、ドラッグと同じ行・タイル表示でつなぐ。 */
internal fun MainActivity.animateSwipeMove(source: View, tab: TabData, favorite: FavoriteData? = null) {
    val start = screenRect(source)
    val ghost = buildMorphGhostForTab(tab, start.width())
    val targetBox = when {
        favorite != null -> favBox
        tab.pinned -> pinnedBox
        else -> tabRecycler
    }
    refreshSidebarDynamic()
    OneShotPreDrawListener.add(root) {
        if (!sidebarOpen) return@add
        // 移動元の削除・移動先の追加アニメーションとの二重表示を避ける。
        (source.tag as? TabRowHolder)?.let { tabRecycler.itemAnimator?.endAnimation(it) }
        val target = if (favorite != null) {
            favBox.findViewWithTag<View>(favorite)
        } else if (tab.pinned) {
            pinnedBox.findViewWithTag<View>(tab)
        } else {
            (0 until tabRecycler.childCount).map { tabRecycler.getChildAt(it) }
                .firstOrNull { (it.tag as? TabRowHolder)?.tab == tab }
        }
        (target?.tag as? TabRowHolder)?.let { tabRecycler.itemAnimator?.endAnimation(it) }
        val visible = target?.takeIf { it.getGlobalVisibleRect(android.graphics.Rect()) }
        val end = screenRect(visible ?: targetBox)
        val origin = screenRect(root)
        root.addView(ghost, FrameLayout.LayoutParams(start.width(), tabRowH))
        visible?.alpha = 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            addUpdateListener {
                val t = it.animatedValue as Float
                if (favorite != null) ghost.applyMorph(t)
                ghost.x = start.left - origin.left + (end.left - start.left) * t
                ghost.y = start.top - origin.top + (end.top - start.top) * t
                if (visible == null) ghost.alpha = 1f - t
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    visible?.alpha = 1f
                    root.removeView(ghost)
                }
            })
            start()
        }
    }
}
