package ai.muse.archproto

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * アプリ内の直接 HTTP(S) 取得（ファビコン・検索サジェスト・メディアアートワーク等）を
 * 一元化する安全なクライアント：
 * - `https://` のみ許可（リダイレクト先を含め平文 HTTP への降格を遮断）
 * - ホスト名および解決済み全 IP アドレスがプライベート／ローカル帯域の場合は拒否（SSRF 防御）
 * - タイムアウト・リダイレクト回数・最大バイト数を厳格に制限
 * - 失敗時レスポンスの `errorStream` を確実にクローズ
 */
internal object SafeHttpClient {
    private const val MAX_REDIRECTS = 3

    fun getBytes(
        urlString: String,
        maxBytes: Int,
        connectTimeoutMs: Int = 4_000,
        readTimeoutMs: Int = 4_000,
        allowPrivateHosts: Boolean = false
    ): ByteArray? {
        var currentUrl = urlString.trim()
        for (hop in 0..MAX_REDIRECTS) {
            if (!currentUrl.startsWith("https://", ignoreCase = true)) return null
            val host = UrlPolicy.extractHost(currentUrl) ?: return null
            if (!allowPrivateHosts) {
                if (UrlPolicy.isStrictlyPrivateOrLocalHost(host)) return null
                val resolved = try {
                    InetAddress.getAllByName(host)
                } catch (_: Exception) {
                    return null
                }
                if (resolved.isEmpty() || resolved.any { UrlPolicy.isPrivateInetAddress(it) }) {
                    return null
                }
            }
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim()
                    closeQuietly(conn)
                    if (location.isNullOrEmpty() || hop == MAX_REDIRECTS) return null
                    val resolvedNext = try {
                        URI(currentUrl).resolve(location).toString()
                    } catch (_: Exception) {
                        return null
                    }
                    currentUrl = resolvedNext
                    continue
                }
                if (code !in 200..299) {
                    closeQuietly(conn)
                    return null
                }
                return conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) return null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    fun getTextUtf8(
        urlString: String,
        maxBytes: Int,
        connectTimeoutMs: Int = 2_500,
        readTimeoutMs: Int = 2_500
    ): String? {
        val bytes = getBytes(
            urlString = urlString,
            maxBytes = maxBytes,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs
        ) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun closeQuietly(conn: HttpURLConnection) {
        try { conn.errorStream?.close() } catch (_: Exception) {}
        try { conn.inputStream?.close() } catch (_: Exception) {}
    }
}
