package ai.muse.archproto

import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Last-resort uncaught exception handler that persists the stack trace to disk
 * before handing off to the previous handler so the next launch can display it.
 *
 * Kept top-level (not an inner class of MainActivity) so installing it as the
 * process-wide default handler never leaks an Activity instance.
 */
internal class CrashReporter(
    private val crashFile: File,
    private val previous: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {

    private val handling = AtomicBoolean(false)

    override fun uncaughtException(t: Thread, e: Throwable) {
        if (handling.compareAndSet(false, true)) {
            try {
                val trace = StringWriter()
                e.printStackTrace(PrintWriter(trace))
                val header = "thread: ${t.name}\ntime: ${Date()}\nandroid: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\ndevice: ${Build.MANUFACTURER} ${Build.MODEL}\n\n"
                val content = (header + trace.toString()).take(MAX_CRASH_CHARS)
                crashFile.writeText(content, Charsets.UTF_8)
            } catch (_: Throwable) {
                // OOM 等の Error を含め二次例外で元のハンドラへの引き継ぎを妨げない。
            }
        }
        if (previous != null) {
            previous.uncaughtException(t, e)
        } else {
            Process.killProcess(Process.myPid())
        }
    }

    companion object {
        private const val MAX_CRASH_CHARS = 64 * 1024
        private const val MAX_READ_BYTES = 128 * 1024L

        fun install(crashFile: File) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            if (previous is CrashReporter) return
            Thread.setDefaultUncaughtExceptionHandler(CrashReporter(crashFile, previous))
        }

        fun readPending(crashFile: File): String? = try {
            if (!crashFile.exists()) {
                null
            } else if (crashFile.length() > MAX_READ_BYTES) {
                crashFile.inputStream().use { input ->
                    val buf = ByteArray(MAX_READ_BYTES.toInt())
                    val n = input.read(buf)
                    if (n > 0) String(buf, 0, n, Charsets.UTF_8).takeIf { it.isNotBlank() } else null
                }
            } else {
                crashFile.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }
}
