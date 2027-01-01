package ai.muse.archproto

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.WebView
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** タブ遷移・閲覧履歴・画面の再生成・サイト権限で起きた不具合の再発を防ぐ。 */
class TabNavigationRegressionTest : UiJourneyTestBase() {
    private lateinit var activity: MainActivity
    private val app get() = instrumentation.targetContext.applicationContext as OfflineApplication

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun start(configure: Intent.() -> Unit = {}) {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(PKG, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
                .apply(configure)
        ) as MainActivity
        awaitCondition("最初のページの表示") {
            main { activity.webView.progress == 100 && !activity.webView.url.isNullOrBlank() }
        }
        SystemClock.sleep(500)
    }

    private fun recreate(): MainActivity {
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        main { activity.recreate() }
        val next = instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as MainActivity
        awaitCondition("再生成後の準備") { main { next.uiReady } }
        return next
    }

    private fun js(view: WebView, code: String) = main { view.evaluateJavascript(code, null) }

    private fun open(url: String) {
        main {
            app.serve(TAB, url, "T:$url")
            activity.webView.loadUrl(url)
        }
        awaitCondition("$url の表示") {
            main { activity.webView.url == url && activity.webView.progress == 100 && urls().firstOrNull() == url }
        }
    }

    private fun tab(id: Long) = activity.findTabById(id)!!
    private fun urls() = activity.state.history.map { it.url }

    /** [TAB] を裏に回して描画プロセスの停止と同じ経路で破棄し、もう一度表示する。 */
    private fun loseRendererAndReturn() = main {
        activity.selectTab(tab(OTHER))
        activity.webViewManager.recoverRenderer(TAB, activity.webViewManager.pool[TAB]!!)
        activity.selectTab(tab(TAB))
    }

    private fun saveTabStates() = main {
        activity.webViewManager.onActivityPause()
        activity.webViewManager.onActivityResume()
    }

    /** ページ全体を覆うリンクを実際に長押しする。 */
    private fun longPressLink(pageUrl: String, linkUrl: String) {
        open(pageUrl)
        js(activity.webView, "document.body.innerHTML='<a href=\"$linkUrl\" style=\"position:fixed;inset:0\">link</a>'")
        SystemClock.sleep(500)
        val spot = main { IntArray(2).also { activity.webView.getLocationOnScreen(it) }
            .let { it[0] + activity.webView.width / 2 to it[1] + activity.webView.height / 2 } }
        // 同じ位置へのスワイプは長押しになる(1ステップは約5ms)。
        device.swipe(spot.first, spot.second, spot.first, spot.second, 240)
        assertTrue("リンクのメニュー", device.wait(Until.hasObject(By.text("新しいタブで開く")), 5_000))
    }

    @Test fun linkLongPress_opensInFolderOfCurrentTab() {
        start()
        longPressLink(PAGE_A, PAGE_B)
        assertFalse("未分類のタブでは出さない", device.hasObject(By.text("フォルダで開く")))
        assertFalse(device.hasObject(By.text("バックグラウンドでフォルダで開く")))
        device.pressBack()
        val folderId = main {
            val folder = activity.state.createFolder("Read", 0xFF5B8CFF.toInt(), true)
            tab(TAB).pinTo(folder.id)
            folder.id
        }
        longPressLink(PAGE_A, PAGE_B)
        device.findObject(By.text("バックグラウンドでフォルダで開く")).click()
        awaitCondition("裏で開いたフォルダ内のタブ") {
            main {
                activity.space.activeTab()!!.id == TAB &&
                    activity.space.tabs.any { it.id != TAB && it.folderId == folderId && it.url == PAGE_B }
            }
        }

        longPressLink(PAGE_A, PAGE_B)
        device.findObject(By.text("フォルダで開く")).click()
        awaitCondition("フォルダ内のタブ") {
            main {
                val opened = activity.space.activeTab()!!
                opened.id != TAB && opened.folderId == folderId && opened.pinned && opened.url == PAGE_B
            }
        }
    }

    @Test fun autoClose_keepsTabThatWasJustLeft() {
        start()
        main {
            val old = System.currentTimeMillis() - 25 * 60 * 60 * 1000L
            val viewed = tab(TAB)
            val unused = tab(3L)
            viewed.lastActiveTime = old
            unused.lastActiveTime = old
            activity.selectTab(tab(OTHER))
            activity.runAutoCloseTabs()
            assertTrue(viewed in activity.space.tabs)
            assertFalse("使っていないタブは閉じる", unused in activity.space.tabs)
        }
    }

