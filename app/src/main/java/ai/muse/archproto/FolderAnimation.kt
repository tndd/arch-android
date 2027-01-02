package ai.muse.archproto

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt

// ---- フォルダの開閉 (#155) ------------------------------------------------------
// 中の行の高さを 0 から行の高さまで伸び縮みさせる。下の行は高さに合わせて動く。

private const val FOLDER_ANIM_MS = 200L

/** 開閉の途中にあるフォルダと、その行がどこまで開いているか (0〜1)。 */
internal data class FolderReveal(val folderId: Long, val fraction: Float)

internal fun MainActivity.folderRowHeight(folderId: Long?): Int {
    val reveal = folderReveal
    return if (reveal != null && reveal.folderId == folderId) (tabRowH * reveal.fraction).roundToInt() else tabRowH
}

/** 行の高さを開閉の進み具合に合わせる。再利用した行にも毎回適用する。 */
internal fun MainActivity.applyFolderRowHeight(row: View, folderId: Long?) {
    val params = row.layoutParams ?: return
    val height = folderRowHeight(folderId)
    row.alpha = if (row.alpha == 0f) 0f else folderReveal?.takeIf { it.folderId == folderId }?.fraction?.coerceAtLeast(0.01f) ?: 1f
    // 開閉の途中は中身が行の高さからはみ出すので切り抜く。
    row.clipBounds = if (folderReveal?.folderId == folderId && folderId != null) {
        Rect(-row.resources.displayMetrics.widthPixels, 0, row.resources.displayMetrics.widthPixels * 2, height)
    } else {
        null
    }
    if (params.height != height) {
        params.height = height
        row.layoutParams = params
    }
}

private fun MainActivity.applyFolderReveal(folderId: Long, fraction: Float) {
    folderReveal = FolderReveal(folderId, fraction)
    for (index in 0 until pinnedBox.childCount) {
        val row = pinnedBox.getChildAt(index)
        if ((row.tag as? TabData)?.folderId == folderId) applyFolderRowHeight(row, folderId)
    }
    for (index in 0 until tabRecycler.childCount) {
        val row = tabRecycler.getChildAt(index)
        if ((row.tag as? TabRowHolder)?.tab?.folderId == folderId) applyFolderRowHeight(row, folderId)
    }
}

/** 見出しの行を押した時の開閉。[rebuild] は今の状態で一覧を作り直す。 */
internal fun MainActivity.toggleFolder(folder: FolderData, header: View, rebuild: () -> Unit) {
    folderAnimator?.end()
    if (!ValueAnimator.areAnimatorsEnabled()) {
        folder.expanded = !folder.expanded
        saveState()
        rebuild()
        return
    }
    val opening = !folder.expanded
    // 一覧の標準の出入りの動きは、高さの動きと重なるので開閉の間だけ止める。
    val itemAnimator = tabRecycler.itemAnimator
    tabRecycler.itemAnimator = null
    (((header as? LinearLayout)?.getChildAt(0) as? FrameLayout)?.getChildAt(0) as? ViewGroup)
        ?.let { it.getChildAt(0) as? GroupTriangleIconView }
        ?.expanded = opening
    if (opening) {
        folder.expanded = true
        saveState()
        folderReveal = FolderReveal(folder.id, 0f)
        rebuild()
    }
    folderAnimator = ValueAnimator.ofFloat(if (opening) 0f else 1f, if (opening) 1f else 0f).apply {
        duration = FOLDER_ANIM_MS
        interpolator = DecelerateInterpolator()
        addUpdateListener { applyFolderReveal(folder.id, it.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                folderAnimator = null
                if (opening) {
                    applyFolderReveal(folder.id, 1f)
                    folderReveal = null
                } else {
                    folder.expanded = false
                    folderReveal = null
                    saveState()
                    rebuild()
                }
                // 作り直した一覧が配置されてから、標準の動きを戻す。
                tabRecycler.post { tabRecycler.post { tabRecycler.itemAnimator = itemAnimator } }
            }
        })
        start()
    }
}
