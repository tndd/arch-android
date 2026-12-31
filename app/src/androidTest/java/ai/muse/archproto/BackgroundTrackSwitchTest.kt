package ai.muse.archproto

import android.content.Intent
import android.os.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Test

/** バックグラウンドの曲送りで「メディアなし」が挟まっても、再生の対象を手放さない。 */
class BackgroundTrackSwitchTest : UiJourneyTestBase() {
    @Test fun emptyReportInBackground_waitsForNextTrackThenStops() {
        val context = instrumentation.targetContext
        // 再生の通知で許可ダイアログが出ると、後続の実行の画面を塞ぐ。
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val intent = context.packageManager.getLaunchIntentForPackage(PKG)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        awaitState("seed state written", 30_000) { true }
        val pip = activity.webViewManager.pipMedia
        var tabId = -1L
        lateinit var report: (Boolean, String) -> Unit
        instrumentation.runOnMainSync {
            activity.state.backgroundPlayback = true
            tabId = activity.state.activeDisplayTabId()!!
            // ページ側の通知を、JS インターフェースと同じ入口から送る。
            val bridge = pip.createJsBridge(tabId, activity.webView, "t")
            val method = bridge.javaClass.methods.first { it.name == "onMediaStateAuth" }
            method.isAccessible = true
            report = { playing, id ->
                method.invoke(bridge, "t", playing, playing, "曲", "", "", 0L, 60L, 0, 0, id)
            }
            report(true, "top:1")
            pip.lifecycle.onStop(false)
            report(false, "top:1")
            assertEquals(tabId, pip.activeMediaTabId)
            report(true, "top:2")
        }
        SystemClock.sleep(16_000)
        instrumentation.runOnMainSync {
            assertEquals("次の曲が始まれば停止予約は取り消す", tabId, pip.activeMediaTabId)
            report(false, "top:2")
        }
        awaitCondition("次の曲がなければ停止する", 25_000) {
            var stopped = false
            instrumentation.runOnMainSync { stopped = pip.activeMediaTabId == -1L }
            stopped
        }
        instrumentation.runOnMainSync { pip.lifecycle.onStart() }
    }
}