    @Test fun leavingMediaPage_endsPlayback_butDownloadDoesNot() {
        start()
        open(PAGE_A)
        val media = activity.webViewManager.pipMedia
        js(activity.webView, """
            document.body.innerHTML='<video id="clip" playsinline style="width:100%;height:50vh"></video>';
            const canvas=document.createElement('canvas');canvas.width=320;canvas.height=180;
            const ctx=canvas.getContext('2d');clip.srcObject=canvas.captureStream(10);clip.muted=true;
            setInterval(()=>ctx.fillRect(0,0,320,180),100);clip.play();
        """)
        awaitCondition("再生の通知") { main { media.isBackgroundMediaPlaying() } }
        js(activity.webView, "location.href='https://www.google.com/file.zip'")
        SystemClock.sleep(1500)
        main {
            assertTrue("ダウンロードではページを離れない", media.isBackgroundMediaPlaying())
            assertEquals(PAGE_A, tab(TAB).url)
        }
        open(PAGE_B)
        awaitCondition("再生状態の終了") { main { media.activeMediaTabId == -1L && !media.isBackgroundMediaPlaying() } }
    }

    @Test fun rendererLoss_reopensLatestPageAndKeepsBackHistory() {
        start()
        open(PAGE_A)
        saveTabStates()
        open(PAGE_B)
        val before = main { urls() }
        loseRendererAndReturn()
        awaitCondition("最後のページの表示") { main { activity.webView.url == PAGE_B && activity.webView.progress == 100 } }
        SystemClock.sleep(800)
        main {
            assertEquals(PAGE_B, tab(TAB).url)
            assertTrue(activity.webView.canGoBack())
            assertEquals("復元は訪問ではない", before, urls())
        }
    }

    @Test fun restoringTab_doesNotAddHistory() {
        start()
        open(PAGE_A)
        saveTabStates()
        main { activity.state.addHistory("x", "https://example.invalid/", 1L) }
        val before = main { urls() }
        loseRendererAndReturn()
        awaitCondition("復元") { main { activity.webView.url == PAGE_A && activity.webView.progress == 100 } }
        SystemClock.sleep(800)
        assertEquals(before, main { urls() })
        open(PAGE_B)
    }

    @Test fun sameDocumentNavigation_recordsPushStateOnly() {
        start()
        open(PAGE_A)
        val size = main { urls().size }
        js(activity.webView, "history.pushState({}, '', '/watch')")
        awaitCondition("pushState の記録") { main { urls().first() == "https://www.google.com/watch" } }
        js(activity.webView, "history.replaceState({}, '', '/watch?t=1')")
        awaitCondition("URL の反映") { main { tab(TAB).url.endsWith("t=1") } }
        assertEquals(size + 1, main { urls().size })
    }

    @Test fun failedPage_isNotRecorded() {
        start()
        main { activity.webView.loadUrl("https://${OfflineApplication.UNREACHABLE_HOST}/") }
        awaitCondition("エラー表示") { main { activity.webErrorOverlay != null } }
        SystemClock.sleep(1000)
        assertTrue(main { urls().none { OfflineApplication.UNREACHABLE_HOST in it } })
        open(PAGE_A)
    }

    @Test fun switchingToNewTab_removesLoadErrorScreen() {
        start()
        main { activity.webView.loadUrl("https://${OfflineApplication.UNREACHABLE_HOST}/") }
        awaitCondition("エラー表示") { main { activity.webErrorOverlay != null } }
        main { activity.addTab() }
        awaitCondition("検索画面") { main { activity.commandBarOverlay.isShown } }
        main { assertNull("新規タブにエラー画面を残さない", activity.webErrorOverlay) }
    }

    @Test fun loadErrorScreen_keepsPageSwipesAndRetry() {
        start()
        main { activity.webView.loadUrl("https://${OfflineApplication.UNREACHABLE_HOST}/") }
        awaitCondition("エラー表示") { main { activity.webErrorOverlay != null } }
        SystemClock.sleep(800)
        val first = main { activity.webErrorOverlay }
        val retry = main {
            val found = arrayListOf<View>()
            first!!.findViewsWithText(found, "再読み込み", View.FIND_VIEWS_WITH_TEXT)
            IntArray(2).also { found.single().getLocationOnScreen(it) }
                .also { it[0] += found.single().width / 2; it[1] += found.single().height / 2 }
        }
        device.click(retry[0], retry[1])
        awaitCondition("再読み込み") { main { activity.webErrorOverlay.let { it != null && it !== first } } }
        SystemClock.sleep(800)
        // 中央のカードを避けた高さで、通常のページと同じ横スワイプをする。
        val w = device.displayWidth
        val y = device.displayHeight / 4
        device.swipe(w / 4, y, w * 9 / 10, y, 20)
        awaitCondition("サイドバー") { main { activity.sidebarOpen } }
        main { activity.closeSidebar() }
        SystemClock.sleep(800)
        device.swipe(w * 3 / 4, y, w / 10, y, 20)
        awaitCondition("新規タブ") { main { activity.commandBarVisible && activity.webErrorOverlay == null } }
    }

