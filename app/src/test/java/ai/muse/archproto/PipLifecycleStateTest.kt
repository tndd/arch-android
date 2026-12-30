package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipLifecycleStateTest {

    @Test
    fun stopBeforeExitPip_masksRestoreAndStopsDismissedMedia() {
        val state = PipLifecycleState()
        state.onStart()
        state.onResume()
        state.onPause()
        state.onEnterPip()

        val stopAction = state.onStop(isChangingConfigurations = false)
        assertFalse(stopAction.shouldMaskRestore)
        assertFalse(stopAction.shouldStopDismissedMedia)
        assertTrue(state.isStopped)

        val exitAction = state.onExitPip(isChangingConfigurations = false)
        assertTrue(exitAction.shouldMaskRestore)
        assertTrue(exitAction.shouldStopDismissedMedia)
        assertTrue(state.shouldPauseBackgroundWebViews())
    }

    @Test
    fun exitPipBeforeStop_masksRestoreAndStopsDismissedMediaOnStop() {
        val state = PipLifecycleState()
        state.onStart()
        state.onResume()
        state.onPause()
        state.onEnterPip()

        val exitAction = state.onExitPip(isChangingConfigurations = false)
        assertFalse(exitAction.shouldMaskRestore)
        assertFalse(exitAction.shouldStopDismissedMedia)

        val stopAction = state.onStop(isChangingConfigurations = false)
        assertTrue(stopAction.shouldMaskRestore)
        assertTrue(stopAction.shouldStopDismissedMedia)
        assertTrue(state.shouldPauseBackgroundWebViews())
    }

    @Test
    fun maximizePip_doesNotMaskOrStopEvenOnSubsequentBackgroundStop() {
        val state = PipLifecycleState()
        state.onStart()
        state.onResume()
        state.onPause()
        state.onEnterPip()

        val exitAction = state.onExitPip(isChangingConfigurations = false)
        assertFalse(exitAction.shouldMaskRestore)
        assertFalse(exitAction.shouldStopDismissedMedia)

        state.onResume()
        assertFalse(state.shouldPauseBackgroundWebViews())

        state.onPause()
        val laterStop = state.onStop(isChangingConfigurations = false)
        assertFalse(laterStop.shouldMaskRestore)
        assertFalse(laterStop.shouldStopDismissedMedia)
    }

    @Test
    fun resumeBeforeExitPip_doesNotTriggerFalseDismissOnLaterStop() {
        val state = PipLifecycleState()
        state.onStart()
        state.onResume()
        state.onPause()
        state.onEnterPip()

        state.onResume()
        val exitAction = state.onExitPip(isChangingConfigurations = false)
        assertFalse(exitAction.shouldMaskRestore)
        assertFalse(exitAction.shouldStopDismissedMedia)

        state.onPause()
        val laterStop = state.onStop(isChangingConfigurations = false)
        assertFalse(laterStop.shouldMaskRestore)
        assertFalse(laterStop.shouldStopDismissedMedia)
    }

    @Test
    fun configChangeDuringPipExit_neverStopsMediaOrMasks() {
        val state = PipLifecycleState()
        state.onStart()
        state.onResume()
        state.onPause()
        state.onEnterPip()

        assertFalse(state.onExitPip(isChangingConfigurations = true).shouldStopDismissedMedia)
        val stopAction = state.onStop(isChangingConfigurations = true)
        assertFalse(stopAction.shouldMaskRestore)
        assertFalse(stopAction.shouldStopDismissedMedia)
    }

    @Test
    fun normalBackgroundStopWithoutPip_doesNotMaskOrStopPip() {
        val state = PipLifecycleState()
        state.onStart()
        state.onResume()
        state.onPause()

        val stopAction = state.onStop(isChangingConfigurations = false)
        assertFalse(stopAction.shouldMaskRestore)
        assertFalse(stopAction.shouldStopDismissedMedia)
        assertTrue(state.shouldPauseBackgroundWebViews())
    }
}
