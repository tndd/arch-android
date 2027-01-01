package ai.muse.archproto

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Before

/** 画面操作テストが共有する端末の準備と、保存状態・条件の待機。 */
abstract class UiJourneyTestBase {

    protected val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    protected lateinit var device: UiDevice

    protected val density: Float
        get() = instrumentation.targetContext.resources.displayMetrics.density
    protected val rowHPx: Int get() = (MainActivity.TAB_ROW_HEIGHT_DP * density).toInt()

    @Before
    fun setUp() {
        resetAppState()
        device = UiDevice.getInstance(instrumentation)
    }

    // Instrumentation shares the app's UID, so the persisted file can be read
    // directly without starting a shell and run-as process for every poll.
    protected fun readState(): JSONObject? = try {
        val raw = File(instrumentation.targetContext.filesDir, "arch-state.json").readText()
        if (raw.isBlank()) null else JSONObject(raw)
    } catch (e: Exception) {
        null
    }

    protected fun awaitState(
        desc: String,
        timeoutMs: Long = 20_000,
        cond: (JSONObject) -> Boolean
    ): JSONObject {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var last: JSONObject? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val s = readState()
            if (s != null) {
                last = s
                if (cond(s)) return s
            }
            SystemClock.sleep(100)
        }
        fail("Timed out waiting for state [$desc]. Last state: $last")
        throw AssertionError("unreachable")
    }

    /** True if the condition held within the timeout (no failure raised). */
    protected fun stateBecomes(timeoutMs: Long, cond: (JSONObject) -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val s = readState()
            if (s != null && cond(s)) return true
            SystemClock.sleep(100)
        }
        return false
    }

    protected fun awaitCondition(
        desc: String,
        timeoutMs: Long = 15_000,
        pollMs: Long = 100,
        cond: () -> Boolean
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (cond()) return
            SystemClock.sleep(pollMs)
        }
        fail("Timed out waiting for condition [$desc]")
    }

    protected companion object {
        const val PKG = "ai.muse.archproto"
        const val URL_ORION = "https://www.google.com/search?q=github+orion"
        const val URL_MOON = "https://www.moonofalabama.org/"
        const val URL_GOOGLE = "https://www.google.com/"
        const val URL_ZIGZAG = "https://github.com/ZigaoWang/zigzag"
        const val URL_CLAUDE = "https://claude.ai/"
        const val URL_GEMINI = "https://gemini.google.com/"
        const val URL_ARCH = "https://github.com/tndd/arch"
        const val URL_YOUTUBE = "https://www.youtube.com/"
        const val URL_GMAIL = "https://mail.google.com/"
    }
}
