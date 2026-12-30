package ai.muse.archproto

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs

// ---- Unified swipeable tab-row chrome & touch handling ---------------------

internal fun MainActivity.buildSwipeRowWrap(
    layoutParams: ViewGroup.LayoutParams,
    isPinned: Boolean,
    isFav: Boolean,
    face: View,
    onArchive: () -> Unit,
    onRename: () -> Unit,
    onPin: () -> Unit,
    onFav: () -> Unit,
    resolveTab: () -> TabData?,
    claimParentOnDown: Boolean
): FrameLayout {
    val wrap = FrameLayout(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
        this.layoutParams = layoutParams
    }
    // Inner swipe container so folder indentation shifts and clips the entire
    // swipeable row (face + action buttons) without colliding with the folder bar.
    val swipeArea = FrameLayout(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = true
    }
    val rightActions = buildRightSwipeActions(
        onArchive = onArchive,
        onRename = onRename
    )
    swipeArea.addView(
        rightActions,
        FrameLayout.LayoutParams(dp(MainActivity.SWIPE_ACTIONS_WIDTH_DP), tabRowH).apply {
            gravity = Gravity.END
        }
    )
    val leftActions = buildLeftSwipeActions(
        isPinned = isPinned,
        isFav = isFav,
        onPin = onPin,
        onFav = onFav
    )
    swipeArea.addView(
        leftActions,
        FrameLayout.LayoutParams(dp(MainActivity.SWIPE_ACTIONS_WIDTH_DP), tabRowH).apply {
            gravity = Gravity.START
        }
    )
    swipeArea.addView(face, FrameLayout.LayoutParams(-1, tabRowH))
    wrap.addView(swipeArea, FrameLayout.LayoutParams(-1, tabRowH))
    installUnifiedTabRowSwipe(face, resolveTab = resolveTab, claimParentOnDown = claimParentOnDown)
    return wrap
}

internal fun MainActivity.buildRightSwipeActions(
    onArchive: () -> Unit,
    onRename: () -> Unit
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    visibility = View.INVISIBLE
    addView(
        swipeActionButton(
            ArchiveBoxIconView(this@buildRightSwipeActions, Color.WHITE),
            roundedSide(archiveRed, 12, 0, 0, 12),
            MainActivity.SWIPE_DESC_ARCHIVE,
            rightMarginDp = MainActivity.SWIPE_ACTION_GAP_DP,
            onClick = onArchive
        )
    )
    addView(
        swipeActionButton(
            PencilIconView(this@buildRightSwipeActions, Color.WHITE),
            roundedSide(renameSlate, 0, 12, 12, 0),
            MainActivity.SWIPE_DESC_RENAME,
            onClick = onRename
        )
    )
}

internal fun MainActivity.buildLeftSwipeActions(
    isPinned: Boolean,
    isFav: Boolean,
    onPin: () -> Unit,
    onFav: () -> Unit
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    visibility = View.INVISIBLE
    addView(
        swipeActionButton(
            StockStackIconView(this@buildLeftSwipeActions, Color.WHITE, isPinned),
            roundedSide(pinBlue, 12, 0, 0, 12),
            if (isPinned) MainActivity.SWIPE_DESC_UNSTOCK else MainActivity.SWIPE_DESC_STOCK,
            rightMarginDp = MainActivity.SWIPE_ACTION_GAP_DP,
            onClick = onPin
        )
    )
    addView(
        swipeActionButton(
            Grid2x2IconView(this@buildLeftSwipeActions, Color.WHITE, isFav),
            roundedSide(favGold, 0, 12, 12, 0),
            if (isFav) MainActivity.SWIPE_DESC_UNGRID else MainActivity.SWIPE_DESC_GRID,
            onClick = onFav
        )
    )
}

internal fun MainActivity.swipeActionButton(
    icon: View,
    bg: GradientDrawable,
    description: String,
    rightMarginDp: Int = 0,
    onClick: () -> Unit
): View {
    val box = FrameLayout(this).apply {
        background = bg
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(dp(MainActivity.SWIPE_ACTION_BUTTON_WIDTH_DP), tabRowH).apply {
            if (rightMarginDp > 0) rightMargin = dp(rightMarginDp)
        }
        setOnClickListener { onClick() }
    }
    box.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24)).apply {
        gravity = Gravity.CENTER
    })
    return box
}

