package ai.muse.archproto

/**
 * Activity のライフサイクルと PiP 遷移の順序差（`onStop` と `onPictureInPictureModeChanged(false)`
 * の前後入れ替わり等）を吸収する純粋 Kotlin 状態機械。
 */
internal class PipLifecycleState {
    data class TransitionAction(
        val shouldMaskRestore: Boolean = false,
        val shouldStopDismissedMedia: Boolean = false
    )

    var isInPip: Boolean = false
        private set
    var isStopped: Boolean = false
        private set
    var isResumed: Boolean = false
        private set
    private var awaitingPostExitStop: Boolean = false

    fun onStart() {
        isStopped = false
        awaitingPostExitStop = false
    }

    fun onResume() {
        isResumed = true
        isStopped = false
        awaitingPostExitStop = false
    }

    fun onPause() {
        isResumed = false
    }

    fun onEnterPip() {
        isInPip = true
        awaitingPostExitStop = false
    }

    fun onExitPip(isChangingConfigurations: Boolean): TransitionAction {
        isInPip = false
        if (isStopped) {
            awaitingPostExitStop = false
            return TransitionAction(
                shouldMaskRestore = !isChangingConfigurations,
                shouldStopDismissedMedia = !isChangingConfigurations
            )
        }
        // OS / OEM によっては PiP 終了通知が onStop より先に届く。
        // 既に onResume 済みでなければ、直後に onStop が来た時点で終了とみなす。
        awaitingPostExitStop = !isResumed && !isChangingConfigurations
        return TransitionAction()
    }

    fun onStop(isChangingConfigurations: Boolean): TransitionAction {
        isStopped = true
        isResumed = false
        val dismissedAfterExit = !isInPip && awaitingPostExitStop && !isChangingConfigurations
        awaitingPostExitStop = false
        return TransitionAction(
            shouldMaskRestore = dismissedAfterExit,
            shouldStopDismissedMedia = dismissedAfterExit
        )
    }

    /** バックグラウンド待機中にメディアを停止した際、WebView とタイマーも休止すべきか。 */
    fun shouldPauseBackgroundWebViews(): Boolean = !isResumed && !isInPip
}
