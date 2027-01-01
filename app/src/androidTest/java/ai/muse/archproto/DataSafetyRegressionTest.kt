package ai.muse.archproto

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.webkit.GeolocationPermissions
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** ダウンロードで残る空タブ、状態ファイル破損時の履歴、位置情報の拒否の扱いを確認する。 */
class DataSafetyRegressionTest : UiJourneyTestBase() {
    private lateinit var activity: MainActivity

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun start() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(PKG, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        ) as MainActivity
        awaitCondition("最初のページの表示") {
            main { activity.webView.progress == 100 && !activity.webView.url.isNullOrBlank() }
        }
        SystemClock.sleep(500)
    }

    @Test fun downloadInNewWindow_leavesNoEmptyTab() {
        start()
        val source = main { activity.webView }
        val tabs = main { activity.space.tabs.map { it.id } }
        val activeId = main { activity.space.activeTabId }
        main {
            source.evaluateJavascript(
                "document.body.innerHTML='<a href=\"https://download.invalid/a.zip\" target=\"_blank\" " +
                    "style=\"position:fixed;inset:0\">download</a>'", null
            )
        }
        // 固定時間の待ちでは低速な端末で描画が間に合わないため、書き換えた内容が描画されるまで待つ。
        val drawn = java.util.concurrent.CountDownLatch(1)
        main {
            source.postVisualStateCallback(0, object : android.webkit.WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) = drawn.countDown()
            })
        }
        assertTrue("書き換えたページの描画", drawn.await(15, java.util.concurrent.TimeUnit.SECONDS))
        // 新しいウィンドウは利用者の操作がないと開かない。
        val center = main {
            val xy = IntArray(2)
            source.getLocationOnScreen(xy)
            xy[0] + source.width / 2 to xy[1] + source.height / 2
        }
        // 新しいウィンドウはすぐ閉じることがあり、表示中の WebView を見る方法では見逃す。
        // タブを開くと必ず進む ID の連番で、開いたことを確かめる。
        val nextId = main { activity.state.idSeq }
        device.click(center.first, center.second)
        awaitCondition("新しいウィンドウ") { main { activity.state.idSeq > nextId } }
        awaitCondition("元のタブに戻る") {
            main { activity.space.tabs.map { it.id } == tabs && activity.webView === source }
        }
        main { assertEquals(activeId, activity.space.activeTabId) }
    }

    @Test fun corruptStateFile_keepsSeparateHistory() {
        val dir = File(instrumentation.targetContext.cacheDir, "corrupt").apply { deleteRecursively(); mkdirs() }
        File(dir, "arch-state.json").writeText("{broken")
        File(dir, "arch-history.json").writeText("""[{"title":"残る","url":"https://example.invalid/","time":1}]""")
        val loaded = main { StateStore(dir).load(seedForTest = false) }
        assertEquals(listOf("https://example.invalid/"), loaded.history.map { it.url })
        assertTrue(File(dir, "arch-state.corrupt.json").exists())
    }

    @Test fun dialogButtons_answerOnlyOnce() {
        start()
        main {
            var answers = 0
            activity.showDarkDialog("確認", android.view.View(activity), positiveLabel = "はい",
                negativeLabel = "いいえ", onNegative = { answers++ }, onDismiss = { answers++ }, onPositive = { answers++ })
            fun find(view: android.view.View, text: String): android.view.View? {
                if (view is android.widget.TextView && view.text.toString() == text) return view
                val group = view as? android.view.ViewGroup ?: return null
                return (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it), text) }
            }
            val sheet = activity.activeSheetOverlay!!
            val no = find(sheet, "いいえ")!!
            val yes = find(sheet, "はい")!!
            // 閉じるアニメーション中の押し直しを再現する。
            no.performClick()
            no.performClick()
            yes.performClick()
            assertEquals(1, answers)
        }
    }

    @Test fun deniedAndroidLocationPermission_isNotRememberedForSite() {
        start()
        var result: Pair<Boolean, Boolean>? = null
        main {
            activity.state.setSitePermission("example.com", SITE_PERM_LOCATION, true)
            activity.webPermissions.handleGeolocationPermissionRequest("https://example.com", GeolocationPermissions.Callback { _, allow, retain ->
                result = allow to retain
            })
            activity.onRequestPermissionsResult(
                MainActivity.RUNTIME_PERMISSION_REQ_CODE,
                arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION),
                intArrayOf(PackageManager.PERMISSION_DENIED)
            )
        }
        assertEquals("拒否はこの回だけ", false to false, result)
        device.pressBack()
    }
}
