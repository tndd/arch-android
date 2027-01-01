package ai.muse.archproto

import android.util.Xml
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import org.junit.runner.Description
import org.junit.runner.Result
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/** Independent JUnit event record for each isolated instrumentation process. */
class ResultListener : RunListener() {
    private val completed = mutableListOf<Description>()
    private var skipped = 0

    override fun testFinished(description: Description) { completed += description }
    override fun testAssumptionFailure(failure: Failure) { skipped++ }

    /**
     * 失敗した時点の画面と UI 階層を残す。終了後に端末側から撮ると、
     * ランナーが Activity を閉じた後のホーム画面しか写らないため、ここで保存する。
     * ファイルは `scripts/run-gesture-tests.sh` が回収する。
     */
    override fun testFailure(failure: Failure) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val dir = instrumentation.targetContext.filesDir
        val device = UiDevice.getInstance(instrumentation)
        // 保存に失敗しても、本来のテスト結果は変えない。
        runCatching { device.takeScreenshot(File(dir, "failure.png")) }
        runCatching { device.dumpWindowHierarchy(File(dir, "failure.ui.xml")) }
    }

    override fun testRunFinished(result: Result) {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        File(dir, "junit.xml").outputStream().use { output ->
            with(Xml.newSerializer()) {
                setOutput(output, "UTF-8")
                startDocument("UTF-8", true)
                startTag(null, "testsuite")
                attribute(null, "tests", result.runCount.toString())
                attribute(null, "skipped", (skipped + result.ignoreCount).toString())
                attribute(null, "failures", result.failureCount.toString())
                for (test in completed) {
                    startTag(null, "testcase")
                    attribute(null, "classname", test.className)
                    attribute(null, "name", test.methodName)
                    for (failure in result.failures.filter { it.description == test }) {
                        startTag(null, "failure")
                        text(failure.trace)
                        endTag(null, "failure")
                    }
                    endTag(null, "testcase")
                }
                endTag(null, "testsuite")
                endDocument()
            }
        }
    }
}