internal fun MainActivity.rowOpaqueSwipeColor(): Int = themePalette.rowSwipeSurface

internal fun MainActivity.resolveFaceTab(face: View): TabData? =
    (face.tag as? TabData)
        ?: ((face.parent as? View)?.tag as? TabRowHolder)?.tab
        ?: ((face.parent?.parent as? View)?.tag as? TabRowHolder)?.tab

internal fun MainActivity.isFaceActiveTab(face: View): Boolean {
    if (state.activeFavoriteTabId != -1L) return false
    val tab = resolveFaceTab(face)
    return tab != null && space.activeTab()?.id == tab.id
}

/**
 * Show/hide the swipe action layers behind [face]. Keeping them INVISIBLE
 * while closed lets inactive rows stay completely transparent so no dark box
 * shows against the themed sidebar.
 */
internal fun MainActivity.setRowSwipeLayersVisible(face: View, visible: Boolean) {
    val wrap = face.parent as? ViewGroup
    if (wrap != null) {
        for (i in 0 until wrap.childCount) {
            val child = wrap.getChildAt(i)
            if (child !== face) {
                child.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            }
        }
    }
    val active = isFaceActiveTab(face)
    face.background = when {
        active -> rippleRounded(themePalette.tileSelectedBg, 10)
        visible -> rounded(rowOpaqueSwipeColor(), 10)
        else -> rippleBorderless(10)
    }
}

internal fun MainActivity.closeSwipeRow(v: View) {
    v.animate().cancel()
    v.animate().translationX(0f).setDuration(MainActivity.SWIPE_ANIM_DURATION_MS)
        .withEndAction {
            if (v.translationX == 0f) {
                setRowSwipeLayersVisible(v, false)
            }
        }
        .start()
    if (openSwipeView === v) openSwipeView = null
}

internal fun MainActivity.settleSwipeRow(face: View, revealW: Int, archiveW: Int, vx: Float = 0f) {
    val tx = face.translationX
    val minFling = dpF(16)
    val flingVel = dpF(480)
    face.animate().cancel()
    val openRight = HorizontalSwipeDecision.shouldCommit(
        travelPx = tx,
        velocityPxPerSec = vx,
        distanceThresholdPx = revealW * MainActivity.SWIPE_SNAP_THRESHOLD_RATIO,
        minFlingDistancePx = minFling,
        flingVelocityPxPerSec = flingVel
    )
    val openLeft = HorizontalSwipeDecision.shouldCommit(
        travelPx = -tx,
        velocityPxPerSec = -vx,
        distanceThresholdPx = archiveW * MainActivity.SWIPE_SNAP_THRESHOLD_RATIO,
        minFlingDistancePx = minFling,
        flingVelocityPxPerSec = flingVel
    )
    when {
        openRight -> {
            face.animate().translationX(revealW.toFloat())
                .setDuration(MainActivity.SWIPE_ANIM_DURATION_MS).start()
            openSwipeView = face
        }
        openLeft -> {
            face.animate().translationX(-archiveW.toFloat())
                .setDuration(MainActivity.SWIPE_ANIM_DURATION_MS).start()
            openSwipeView = face
        }
        else -> closeSwipeRow(face)
    }
}

/**
 * Unified horizontal swipe + vertical drag-start touch listener shared by both
 * pinned shelf rows and RecyclerView flow/folder tab rows.
 * - Horizontal movement (> 6dp) reveals left (stock/grid) or right (archive/rename) buttons.
 * - Vertical movement (> 6dp) immediately starts a unified tab drag across shelf/flow/grid.
 * - [claimParentOnDown] claims the stream up front for RecyclerView rows so vertical drags
 *   never lose the race to RecyclerView's scroll touchSlop.
 */
