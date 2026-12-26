package ai.muse.archproto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Pure-Kotlin ICO container inspector & quality guard (JVM-testable).
 * Android's `BitmapFactory` decodes only the first entry of a multi-resolution
 * `.ico` file (often a 16x16 1-bit-alpha bitmap that looks jagged when scaled
 * up). Extracting the highest-resolution PNG/32-bit entry prevents jaggies.
 */
internal object FaviconDecoder {
    private val PNG_MAGIC = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    const val PREFERRED_MIN_PX = 48

    private fun readU16LE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readU32LE(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)

    private fun writeU16LE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeU32LE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun isPngAt(b: ByteArray, off: Int, len: Int): Boolean {
        if (len < PNG_MAGIC.size || off < 0 || off + PNG_MAGIC.size > b.size) return false
        for (i in PNG_MAGIC.indices) {
            if (b[off + i] != PNG_MAGIC[i]) return false
        }
        return true
    }

    fun isIco(bytes: ByteArray): Boolean {
        if (bytes.size < 22) return false
        val reserved = readU16LE(bytes, 0)
        val type = readU16LE(bytes, 2)
        val count = readU16LE(bytes, 4)
        return reserved == 0 && type == 1 && count in 1..64
    }

    /**
     * If [bytes] is a valid `.ico` container, returns either:
     * - the raw PNG slice of the highest-resolution embedded PNG entry, or
     * - a synthesized single-entry `.ico` containing only the highest-resolution
     *   / highest-bit-depth BMP entry so Android decodes that exact frame.
     * Returns null if [bytes] is not an ICO or has no valid entries.
     */
    fun extractBestIcoPayload(bytes: ByteArray): ByteArray? {
        if (!isIco(bytes)) return null
        val count = readU16LE(bytes, 4)
        if (6 + count * 16 > bytes.size) return null

        var bestScore = -1L
        var bestEntryOffset = -1
        var bestImgOffset = -1
        var bestImgSize = -1
        var bestIsPng = false

        for (i in 0 until count) {
            val dirOff = 6 + i * 16
            val rawW = bytes[dirOff].toInt() and 0xFF
            val rawH = bytes[dirOff + 1].toInt() and 0xFF
            val w = if (rawW == 0) 256 else rawW
            val h = if (rawH == 0) 256 else rawH
            val bitCount = readU16LE(bytes, dirOff + 6)
            val size = readU32LE(bytes, dirOff + 8)
            val imgOff = readU32LE(bytes, dirOff + 12)
            if (size <= 0L || imgOff < 0L || imgOff + size > bytes.size.toLong()) continue

            val isPng = isPngAt(bytes, imgOff.toInt(), size.toInt())
            // Cap effective dimension at 128 so 256px doesn't dwarf bit-depth preference when both are crisp,
            // while strongly preferring >=48px and embedded PNG / 32-bit RGBA over 16x16 1-bit icons.
            val dim = minOf(maxOf(w, h), 256).toLong()
            val qualityTier = when {
                isPng -> 3L
                bitCount >= 32 -> 2L
                bitCount >= 24 -> 1L
                else -> 0L
            }
            val score = dim * 1000L + qualityTier * 100L + bitCount.toLong()
            if (score > bestScore) {
                bestScore = score
                bestEntryOffset = dirOff
                bestImgOffset = imgOff.toInt()
                bestImgSize = size.toInt()
                bestIsPng = isPng
            }
        }

        if (bestEntryOffset < 0 || bestImgOffset < 0 || bestImgSize <= 0) return null
        if (bestIsPng) {
            return bytes.copyOfRange(bestImgOffset, bestImgOffset + bestImgSize)
        }
        // Rebuild a single-entry ICO pointing strictly to the best frame.
        val single = ByteArray(22 + bestImgSize)
        writeU16LE(single, 0, 0)
        writeU16LE(single, 2, 1)
        writeU16LE(single, 4, 1)
        System.arraycopy(bytes, bestEntryOffset, single, 6, 12)
        writeU32LE(single, 18, 22)
        System.arraycopy(bytes, bestImgOffset, single, 22, bestImgSize)
        return single
    }

    /**
     * Prevents a lower-resolution icon (e.g. a 16x16 fallback from a redirect
     * page) from overwriting an already-cached high-resolution icon.
     */
    fun shouldReplaceExisting(
        existingWidth: Int,
        existingHeight: Int,
        candidateWidth: Int,
        candidateHeight: Int
    ): Boolean {
        val existingDim = minOf(existingWidth, existingHeight)
        val candidateDim = minOf(candidateWidth, candidateHeight)
        if (candidateDim <= 0) return false
        if (existingDim <= 0) return true
        // Never downgrade a crisp icon (>= 48px) to a smaller one.
        if (existingDim >= PREFERRED_MIN_PX && candidateDim < existingDim) return false
        // Even below 48px, never replace with a strictly smaller bitmap.
        if (candidateDim < existingDim) return false
        return true
    }
}

