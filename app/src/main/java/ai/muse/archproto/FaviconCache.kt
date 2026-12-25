package ai.muse.archproto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Memory + disk favicon cache with background fetch.
 * Icons pushed from WebChromeClient.onReceivedIcon take priority;
 * unvisited public hosts try the origin's own /favicon.ico first before
 * falling back to Google's favicon service, while local/private hosts
 * never leave the device.
 */
class FaviconCache(context: Context) {
    private val cacheDir = File(context.cacheDir, "favicons").apply { mkdirs() }
    private val mem = LruCache<String, Bitmap>(160)
    private val exec = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val inFlight = mutableMapOf<String, MutableList<(Bitmap) -> Unit>>()
    private val failedHostAt = mutableMapOf<String, Long>()

    private fun keyFor(host: String): String = host.lowercase().removePrefix("www.")

    private fun fileFor(key: String): File {
        val md = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val hex = md.take(12).joinToString("") { "%02x".format(it) }
        return File(cacheDir, "$hex.png")
    }

    fun getCached(host: String?): Bitmap? {
        if (host.isNullOrBlank()) return null
        return mem.get(keyFor(host))
    }

    fun put(host: String?, bitmap: Bitmap?) {
        if (host.isNullOrBlank() || bitmap == null || bitmap.width <= 0) return
        val key = keyFor(host)
        mem.put(key, bitmap)
        synchronized(lock) { failedHostAt.remove(key) }
        if (exec.isShutdown) return
        exec.execute {
            try {
                FileOutputStream(fileFor(key)).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                pruneDiskCacheIfNeeded()
            } catch (_: Exception) {
                // Disk caching is best-effort.
            }
        }
    }

    fun fetch(host: String?, onReady: (Bitmap) -> Unit) {
        if (host.isNullOrBlank() || exec.isShutdown) return
        val key = keyFor(host)
        mem.get(key)?.let {
            onReady(it)
            return
        }
        val now = System.currentTimeMillis()
        val shouldStart: Boolean
        synchronized(lock) {
            val failedTs = failedHostAt[key]
            if (failedTs != null) {
                if (now - failedTs < FAILED_RETRY_TTL_MS) return
                failedHostAt.remove(key)
            }
            val waiting = inFlight[key]
            if (waiting != null) {
                waiting += onReady
                return
            }
            inFlight[key] = mutableListOf(onReady)
            shouldStart = true
        }
        if (!shouldStart) return

        exec.execute {
            val bmp = loadFromDisk(key) ?: downloadFavicon(key)
            val callbacks: List<(Bitmap) -> Unit>
            synchronized(lock) {
                callbacks = inFlight.remove(key) ?: emptyList()
                if (bmp == null) failedHostAt[key] = System.currentTimeMillis()
            }
            if (bmp != null) {
                mem.put(key, bmp)
                mainHandler.post {
                    for (cb in callbacks) cb(bmp)
                }
            }
        }
    }

    fun clearAll() {
        mem.evictAll()
        synchronized(lock) {
            failedHostAt.clear()
        }
        if (exec.isShutdown) return
        exec.execute {
            try {
                cacheDir.listFiles()?.forEach { it.delete() }
            } catch (_: Exception) {
            }
        }
    }

    fun shutdown() {
        synchronized(lock) {
            inFlight.clear()
        }
        exec.shutdownNow()
    }

    private fun loadFromDisk(key: String): Bitmap? {
        val f = fileFor(key)
        if (!f.exists()) return null
        return try {
            f.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    private fun pruneDiskCacheIfNeeded() {
        val files = cacheDir.listFiles() ?: return
        if (files.size <= MAX_DISK_FILES) return
        files.sortBy { it.lastModified() }
        val toRemove = files.size - MAX_DISK_FILES
        for (i in 0 until toRemove) {
            files[i].delete()
        }
    }

    private fun downloadFavicon(key: String): Bitmap? {
        val urls = buildList {
            add("https://$key/favicon.ico")
            if (!isPrivateOrLocalHost(key)) {
                add("https://www.google.com/s2/favicons?sz=64&domain=$key")
            }
        }
        for (u in urls) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(u).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (conn.responseCode in 200..299) {
                    val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    if (bmp != null && bmp.width >= 16 && bmp.height >= 16) {
                        try {
                            FileOutputStream(fileFor(key)).use { out ->
                                bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                            }
                            pruneDiskCacheIfNeeded()
                        } catch (_: Exception) {
                        }
                        return bmp
                    }
                }
            } catch (_: Exception) {
                // Try next source.
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    companion object {
        private const val FAILED_RETRY_TTL_MS = 5 * 60 * 1000L
        private const val MAX_DISK_FILES = 200
        private val IPV4_REGEX = Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")

        internal fun isPrivateOrLocalHost(host: String): Boolean {
            val h = host.trim().lowercase().removeSuffix(".")
            if (h.isEmpty()) return true
            if (h == "localhost" || h.endsWith(".localhost") ||
                h.endsWith(".local") || h.endsWith(".lan") ||
                h.endsWith(".home.arpa") || h.endsWith(".internal")
            ) {
                return true
            }
            if (!h.contains('.')) return true // single-label intranet hostname
            if (h.contains(':')) return true  // IPv6 literal
            if (IPV4_REGEX.matches(h)) return true
            return false
        }
    }
}
