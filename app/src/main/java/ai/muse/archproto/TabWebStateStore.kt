package ai.muse.archproto

import android.os.Bundle
import android.os.Parcel
import android.webkit.WebView
import java.io.File

/**
 * WebView の戻る/進む履歴およびスクロール位置を `saveState` / `restoreState` で
 * メモリ LRU + ディスク（1タブ1ファイル）に保持するストア。
 * OS/WebView 更新等で Parcel 互換性が失われた場合は破損ファイルを安全に破棄してフォールバックする。
 */
internal class TabWebStateStore(filesDir: File) {
    private val dir = File(filesDir, "tab-states")
    private val memory = object : LinkedHashMap<Long, Bundle>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bundle>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }

    private fun fileFor(tabId: Long): File = File(dir, "tab_$tabId.bin")

    fun save(tabId: Long, webView: WebView) {
        val url = webView.url
        if (url.isNullOrBlank() || isNewTabUrl(url) || url.startsWith("about:")) return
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
        writeBundleToDisk(tabId, bundle)
    }

    fun restore(tabId: Long, webView: WebView): Boolean {
        val bundle = synchronized(memory) { memory[tabId] } ?: readBundleFromDisk(tabId) ?: return false
        return try {
            val restored = webView.restoreState(bundle)
            restored != null && restored.size > 0
        } catch (_: Exception) {
            remove(tabId)
            false
        }
    }

    fun remove(tabId: Long) {
        synchronized(memory) { memory.remove(tabId) }
        try {
            fileFor(tabId).delete()
        } catch (_: Exception) {
        }
    }

    fun clearAll() {
        synchronized(memory) { memory.clear() }
        try {
            dir.listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    fun pruneTo(validTabIds: Set<Long>) {
        synchronized(memory) {
            memory.keys.retainAll(validTabIds)
        }
        try {
            dir.listFiles()?.forEach { f ->
                val id = f.name.removePrefix("tab_").removeSuffix(".bin").toLongOrNull()
                if (id == null || id !in validTabIds) f.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun writeBundleToDisk(tabId: Long, bundle: Bundle) {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(bundle)
            val bytes = parcel.marshall()
            if (bytes.size > MAX_BUNDLE_BYTES) return
            if (!dir.exists()) dir.mkdirs()
            val target = fileFor(tabId)
            val tmp = File(dir, "tab_$tabId.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        } catch (_: Exception) {
        } finally {
            parcel.recycle()
        }
    }

    private fun readBundleFromDisk(tabId: Long): Bundle? {
        val file = fileFor(tabId)
        if (!file.exists() || file.length() <= 0L || file.length() > MAX_BUNDLE_BYTES) return null
        val parcel = Parcel.obtain()
        return try {
            val bytes = file.readBytes()
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            val bundle = parcel.readBundle(javaClass.classLoader)
            if (bundle != null) {
                synchronized(memory) { memory[tabId] = bundle }
            }
            bundle
        } catch (_: Exception) {
            try { file.delete() } catch (_: Exception) {}
            null
        } finally {
            parcel.recycle()
        }
    }

    companion object {
        private const val MAX_MEMORY_ENTRIES = 24
        private const val MAX_BUNDLE_BYTES = 512 * 1024
    }
}

/** 平文 HTTP の公開サイト判定と HTTPS アップグレード URL 生成（JVM単体テスト可能）。 */
internal object HttpSecurityPolicy {
    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            java.net.URI(url.trim()).host?.lowercase()
        } catch (_: Exception) {
            null
        }
    }

    fun isPublicCleartextHttp(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return false
        val host = extractHost(trimmed) ?: return false
        return !FaviconCache.isPrivateOrLocalHost(host)
    }

    fun toHttpsUpgradeUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
    }
}
