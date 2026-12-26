package ai.muse.archproto

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Owns JSON persistence for [BrowserState] on private app storage:
 * atomic temp-file writes, debounced background saves, and corrupt-file preservation.
 */
internal class StateStore(
    private val filesDir: File
) {
    private val stateFile: File get() = File(filesDir, "arch-state.json")
    private val fileLock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingSaveRunnable: Runnable? = null

    var loadedFromDisk: Boolean = false
        private set

    private fun writeJsonToDisk(json: String) {
        synchronized(fileLock) {
            try {
                // Write to a temp file and rename over the state file, so a
                // process death mid-write can never leave a truncated state
                // file behind (which the loader would have to discard whole).
                val tmp = File(filesDir, "arch-state.json.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(stateFile)) {
                    stateFile.writeText(json)
                    tmp.delete()
                }
            } catch (_: Exception) {
                // Persistence is best-effort; a failed write must not crash browsing.
            }
        }
    }

    fun save(state: BrowserState, immediate: Boolean = false) {
        pendingSaveRunnable?.let { handler.removeCallbacks(it) }
        pendingSaveRunnable = null
        if (immediate) {
            val json = try {
                state.toJson().toString()
            } catch (_: Exception) {
                return
            }
            writeJsonToDisk(json)
            return
        }
        val r = Runnable {
            pendingSaveRunnable = null
            val json = try {
                state.toJson().toString()
            } catch (_: Exception) {
                return@Runnable
            }
            if (!executor.isShutdown) {
                executor.execute { writeJsonToDisk(json) }
            }
        }
        pendingSaveRunnable = r
        handler.postDelayed(r, 120L)
    }

    fun load(seedForTest: Boolean): BrowserState {
        loadedFromDisk = false
        try {
            if (stateFile.exists()) {
                val parsed = BrowserState.fromJson(JSONObject(stateFile.readText()))
                if (parsed != null) {
                    loadedFromDisk = true
                    return parsed
                }
                // Unparseable state: preserve the original before falling
                // back to the seed, otherwise the next save() would
                // silently overwrite (destroy) the only copy of the data.
                preserveCorruptState()
            }
        } catch (_: Exception) {
            preserveCorruptState()
        }
        return if (seedForTest) BrowserState.seedForTest() else BrowserState.defaults()
    }

    private fun preserveCorruptState() {
        try {
            val dest = File(filesDir, "arch-state.corrupt.json")
            if (dest.exists()) dest.delete()
            stateFile.renameTo(dest)
        } catch (_: Exception) {
            // Best-effort; failing to preserve must not crash startup.
        }
    }

    fun flushAndShutdown(state: BrowserState?) {
        if (state != null && pendingSaveRunnable != null) {
            save(state, immediate = true)
        }
        executor.shutdown()
        try {
            executor.awaitTermination(1500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