internal fun MainActivity.installUnifiedTabRowSwipe(
    face: View,
    resolveTab: () -> TabData?,
    claimParentOnDown: Boolean
) {
    val revealW = dp(MainActivity.SWIPE_REVEAL_OFFSET_DP)
    val archiveW = dp(MainActivity.SWIPE_REVEAL_OFFSET_DP)
    var downRawX = 0f
    var downRawY = 0f
    var startTx = 0f
    var decided = false
    var horizontal = false
    var dragging = false
    var trackingTouch = false
    val velocity = HorizontalSwipeTracker()

    fun beginTouch() {
        if (!trackingTouch) {
            trackingTouch = true
            activeRowTouchCount++
        }
    }

    fun endTouch(triggerDeferred: Boolean = true) {
        if (trackingTouch) {
            trackingTouch = false
            activeRowTouchCount = (activeRowTouchCount - 1).coerceAtLeast(0)
            if (triggerDeferred && !sidebarInteractionBusy && sidebarRefreshDeferred) {
                sidebarRefreshDeferred = false
                face.post { if (!sidebarInteractionBusy) refreshSidebarDynamic() }
            }
        }
    }

    face.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            endTouch(triggerDeferred = false)
        }
    })

    fun swipeEnd(vx: Float = 0f) = settleSwipeRow(face, revealW, archiveW, vx)

    face.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginTouch()
                velocity.begin(ev)
                v.animate().cancel()
                openSwipeView?.let { if (it !== v) closeSwipeRow(it) }
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastTouchRawX = ev.rawX
                lastTouchRawY = ev.rawY
                startTx = v.translationX
                decided = false
                horizontal = false
                dragging = false
                if (claimParentOnDown) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeSheetOverlay != null || (dragInProgress && !dragging)) {
                    return@setOnTouchListener false
                }
                velocity.track(ev)
                lastTouchRawX = ev.rawX
                lastTouchRawY = ev.rawY
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                when {
                    dragging -> {
                        dragMove(ev.rawX, ev.rawY)
                        true
                    }
                    !decided && abs(dy) > dpF(6) && abs(dy) > abs(dx) -> {
                        val tab = resolveTab()
                        if (tab != null) {
                            decided = true
                            dragging = true
                            v.cancelLongPress()
                            v.animate().cancel()
                            if (v.translationX != 0f) {
                                v.translationX = 0f
                                setRowSwipeLayersVisible(v, false)
                                if (openSwipeView === v) openSwipeView = null
                            }
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            beginTabDrag(v, tab, downRawX, downRawY)
                            dragMove(ev.rawX, ev.rawY)
                            true
                        } else {
                            false
                        }
                    }
                    else -> {
                        if (!decided && abs(dx) > dpF(6) && abs(dx) >= abs(dy)) {
                            decided = true
                            horizontal = true
                            v.cancelLongPress()
                            v.animate().cancel()
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            setRowSwipeLayersVisible(v, true)
                        }
                        if (horizontal) {
                            v.translationX =
                                (startTx + dx).coerceIn(-archiveW.toFloat(), revealW.toFloat())
                            true
                        } else {
                            false
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                val vx = velocity.finishAndGetXVelocity(ev)
                when {
                    dragging -> {
                        dragging = false
                        endTouch(triggerDeferred = false)
                        endDrag(ev.rawX, ev.rawY, downRawX, downRawY)
                        if (!sidebarInteractionBusy && sidebarRefreshDeferred) {
                            sidebarRefreshDeferred = false
                            refreshSidebarDynamic()
                        }
                        true
                    }
                    horizontal -> {
                        endTouch(triggerDeferred = false)
                        swipeEnd(vx)
                        true
                    }
                    else -> {
                        endTouch()
                        false
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                velocity.release()
                when {
                    dragging -> {
                        dragging = false
                        endTouch(triggerDeferred = false)
                        cancelDrag()
                        if (!sidebarInteractionBusy && sidebarRefreshDeferred) {
                            sidebarRefreshDeferred = false
                            refreshSidebarDynamic()
                        }
                        true
                    }
                    horizontal -> {
                        endTouch(triggerDeferred = false)
                        swipeEnd(0f)
                        true
                    }
                    else -> {
                        endTouch()
                        false
                    }
                }
            }
            else -> false
        }
    }
}
