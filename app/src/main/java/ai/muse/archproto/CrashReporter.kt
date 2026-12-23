package ai.muse.archproto

import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date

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

    override fun uncaughtException(t: Thread, e: Throwable) {
        try {
            val trace = StringWriter()
            e.printStackTrace(PrintWriter(trace))
            crashFile.writeText("thread: ${t.name}\ntime: ${Date()}\n\n$trace")
        } catch (_: Exception) {
            // Best-effort: reporting must never mask the real crash.
        }
        if (previous != null) {
            previous.uncaughtException(t, e)
        } else {
            Process.killProcess(Process.myPid())
        }
    }

    companion object {
        fun install(crashFile: File) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            if (previous is CrashReporter) return
            Thread.setDefaultUncaughtExceptionHandler(CrashReporter(crashFile, previous))
        }

        fun readPending(crashFile: File): String? = try {
            if (crashFile.exists()) crashFile.readText().takeIf { it.isNotBlank() } else null
        } catch (_: Exception) {
            null
        }
    }
}
