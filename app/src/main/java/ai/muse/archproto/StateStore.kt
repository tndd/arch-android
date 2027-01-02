package ai.muse.archproto

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns JSON persistence for [BrowserState] on private app storage:
 * atomic temp-file writes, monotonic sequence protection against out-of-order
 * saves, debounced background saves, separate history storage for large history
 * limits, and corrupt-file preservation.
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

    private val nextWriteSeq = AtomicLong(0L)
    private var lastWrittenSeq: Long = 0L
    /** 履歴ファイルと一致している状態と世代番号。読み込みや復元で状態が入れ替わると世代番号だけでは比べられない。 */
    private data class SavedHistory(val owner: BrowserState, val version: Long)
    @Volatile private var savedHistory: SavedHistory? = null

    var loadedFromDisk: Boolean = false
        private set

    private fun atomicWrite(target: File, tmpName: String, content: String) {
        val tmp = File(filesDir, tmpName)
        FileOutputStream(tmp).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            try {
                fos.fd.sync()
            } catch (_: Exception) {
            }
        }
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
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
            if (h.spaceId > 0L) o.put("spaceId", h.spaceId)
            arr.put(o)
        }
        return arr.toString()
    }

    private fun buildCompactStateJson(state: BrowserState): String {
        // メイン状態ファイルには互換用の直近200件だけを残し、全履歴は arch-history.json に分離する。
        return serializeBrowserState(state, maxHistory = COMPACT_HISTORY_LIMIT).toString()
    }

    private fun writeJsonToDisk(
        seq: Long,
        stateJson: String,
        historyJson: String?,
        history: SavedHistory
    ) {
        synchronized(fileLock) {
            if (seq < lastWrittenSeq) return
            try {
                // 履歴ファイルを先に更新してからメイン状態を書き込むことで、
                // 履歴全消去直後のクラッシュで旧履歴が復活する不整合を防ぐ。
                if (historyJson != null) {
                    atomicWrite(historyFile, "arch-history.json.tmp", historyJson)
                    savedHistory = history
                }
                atomicWrite(stateFile, "arch-state.json.tmp", stateJson)
                lastWrittenSeq = seq
            } catch (_: Exception) {
                // Persistence is best-effort; a failed write must not crash browsing.
            }
        }
    }

    private fun snapshotForDisk(state: BrowserState): Triple<String, String?, SavedHistory>? {
        return try {
            val stateJson = buildCompactStateJson(state)
            val history = SavedHistory(state, state.historyVersion)
            val saved = savedHistory
            val needHistory = !historyFile.exists() ||
                saved?.owner !== state || saved.version != history.version
            val historyJson = if (needHistory) serializeHistoryOnly(state.history) else null
            Triple(stateJson, historyJson, history)
        } catch (_: Exception) {
            null
        }
    }

    fun save(state: BrowserState, immediate: Boolean = false) {
        pendingSaveRunnable?.let { handler.removeCallbacks(it) }
        pendingSaveRunnable = null
        if (immediate) {
            val seq = nextWriteSeq.incrementAndGet()
            val (stateJson, historyJson, history) = snapshotForDisk(state) ?: return
            writeJsonToDisk(seq, stateJson, historyJson, history)
            return
        }
        val r = Runnable {
            pendingSaveRunnable = null
            val seq = nextWriteSeq.incrementAndGet()
            val (stateJson, historyJson, history) = snapshotForDisk(state) ?: return@Runnable
            if (!executor.isShutdown) {
                try {
                    executor.execute { writeJsonToDisk(seq, stateJson, historyJson, history) }
                } catch (_: Exception) {
                }
            }
        }
        pendingSaveRunnable = r
        handler.postDelayed(r, 120L)
    }

    fun load(seedForTest: Boolean): BrowserState {
        loadedFromDisk = false
        try {
            if (stateFile.exists()) {
                val root = JSONObject(stateFile.readText(Charsets.UTF_8))
                val parsed = BrowserState.fromJson(root)
                if (parsed != null) {
                    val hasHistoryKey = root.has("history")
                    loadSeparateHistoryInto(parsed, stateHistoryExplicitlyEmpty = hasHistoryKey && parsed.history.isEmpty())
                    loadedFromDisk = true
                    return parsed
                }
                preserveCorruptState()
            }
        } catch (_: Exception) {
            preserveCorruptState()
        }
        // メイン状態が壊れていても、別ファイルの履歴は引き継ぐ。
        return (if (seedForTest) BrowserState.seedForTest() else BrowserState.defaults()).also {
            loadSeparateHistoryInto(it, stateHistoryExplicitlyEmpty = false)
        }
    }

    private fun loadSeparateHistoryInto(state: BrowserState, stateHistoryExplicitlyEmpty: Boolean) {
        // メイン状態ファイル側で履歴が明示的に空（全消去済み）なら古い別ファイルで復活させない。
        if (stateHistoryExplicitlyEmpty) return
        if (!historyFile.exists()) return
        try {
            val arr = JSONArray(historyFile.readText(Charsets.UTF_8))
            // 全消去の書き込み直後は、メインファイルに旧履歴が残っている場合がある。
            val loaded = mutableListOf<HistoryEntry>()
            val cap = minOf(arr.length(), MAX_HISTORY_ENTRIES)
            for (i in 0 until cap) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url", "")
                if (url.isBlank()) continue
                loaded += HistoryEntry(
                    o.optString("title", ""),
                    url,
                    o.optLong("time", 0L),
                    o.optLong("spaceId", 0L)
                )
            }
            if (loaded.isNotEmpty() || arr.length() == 0) {
                state.history.clear()
                state.history.addAll(loaded)
                savedHistory = SavedHistory(state, state.historyVersion)
            }
        } catch (_: Exception) {
            // Keep history embedded in arch-state.json if separate file is unreadable.
        }
    }

    private fun preserveCorruptState() {
        try {
            val dest = File(filesDir, "arch-state.corrupt.json")
            if (dest.exists()) dest.delete()
            stateFile.renameTo(dest)
            if (historyFile.exists()) {
                val histDest = File(filesDir, "arch-history.corrupt.json")
                if (histDest.exists()) histDest.delete()
                // 退避用の控えだけを作り、元のファイルは読み込みに使う。
                historyFile.copyTo(histDest)
            }
        } catch (_: Exception) {
            // Best-effort; failing to preserve must not crash startup.
        }
    }

    fun flushAndShutdown(state: BrowserState?) {
        val hadPending = pendingSaveRunnable != null
        pendingSaveRunnable?.let { handler.removeCallbacks(it) }
        pendingSaveRunnable = null
        if (state != null && hadPending) {
            save(state, immediate = true)
        }
        executor.shutdown()
        try {
            executor.awaitTermination(1500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        internal const val COMPACT_HISTORY_LIMIT = 200
    }
}