    @Test fun intentFallback_opensInSourceTab() {
        start()
        val source = main { activity.webView }
        val fallback = "https://fallback.invalid/"
        val served = app.serve(TAB, fallback, "Fallback")
        main { activity.selectTab(tab(OTHER)) }
        awaitCondition("別タブの表示") { main { activity.webView !== source && activity.webView.progress == 100 } }
        val visible = main { activity.webView.url }
        js(source, "location.href='intent://x#Intent;scheme=nosuch;package=no.such.app;" +
            "S.browser_fallback_url=https%3A%2F%2Ffallback.invalid%2F;end'")
        awaitCondition("発信元での代替ページの読み込み") { served.get() > 0 }
        assertEquals(visible, main { activity.webView.url })
    }

    @Test fun actionFromNewTab_returnsToSearchScreen() {
        start()
        main {
            activity.addTab()
            activity.executeCommandResult(CommandResult(CommandItemKind.ACTION, "", "", "arch://action/settings"))
        }
        SystemClock.sleep(800)
        main {
            assertTrue(activity.isSettingsPageShown())
            activity.hideSettingsPage()
        }
        awaitCondition("検索画面") { main { !activity.isSettingsPageShown() && activity.commandBarOverlay.isShown } }
    }

    @Test fun backWhileEditingAddress_returnsToPage() {
        start()
        main { activity.openCommandBarForCurrentUrl() }
        SystemClock.sleep(1200)
        // 1回目はキーボードを閉じるだけの場合がある。
        repeat(2) {
            if (main { activity.commandBarVisible }) {
                device.pressBack()
                SystemClock.sleep(800)
            }
        }
        main {
            assertFalse(activity.commandBarVisible)
            assertFalse(activity.isFinishing)
            assertTrue(activity.webView.isShown)
        }
    }

    @Test fun recreation_doesNotReopenSharedUrl() {
        val url = "https://shared.invalid/x"
        start {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
        }
        fun count(target: MainActivity) = main { target.state.spaces.sumOf { s -> s.tabs.count { it.url == url } } }
        assertEquals(1, count(activity))
        assertEquals(1, count(recreate()))
    }

    @Test fun exportWithoutHistory_survivesRecreation() {
        start()
        main {
            activity.state.addHistory("秘密", "https://private.invalid/", 1L)
            activity.state.addArchive("秘密", "https://private.invalid/", 1L)
        }
        // 保存先の選択画面を出さずに、実際に使われた要求コードを受け取る。
        val picker = instrumentation.addMonitor(
            IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addDataType("application/json")
            },
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true
        )
        main { activity.launchExportStateBackup(includeHistory = false) }
        assertEquals(1, picker.hits)
        val next = recreate()
        val file = File(instrumentation.targetContext.cacheDir, "export.json").apply { delete() }
        main {
            MainActivity::class.java.getDeclaredMethod(
                "onActivityResult", Int::class.java, Int::class.java, Intent::class.java
            ).apply { isAccessible = true }.invoke(
                next, MainActivity.EXPORT_STATE_WITHOUT_HISTORY_REQ_CODE,
                Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))
            )
        }
        awaitCondition("書き出し") { runCatching { JSONObject(file.readText()) }.isSuccess }
        val json = JSONObject(file.readText())
        assertEquals(0, json.getJSONArray("history").length())
        assertEquals(0, json.getJSONArray("archive").length())
    }

    @Test fun revokingLocation_clearsWwwAndPortOrigins() {
        start()
        val permissions = main { GeolocationPermissions.getInstance() }
        main {
            permissions.allow("https://www.example.com")
            permissions.allow("https://example.com:8443")
            permissions.allow("https://example.org")
            clearGeolocationPermissions("example.com")
        }
        fun allowed(origin: String): Boolean {
            val latch = CountDownLatch(1)
            var value = false
            main { permissions.getAllowed(origin) { value = it; latch.countDown() } }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            return value
        }
        awaitCondition("対象サイトの許可の取り消し") {
            !allowed("https://www.example.com") && !allowed("https://example.com:8443")
        }
        assertTrue("別のサイトは残す", allowed("https://example.org"))
    }

    private companion object {
        const val TAB = 4L
        const val OTHER = 5L
        const val PAGE_A = "https://www.google.com/a"
        const val PAGE_B = "https://www.google.com/b"
    }
}
