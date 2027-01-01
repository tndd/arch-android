package ai.muse.archproto

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import org.junit.Assert.fail

/**
 * 前のテストが残した画面と保存状態を消し、各テストを初回起動と同じ状態から始める。
 *
 * 保存状態があると seed は使われず、起動時に新規タブも開くため、残したままだと結果が実行順に依存する。
 * 画面は閉じるときに状態を書き出すので、破棄を待ってからファイルを消す。
 */
internal fun resetAppState() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val deadline = SystemClock.uptimeMillis() + 15_000
    while (true) {
        var remaining = 0
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val alive = Stage.values().filter { it != Stage.DESTROYED }
                .flatMap { monitor.getActivitiesInStage(it) }
            alive.filterNot { it.isFinishing }.forEach { it.finish() }
            remaining = alive.size
        }
        if (remaining == 0) break
        if (SystemClock.uptimeMillis() > deadline) fail("前のテストの画面が閉じません")
        SystemClock.sleep(100)
    }
    val filesDir = instrumentation.targetContext.filesDir
    listOf("arch-state.json", "arch-history.json", "arch-crash.txt", "tab-states").forEach {
        val file = File(filesDir, it)
        file.deleteRecursively()
        check(!file.exists()) { "$it を消せません" }
    }
}
