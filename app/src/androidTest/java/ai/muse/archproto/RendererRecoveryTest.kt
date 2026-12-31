package ai.muse.archproto

import android.content.Intent
import android.webkit.WebView
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 描画プロセス停止後に、破棄済みの WebView を参照し続けないことを確かめる。 */
class RendererRecoveryTest : UiJourneyTestBase() {
    @Test fun rendererDeathBehindNewTab_replacesCurrentWebView() {
        val context = instrumentation.targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(PKG)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        awaitState("seed state written", 30_000) { true }
        lateinit var old: WebView
        awaitCondition("seed page rendered") {
            var ready = false
            instrumentation.runOnMainSync {
                ready = activity.webView.progress == 100
            }
            ready
        }
        instrumentation.runOnMainSync {
            old = activity.webView
            // 新しいタブの画面では、直前の WebView を隠したまま現在の参照として持ち続ける。
            val tab = activity.state.openTab(NEW_TAB_URL, "新しいタブ", lastActiveTime = System.currentTimeMillis())
            activity.showTabWebView(tab)
            check(activity.webView === old)
            old.loadUrl("chrome://crash")
        }
        awaitCondition("描画プロセスの停止が通知される") {
            var removed = false
            instrumentation.runOnMainSync { removed = activity.webViewManager.ownerOf(old) == null }
            removed
        }
        awaitCondition("破棄済み WebView が現在の参照から外れる") {
            var replaced = false
            instrumentation.runOnMainSync { replaced = activity.webView !== old }
            replaced
        }
        instrumentation.runOnMainSync {
            assertNotNull(activity.webViewManager.ownerOf(activity.webView))
        }
    }
}
