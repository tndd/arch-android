package ai.muse.archproto

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.drawable.ColorDrawable
import android.graphics.Matrix
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** 余白・戻る操作・読み込み表示・押しやすさ・履歴保存の不具合の再発を防ぐ。 */
class LayoutRegressionTest : UiJourneyTestBase() {
    private lateinit var activity: MainActivity

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun start() {
        instrumentation.uiAutomation.grantRuntimePermission(PKG, android.Manifest.permission.POST_NOTIFICATIONS)
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
        ) as MainActivity
        awaitLoaded()
    }

    private fun awaitLoaded() = awaitCondition("ページの表示") {
        main { activity.webView.progress == 100 && !activity.webView.url.isNullOrBlank() && !activity.activePageLoading }
    }

    private fun tab(id: Long) = activity.findTabById(id)!!

    @Test fun keyboardAndSideBars_keepPageVisible() {
        start()
        main {
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.systemBars(), Insets.of(10, 20, 130, 40))
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 900))
                .build()
            activity.webView.requestFocus()
            activity.root.dispatchApplyWindowInsets(insets)
            assertEquals("入力中のページはキーボードの上に収める", 900, activity.webContainer.paddingBottom)
            assertEquals(10 to 130, activity.root.paddingLeft to activity.root.paddingRight)
            // アプリ側の入力欄を使っている間は、裏のページを縮めない。
            activity.commandBarOverlay.visibility = View.VISIBLE
            activity.commandBarInput.requestFocus()
            assertEquals(40, activity.webContainer.paddingBottom)
        }
    }

    @Test fun backOnNewTab_returnsToOriginThenDiscardsBlank() {
        start()
        main { activity.addTab() }
        // 1回目はキーボードを閉じるだけの場合がある。
        repeat(2) {
            SystemClock.sleep(1000)
            if (main { activity.commandBarVisible }) device.pressBack()
        }
        awaitCondition("元のタブ") {
            main { !activity.commandBarVisible && activity.state.activeDisplayTabId() == TAB }
        }
        main {
            assertFalse(activity.isFinishing)
            assertTrue("空のタブは残さない", activity.space.tabs.none { isNewTabUrl(it.url) })
        }
    }

    @Test fun loadingIndicator_followsDisplayedTab() {
        start()
        main { activity.selectTab(tab(OTHER)) }
        awaitLoaded()
        main {
            activity.webViewManager.setTabLoading(OTHER, true)
            activity.webViewManager.onTabProgress(OTHER, 40)
            assertTrue(activity.activePageLoading)
            activity.selectTab(tab(TAB))
            assertFalse("表示済みのタブへ読み込み中を持ち込まない", activity.activePageLoading)
            assertEquals(View.GONE, activity.pageStopPill.visibility)
            activity.selectTab(tab(OTHER))
            assertTrue("戻ったら続きを示す", activity.activePageLoading)
            activity.selectTab(tab(TAB))
            activity.webViewManager.onTabProgress(OTHER, 100)
            activity.selectTab(tab(OTHER))
            assertFalse("裏で終わった読み込みは残さない", activity.activePageLoading)
        }
    }

    @Test fun sidebarControls_areLargeEnoughToTouch() {
        start()
        main {
            repeat(2) { activity.state.createSpace("S$it", 0xFF5B8CFF.toInt()) }
            activity.openSidebar()
        }
        SystemClock.sleep(800)
        main {
            // 高さは一覧の行数とのつり合いで 40dp まで許す。幅は 44dp 以上。
            val minWidth = (44 * density).toInt() - 1
            val minHeight = (40 * density).toInt() - 1
            val small = mutableListOf<String>()
            fun visit(view: View) {
                if (view.visibility != View.VISIBLE) return
                if (view.hasOnClickListeners() && (view.width < minWidth || view.height < minHeight)) {
                    small += "${view.contentDescription ?: (view as? TextView)?.text} ${view.width}x${view.height}"
                }
                if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
            visit(activity.sidebar)
            assertEquals(emptyList<String>(), small)
        }
    }

    @Test fun firstSidebarOpen_doesNotDropRowsFromAbove() {
        start()
        main { activity.openSidebar() }
        // 行の移動アニメーション (250ms) の途中を見る。
        SystemClock.sleep(60)
        main {
            val list = activity.tabRecycler
            assertFalse(list.itemAnimator?.isRunning == true)
            assertEquals(List(list.childCount) { 0f }, List(list.childCount) { list.getChildAt(it).translationY })
        }
    }

    @Test fun spaceSlide_keepsGridAndFooterStill() {
        start()
        main {
            activity.openSidebar()
            activity.tabAdapter.submit(mutableListOf())
        }
        awaitCondition("グリッドと操作列を表示") {
            main {
                activity.sidebar.translationX == 0f && activity.favBox.width > 0 &&
                    activity.sidebarAddSpaceBtn.isAttachedToWindow && !activity.tabRecycler.isAnimating
            }
        }
        main {
            val list = activity.tabRecycler
            // ソフトウェア描画で各領域の実際の描画位置を記録する。
            val views = listOf(activity.favBox, activity.spaceHeaderBox, activity.sidebarAddSpaceBtn)
            val original = views.map { it.foreground }
            val positions = mutableMapOf<View, Float>()
            views.forEach { view ->
                view.foreground = object : ColorDrawable() {
                    @Suppress("DEPRECATION")
                    override fun draw(canvas: Canvas) {
                        val matrix = Matrix()
                        canvas.getMatrix(matrix)
                        val origin = floatArrayOf(0f, 0f)
                        matrix.mapPoints(origin)
                        positions[view] = origin[0]
                    }
                }
            }
            val canvas = Canvas(Bitmap.createBitmap(list.width, list.height, Bitmap.Config.ARGB_8888))
            fun drawPositions(): List<Float> {
                positions.clear()
                list.draw(canvas)
                return views.map { checkNotNull(positions[it]) { "描画されなかった領域 $it" } }
            }
            val dx = list.width / 4f
            try {
                val before = drawPositions()
                list.slideTo(dx)
                assertEquals(listOf(before[0], before[1] + dx, before[2]), drawPositions())
            } finally {
                list.slideTo(0f)
                views.forEachIndexed { index, view -> view.foreground = original[index] }
            }
            val flow = list.flowViewport()
            assertEquals(screenRect(activity.sidebarNewTabLabel.parent as View).bottom, flow.top)
            assertEquals(screenRect(activity.sidebarAddSpaceBtn).top, flow.bottom)
        }
    }

    @Test fun siteSheet_separatesSiteAndGlobalSettings() {
        start()
        fun texts(view: View, out: MutableList<String> = mutableListOf()): List<String> {
            if (view is TextView) out += view.text.toString()
            if (view is ViewGroup) for (i in 0 until view.childCount) texts(view.getChildAt(i), out)
            return out
        }
        main {
            activity.showSettingsPage()
            val shown = texts(activity.settingsController.quickBody)
            fun checkZoomTrack() {
                val buttons = ArrayList<View>()
                activity.settingsController.quickBody.findViewsWithText(
                    buttons, "倍率を上げる", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION
                )
                val track = buttons.single().parent as View
                val bg = track.background as android.graphics.drawable.GradientDrawable
                assertEquals(activity.settingsController.cardSurfaceColor(0x6E), bg.color?.defaultColor)
            }
            checkZoomTrack()
            val global = shown.indexOf("全体")
            assertEquals(0, shown.indexOf("このサイト"))
            assertTrue(shown.indexOf("このサイトのみ") in 1 until global)
            assertTrue(shown.indexOf("広告ブロック") > global)
            assertEquals(1, shown.count { it == "すべての設定" })
            activity.hideSettingsPage()
            activity.addTab()
            activity.showSettingsPage()
            val withoutPage = texts(activity.settingsController.quickBody)
            assertTrue("ページがなければサイトの欄は出さない", withoutPage.none { it.startsWith("このサイト") })
        }
    }

    @Test fun unchangedHistory_isNotRewritten_butReplacedStateIs() {
        val dir = File(instrumentation.targetContext.cacheDir, "history-save").apply { deleteRecursively(); mkdirs() }
        val store = StateStore(dir)
        try {
            val file = File(dir, "arch-history.json")
            val state = BrowserState.defaults()
            state.addHistory("A", "https://example.invalid/a", 1L)
            store.save(state, immediate = true)
            file.writeText("[]")
            store.save(state, immediate = true)
            assertEquals("変更がなければ書かない", "[]", file.readText())
            state.addHistory("B", "https://example.invalid/b", 2L)
            store.save(state, immediate = true)
            assertTrue(file.readText().contains("/b"))
            // 復元した状態は、世代番号が同じでも別の履歴を持つ。
            val restored = BrowserState.defaults()
            repeat(state.historyVersion.toInt()) { restored.addHistory("C", "https://example.invalid/c", 3L) }
            assertEquals(state.historyVersion, restored.historyVersion)
            store.save(restored, immediate = true)
            assertTrue(file.readText().contains("/c"))
        } finally {
            store.flushAndShutdown(null)
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val TAB = 4L
        const val OTHER = 5L
    }
}
