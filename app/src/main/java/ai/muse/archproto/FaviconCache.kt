package ai.muse.archproto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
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
    const val MAX_DECODED_DIM_PX = 192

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
        if (candidateDim < existingDim) return false
        return true
    }

    /** 画像デコード時の OOM を防ぐための 2 の冪ダウンサンプリング係数を計算する。 */
    fun computeInSampleSize(width: Int, height: Int, maxDim: Int = MAX_DECODED_DIM_PX): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        var sample = 1
        while (maxOf(width / sample, height / sample) > maxDim * 2) {
            sample *= 2
        }
        return sample
    }
}

/**
 * Memory (byte-bounded LRU) + disk favicon cache with background fetch,
 * ICO multi-frame decoding, safe downsampling, atomic disk writes,
 * generation-guarded cache clearing, and per-host version tracking.
 */
class FaviconCache(context: Context) {
    private val cacheDir = File(context.cacheDir, "favicons").apply { mkdirs() }
    private val mem = object : LruCache<String, Bitmap>(MAX_MEM_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1024)
    }
    private val exec = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val diskLock = Any()
    private val inFlight = mutableMapOf<String, MutableList<(Bitmap) -> Unit>>()
    private val failedHostAt = mutableMapOf<String, Long>()
    private val hostVersions = mutableMapOf<String, Int>()
    private var clearGeneration: Long = 0L
    private var writesSincePrune: Int = 0

    private fun keyFor(host: String): String = host.trim().lowercase().removePrefix("www.").trimEnd('.')

    private fun fileFor(key: String): File {
        val md = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val hex = md.take(12).joinToString("") { "%02x".format(it) }
        return File(cacheDir, "v2_$hex.png")
    }

    fun getCached(host: String?): Bitmap? {
        if (host.isNullOrBlank()) return null
        val key = keyFor(host)
        synchronized(lock) {
            return mem.get(key)
        }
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
        val gen: Long
        synchronized(lock) {
            val existing = mem.get(key)
            if (existing != null) {
                val existingDim = minOf(existing.width, existing.height)
                val candidateDim = minOf(bitmap.width, bitmap.height)
                if (!FaviconDecoder.shouldReplaceExisting(
                        existing.width, existing.height, bitmap.width, bitmap.height
                    ) || (existingDim >= FaviconDecoder.PREFERRED_MIN_PX && candidateDim == existingDim)
                ) {
                    return
                }
            }
            mem.put(key, bitmap)
            failedHostAt.remove(key)
            hostVersions[key] = (hostVersions[key] ?: 0) + 1
            gen = clearGeneration
        }
        submitBg {
            if (synchronized(lock) { clearGeneration != gen }) return@submitBg
            saveToDiskAtomic(key, bitmap)
        }
    }

    fun fetch(host: String?, onReady: (Bitmap) -> Unit) {
        if (host.isNullOrBlank() || exec.isShutdown) return
        val key = keyFor(host)
        val now = System.currentTimeMillis()
        val gen: Long
        synchronized(lock) {
            mem.get(key)?.let {
                onReady(it)
                return
            }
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
            gen = clearGeneration
        }

        val accepted = submitBg {
            val bmp = loadFromDisk(key) ?: downloadFavicon(key, gen)
            val callbacks: List<(Bitmap) -> Unit>
            var resolvedBmp: Bitmap? = bmp
            synchronized(lock) {
                callbacks = inFlight.remove(key) ?: emptyList()
                if (clearGeneration != gen) {
                    return@submitBg
                }
                if (bmp == null) {
                    if (failedHostAt.size > MAX_TRACKED_HOSTS) failedHostAt.clear()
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
                        if (hostVersions.size > MAX_TRACKED_HOSTS) hostVersions.clear()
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
        if (!accepted) {
            synchronized(lock) { inFlight.remove(key) }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            clearGeneration++
            mem.evictAll()
            failedHostAt.clear()
            hostVersions.clear()
            inFlight.clear()
        }
        submitBg {
            synchronized(diskLock) {
                try {
                    cacheDir.listFiles()?.forEach { it.delete() }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun shutdown() {
        synchronized(lock) {
            clearGeneration++
            inFlight.clear()
        }
        exec.shutdownNow()
    }

    private fun submitBg(task: () -> Unit): Boolean {
        if (exec.isShutdown) return false
        return try {
            exec.execute(task)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun decodeBoundedBitmap(bytes: ByteArray): Bitmap? {
        val payload = FaviconDecoder.extractBestIcoPayload(bytes) ?: bytes
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(payload, 0, payload.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = FaviconDecoder.computeInSampleSize(bounds.outWidth, bounds.outHeight)
        }
        val bmp = BitmapFactory.decodeByteArray(payload, 0, payload.size, opts)
        return if (bmp != null && bmp.width >= 16 && bmp.height >= 16) bmp else null
    }

    private fun loadFromDisk(key: String): Bitmap? {
        val bytes = synchronized(diskLock) {
            val f = fileFor(key)
            if (!f.exists()) return null
            val len = f.length()
            if (len <= 0L || len > MAX_FAVICON_BYTES) {
                try { f.delete() } catch (_: Exception) {}
                return null
            }
            try {
                f.setLastModified(System.currentTimeMillis())
                f.readBytes()
            } catch (_: Exception) {
                try { f.delete() } catch (_: Exception) {}
                return null
            }
        }
        val bmp = try {
            decodeBoundedBitmap(bytes)
        } catch (_: Exception) {
            null
        }
        if (bmp == null) {
            synchronized(diskLock) {
                try { fileFor(key).delete() } catch (_: Exception) {}
            }
        }
        return bmp
    }

    private fun saveToDiskAtomic(key: String, bitmap: Bitmap) {
        synchronized(diskLock) {
            try {
                val target = fileFor(key)
                val tmp = File(cacheDir, "${target.name}.tmp")
                FileOutputStream(tmp).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                if (!tmp.renameTo(target)) {
                    FileOutputStream(target).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    tmp.delete()
                }
                writesSincePrune++
                if (writesSincePrune >= PRUNE_INTERVAL_WRITES) {
                    writesSincePrune = 0
                    pruneDiskCacheLocked()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun pruneDiskCacheLocked() {
        val files = cacheDir.listFiles() ?: return
        for (f in files) {
            if (!f.name.startsWith("v2_") || f.name.endsWith(".tmp")) {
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
        val bytes = SafeHttpClient.getBytes(
            urlString = urlString,
            maxBytes = MAX_FAVICON_BYTES,
            connectTimeoutMs = 4_000,
            readTimeoutMs = 4_000
        ) ?: return null
        return try {
            decodeBoundedBitmap(bytes)
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadFavicon(key: String, gen: Long): Bitmap? {
        var best: Bitmap? = fetchAndDecode("https://$key/favicon.ico")
        val bestDim = best?.let { minOf(it.width, it.height) } ?: 0
        if (bestDim < FaviconDecoder.PREFERRED_MIN_PX && !isPrivateOrLocalHost(key)) {
            val encodedDomain = URLEncoder.encode(key, "UTF-8")
            val highRes = fetchAndDecode("https://www.google.com/s2/favicons?sz=128&domain=$encodedDomain")
            val highDim = highRes?.let { minOf(it.width, it.height) } ?: 0
            if (highRes != null && highDim > bestDim) {
                best = highRes
            }
        }
        if (best != null && synchronized(lock) { clearGeneration == gen }) {
            saveToDiskAtomic(key, best)
        }
        return best
    }

    companion object {
        private const val FAILED_RETRY_TTL_MS = 5 * 60 * 1000L
        private const val MAX_MEM_CACHE_BYTES = 4 * 1024 * 1024
        private const val MAX_DISK_FILES = 200
        private const val MAX_FAVICON_BYTES = 512 * 1024
        private const val MAX_TRACKED_HOSTS = 512
        private const val PRUNE_INTERVAL_WRITES = 16

        /** 外部ルックアップ（Google s2）を控えるべきローカル/プライベート/IPホストか判定する。 */
        internal fun isPrivateOrLocalHost(host: String): Boolean =
            UrlPolicy.shouldSkipExternalLookupForHost(host)
    }
}
