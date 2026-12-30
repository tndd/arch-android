package ai.muse.archproto

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Owns JSON persistence for [BrowserState] on private app storage:
 * atomic temp-file writes, debounced background saves, separate history storage
 * for large history limits, and corrupt-file preservation.
 */
internal class StateStore(
    private val filesDir: File
) {
    private val stateFile: File get() = File(filesDir, "arch-state.json")
    private val historyFile: File get() = File(filesDir, "arch-history.json")
    private val fileLock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingSaveRunnable: Runnable? = null

    var loadedFromDisk: Boolean = false
        private set

    private fun atomicWrite(target: File, tmpName: String, content: String) {
        val tmp = File(filesDir, tmpName)
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }

    private fun serializeHistoryOnly(history: List<HistoryEntry>): String {
        val arr = JSONArray()
        for (h in history) {
            val o = JSONObject()
            o.put("title", h.title)
            o.put("url", h.url)
            o.put("time", h.time)
            arr.put(o)
        }
        return arr.toString()
    }

    private fun buildCompactStateJson(state: BrowserState): String {
        val root = state.toJson()
        // メイン状態ファイルには互換用の直近200件だけを残し、全履歴は arch-history.json に分離する。
        val fullHist = root.optJSONArray("history")
        if (fullHist != null && fullHist.length() > 200) {
            val trimmed = JSONArray()
            for (i in 0 until 200) trimmed.put(fullHist.get(i))
            root.put("history", trimmed)
        }
        return root.toString()
    }

    private fun writeJsonToDisk(stateJson: String, historyJson: String) {
        synchronized(fileLock) {
            try {
                atomicWrite(stateFile, "arch-state.json.tmp", stateJson)
                atomicWrite(historyFile, "arch-history.json.tmp", historyJson)
            } catch (_: Exception) {
                // Persistence is best-effort; a failed write must not crash browsing.
            }
        }
    }

    fun save(state: BrowserState, immediate: Boolean = false) {
        pendingSaveRunnable?.let { handler.removeCallbacks(it) }
        pendingSaveRunnable = null
        if (immediate) {
            val (stateJson, historyJson) = try {
                buildCompactStateJson(state) to serializeHistoryOnly(state.history)
            } catch (_: Exception) {
                return
            }
            writeJsonToDisk(stateJson, historyJson)
            return
        }
        val r = Runnable {
            pendingSaveRunnable = null
            val (stateJson, historyJson) = try {
                buildCompactStateJson(state) to serializeHistoryOnly(state.history)
            } catch (_: Exception) {
                return@Runnable
            }
            if (!executor.isShutdown) {
                executor.execute { writeJsonToDisk(stateJson, historyJson) }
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
                    loadSeparateHistoryInto(parsed)
                    loadedFromDisk = true
                    return parsed
                }
                preserveCorruptState()
            }
        } catch (_: Exception) {
            preserveCorruptState()
        }
        return if (seedForTest) BrowserState.seedForTest() else BrowserState.defaults()
    }

    private fun loadSeparateHistoryInto(state: BrowserState) {
        if (!historyFile.exists()) return
        try {
            val arr = JSONArray(historyFile.readText())
            if (arr.length() == 0 && state.history.isNotEmpty()) return
            val loaded = mutableListOf<HistoryEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                loaded += HistoryEntry(
                    o.optString("title", ""),
                    o.optString("url", ""),
                    o.optLong("time", 0L)
                )
            }
            state.history.clear()
            state.history.addAll(loaded.take(MAX_HISTORY_ENTRIES))
        } catch (_: Exception) {
            // Keep history embedded in arch-state.json if separate file is unreadable.
        }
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