/**
 * Memory + disk favicon cache with background fetch, ICO multi-frame decoding,
 * high-resolution preservation, and per-host version tracking so RecyclerView
 * DiffUtil refreshes all rows for a host when a sharper icon arrives.
 */
class FaviconCache(context: Context) {
    private val cacheDir = File(context.cacheDir, "favicons").apply { mkdirs() }
    private val mem = LruCache<String, Bitmap>(160)
    private val exec = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val inFlight = mutableMapOf<String, MutableList<(Bitmap) -> Unit>>()
    private val failedHostAt = mutableMapOf<String, Long>()
    private val hostVersions = mutableMapOf<String, Int>()

    private fun keyFor(host: String): String = host.lowercase().removePrefix("www.")

    private fun fileFor(key: String): File {
        val md = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val hex = md.take(12).joinToString("") { "%02x".format(it) }
        return File(cacheDir, "v2_$hex.png")
    }

    fun getCached(host: String?): Bitmap? {
        if (host.isNullOrBlank()) return null
        return mem.get(keyFor(host))
    }

    fun getVersion(host: String?): Int {
        if (host.isNullOrBlank()) return 0
        val key = keyFor(host)
        synchronized(lock) {
            return hostVersions[key] ?: if (mem.get(key) != null) 1 else 0
        }
    }

    fun put(host: String?, bitmap: Bitmap?) {
        if (host.isNullOrBlank() || bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return
        val key = keyFor(host)
        val existing = mem.get(key)
        if (existing != null && !FaviconDecoder.shouldReplaceExisting(
                existing.width, existing.height, bitmap.width, bitmap.height
            )
        ) {
            return
        }
        mem.put(key, bitmap)
        synchronized(lock) {
            failedHostAt.remove(key)
            hostVersions[key] = (hostVersions[key] ?: 0) + 1
        }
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
            var resolvedBmp: Bitmap? = bmp
            synchronized(lock) {
                callbacks = inFlight.remove(key) ?: emptyList()
                if (bmp == null) {
                    failedHostAt[key] = System.currentTimeMillis()
                } else {
                    val current = mem.get(key)
                    if (current != null && !FaviconDecoder.shouldReplaceExisting(
                            current.width, current.height, bmp.width, bmp.height
                        )
                    ) {
                        resolvedBmp = current
                    } else {
                        mem.put(key, bmp)
                        hostVersions[key] = (hostVersions[key] ?: 0) + 1
                    }
                }
            }
            val deliver = resolvedBmp
            if (deliver != null) {
                mainHandler.post {
                    for (cb in callbacks) cb(deliver)
                }
            }
        }
    }

    fun clearAll() {
        mem.evictAll()
        synchronized(lock) {
            failedHostAt.clear()
            hostVersions.clear()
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
        // Clean up legacy v1 cache files first so old jagged icons do not waste space.
        for (f in files) {
            if (!f.name.startsWith("v2_")) {
                f.delete()
            }
        }
        val current = cacheDir.listFiles() ?: return
        if (current.size <= MAX_DISK_FILES) return
        current.sortBy { it.lastModified() }
        val toRemove = current.size - MAX_DISK_FILES
        for (i in 0 until toRemove) {
            current[i].delete()
        }
    }

    private fun fetchAndDecode(urlString: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_FAVICON_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            val payload = FaviconDecoder.extractBestIcoPayload(bytes) ?: bytes
            val bmp = BitmapFactory.decodeByteArray(payload, 0, payload.size)
            if (bmp != null && bmp.width >= 16 && bmp.height >= 16) bmp else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadFavicon(key: String): Bitmap? {
        var best: Bitmap? = fetchAndDecode("https://$key/favicon.ico")
        val bestDim = best?.let { minOf(it.width, it.height) } ?: 0
        if (bestDim < FaviconDecoder.PREFERRED_MIN_PX && !isPrivateOrLocalHost(key)) {
            val highRes = fetchAndDecode("https://www.google.com/s2/favicons?sz=128&domain=$key")
            val highDim = highRes?.let { minOf(it.width, it.height) } ?: 0
            if (highRes != null && highDim > bestDim) {
                best = highRes
            }
        }
        if (best != null) {
            try {
                FileOutputStream(fileFor(key)).use { out ->
                    best.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                pruneDiskCacheIfNeeded()
            } catch (_: Exception) {
            }
        }
        return best
    }

    companion object {
        private const val FAILED_RETRY_TTL_MS = 5 * 60 * 1000L
        private const val MAX_DISK_FILES = 200
        private const val MAX_FAVICON_BYTES = 512 * 1024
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
