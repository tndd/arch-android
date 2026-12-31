package ai.muse.archproto

import android.os.Bundle
import android.os.Parcel
import android.webkit.WebView
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * WebView の戻る/進む履歴およびスクロール位置を `saveState` / `restoreState` で
 * メモリ LRU + ディスク（1タブ1ファイル）に保持するストア。
 *
 * - ディスク書き出しは専用シングルスレッド Executor で非同期実行し、UI スレッドの
 *   `onPause` ブロックを回避する。
 * - OS/WebView 更新等で Parcel 互換性が失われた場合は破損ファイルを安全に破棄する。
 * - ファイル数・総容量上限（LRU）および `pruneTo` / `clearAll` で残存ファイルを整理する。
 */
internal class TabWebStateStore(filesDir: File) {
    private val dir = File(filesDir, "tab-states")
    private val diskLock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val memory = object : LinkedHashMap<Long, Bundle>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bundle>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }

    private fun fileFor(tabId: Long): File = File(dir, "tab_$tabId.bin")

    fun save(tabId: Long, webView: WebView) {
        val url = webView.url
        if (url.isNullOrBlank() || isNewTabUrl(url) || url.startsWith("about:")) {
            // 新規タブ・空ページへ遷移した場合は古いスナップショットを残さない。
            remove(tabId)
            return
        }
        val bundle = Bundle()
        val list = try {
            webView.saveState(bundle)
        } catch (_: Exception) {
            null
        }
        if (list == null || list.size <= 0) return
        synchronized(memory) {
            memory[tabId] = bundle
        }
        val bytes = marshallBundle(bundle)
        if (bytes == null || bytes.size > MAX_BUNDLE_BYTES) {
            // 上限超過時に古いスナップショットを残すと過去ページへ巻き戻るため削除する。
            deleteFileAsync(tabId)
            return
        }
        enqueueIo {
            writeBytesToDiskLocked(tabId, bytes)
        }
    }

    /**
     * 戻る/進む履歴を復元する。保存後に別のページへ移動していた場合（描画プロセスの停止や
     * 強制終了で保存できなかった場合）は、履歴を残したまま [expectedUrl] を開き直す。
     */
    fun restore(tabId: Long, webView: WebView, expectedUrl: String): Boolean {
        val bundle = synchronized(memory) { memory[tabId] } ?: readBundleFromDisk(tabId) ?: return false
        return try {
            val restored = webView.restoreState(bundle)
            val ok = restored != null && restored.size > 0
            if (!ok) {
                remove(tabId)
                return false
            }
            val restoredUrl = restored?.currentItem?.url.orEmpty()
            normalizeComparableUrl(restoredUrl) == normalizeComparableUrl(expectedUrl)
        } catch (_: Exception) {
            remove(tabId)
            false
        }
    }

    fun remove(tabId: Long) {
        synchronized(memory) { memory.remove(tabId) }
        deleteFileAsync(tabId)
    }

    fun clearAll() {
        synchronized(memory) { memory.clear() }
        enqueueIo {
            synchronized(diskLock) {
                try {
                    dir.listFiles()?.forEach { it.delete() }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun pruneTo(validTabIds: Set<Long>) {
        synchronized(memory) {
            memory.keys.retainAll(validTabIds)
        }
        val snapshot = validTabIds.toSet()
        enqueueIo {
            synchronized(diskLock) {
                try {
                    dir.listFiles()?.forEach { f ->
                        val isBin = f.name.startsWith("tab_") && f.name.endsWith(".bin")
                        val id = if (isBin) {
                            f.name.removePrefix("tab_").removeSuffix(".bin").toLongOrNull()
                        } else null
                        if (id == null || id !in snapshot) f.delete()
                    }
                    enforceDiskQuotaLocked()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun flushAndShutdown() {
        ioExecutor.shutdown()
        try {
            ioExecutor.awaitTermination(1000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun enqueueIo(task: () -> Unit) {
        if (ioExecutor.isShutdown) return
        try {
            ioExecutor.execute(task)
        } catch (_: Exception) {
        }
    }

    private fun deleteFileAsync(tabId: Long) {
        enqueueIo {
            synchronized(diskLock) {
                try {
                    fileFor(tabId).delete()
                    File(dir, "tab_$tabId.tmp").delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun marshallBundle(bundle: Bundle): ByteArray? {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.marshall()
        } catch (_: Exception) {
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun writeBytesToDiskLocked(tabId: Long, bytes: ByteArray) {
        synchronized(diskLock) {
            try {
                if (!dir.exists()) dir.mkdirs()
                val target = fileFor(tabId)
                val tmp = File(dir, "tab_$tabId.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
                enforceDiskQuotaLocked()
            } catch (_: Exception) {
            }
        }
    }

    private fun enforceDiskQuotaLocked() {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".bin") } ?: return
        var totalBytes = files.sumOf { it.length() }
        if (files.size <= MAX_DISK_FILES && totalBytes <= MAX_TOTAL_DISK_BYTES) return
        val sorted = files.sortedBy { it.lastModified() }
        var remaining = sorted.size
        for (f in sorted) {
            if (remaining <= MAX_DISK_FILES && totalBytes <= MAX_TOTAL_DISK_BYTES) break
            val len = f.length()
            if (f.delete()) {
                remaining--
                totalBytes -= len
            }
        }
    }

    private fun readBundleFromDisk(tabId: Long): Bundle? {
        val bytes = synchronized(diskLock) {
            val file = fileFor(tabId)
            if (!file.exists()) return null
            val len = file.length()
            if (len <= 0L || len > MAX_BUNDLE_BYTES) {
                try { file.delete() } catch (_: Exception) {}
                return null
            }
            try {
                file.setLastModified(System.currentTimeMillis())
                file.readBytes()
            } catch (_: Exception) {
                try { file.delete() } catch (_: Exception) {}
                return null
            }
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            val bundle = parcel.readBundle(javaClass.classLoader)
            if (bundle != null) {
                synchronized(memory) { memory[tabId] = bundle }
            }
            bundle
        } catch (_: Exception) {
            deleteFileAsync(tabId)
            null
        } finally {
            parcel.recycle()
        }
    }

    companion object {
        private const val MAX_MEMORY_ENTRIES = 24
        private const val MAX_BUNDLE_BYTES = 512 * 1024
        private const val MAX_DISK_FILES = 48
        private const val MAX_TOTAL_DISK_BYTES = 12L * 1024L * 1024L
    }
}
