package ai.muse.archproto

internal enum class PageSwipeMode {
    UNDECIDED,
    OPEN_SIDEBAR,
    NEW_PAGE_DRAG,
    PAGE_SCROLLING,
    PULL_TO_REFRESH,
    OVERSCROLL_TOP,
    OVERSCROLL_BOTTOM,
    IGNORED
}

internal enum class SidebarSwipeMode {
    UNDECIDED,
    HISTORY_DRAG,
    SPACE_PREV,
    SPACE_NEXT,
    CLOSE_SIDEBAR,
    IGNORED;

    val isTracking: Boolean
        get() = this == HISTORY_DRAG || this == SPACE_PREV || this == SPACE_NEXT || this == CLOSE_SIDEBAR
}

internal enum class PillSwipeMode {
    UNDECIDED,
    TRACKING_HISTORY,
    IGNORED
}

internal enum class HistoryDismissMode {
    UNDECIDED,
    DISMISSING,
    IGNORED
}

internal enum class CommandBarGestureMode {
    UNDECIDED,
    DISMISS_DRAG,
    IGNORED,
    SIDEBAR_FALLBACK,
    SWALLOW_LEFT_SWIPE
}

internal object GestureThresholds {
    const val SWIPE_SLOP_DP = 10
    const val VERTICAL_CANCEL_SLOP_DP = 12
    const val COMMAND_BAR_SWIPE_SLOP_DP = 14
    const val PAGE_SIDEBAR_TRIGGER_DP = 80
    const val COMMAND_BAR_SIDEBAR_TRIGGER_DP = 64
    const val HORIZONTAL_DOMINANCE_STRICT = 1.5f
    const val HORIZONTAL_DOMINANCE_RELAXED = 1.4f
}
