package ai.muse.archproto

import java.net.InetAddress
import java.net.URI

/**
 * URL・ホスト正規化、厳密なプライベート/ローカル IP 判定、平文 HTTP 保護ポリシーを集約する
 * 純粋 Kotlin モジュール（JVM 単体テスト可能）。
 */
internal object UrlPolicy {
    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    /**
     * URL からホスト名を抽出する。クエリやパスに未エンコード文字が含まれる場合や
     * アンダースコアを含むホスト名でも安全に抽出できるようフォールバックを備える。
     */
    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        val uriHost = try {
            URI(trimmed).host
        } catch (_: Exception) {
            null
        }
        val raw = if (!uriHost.isNullOrBlank()) {
            uriHost
        } else {
            extractAuthorityHost(trimmed)
        }
        return raw?.trim()?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    }

    private fun extractAuthorityHost(trimmed: String): String? {
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) return null
        val afterScheme = trimmed.substring(schemeIdx + 3)
        val authority = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfter('@')
        if (authority.isEmpty()) return null
        return if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end > 1) authority.substring(1, end) else null
        } else {
            authority.substringBefore(':').takeIf { it.isNotEmpty() }
        }
    }

    /** ドメイン単位の設定（倍率・PC版・ダークモード・サイト権限）向けの正規化キー。 */
    fun normalizeDomainKey(urlOrHost: String?): String? {
        if (urlOrHost.isNullOrBlank() || isNewTabUrl(urlOrHost)) return null
        val trimmed = urlOrHost.trim()
        val host = if (trimmed.contains("://")) {
            val scheme = trimmed.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return null
            extractHost(trimmed)
        } else {
            trimmed.lowercase().trimEnd('.')
        }
        return host?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
    }

    /** IPv4 リテラルを 4 オクテットにパースする（各 0..255）。不正なら null。 */
    fun parseIpv4Octets(host: String): IntArray? {
        val match = IPV4_REGEX.matchEntire(host) ?: return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val v = match.groupValues[i + 1].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    /** IPv4 リテラルか判定（パブリック IP も含む）。 */
    fun isIpv4Literal(host: String): Boolean = parseIpv4Octets(host) != null

    /** IPv6 リテラルか判定（角括弧付きも許容、パブリック IPv6 も含む）。 */
    fun isIpv6Literal(host: String): Boolean {
        val bare = host.removePrefix("[").removeSuffix("]")
        return bare.contains(':')
    }

    /**
     * 厳密なローカル／プライベートネットワーク判定（RFC 1918 / Loopback / Link-Local /
     * CGNAT / ULA / `.local` / `.localhost` / 単一ラベルホスト等）。
     * パブリック IPv4（例: 93.184.216.34）やパブリック IPv6（例: 2606:2800:220:1:...）は
     * `false` を返す。
     */
    fun isStrictlyPrivateOrLocalHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.') ?: return true
        if (h.isEmpty()) return true
        if (h == "localhost" ||
            h.endsWith(".localhost") ||
            h.endsWith(".local") ||
            h.endsWith(".lan") ||
            h.endsWith(".home.arpa") ||
            h.endsWith(".internal")
        ) {
            return true
        }
        val ipv4 = parseIpv4Octets(h)
        if (ipv4 != null) {
            return isPrivateIpv4(ipv4)
        }
        if (h.contains(':')) {
            return isPrivateIpv6(h)
        }
        if (!h.contains('.')) return true // single-label intranet hostname
        return false
    }

    private fun isPrivateIpv4(o: IntArray): Boolean {
        val a = o[0]
        val b = o[1]
        return when {
            a == 0 -> true                          // 0.0.0.0/8 (this network)
            a == 10 -> true                         // 10.0.0.0/8 (RFC 1918)
            a == 100 && b in 64..127 -> true        // 100.64.0.0/10 (CGNAT)
            a == 127 -> true                        // 127.0.0.0/8 (loopback)
            a == 169 && b == 254 -> true            // 169.254.0.0/16 (link-local)
            a == 172 && b in 16..31 -> true         // 172.16.0.0/12 (RFC 1918)
            a == 192 && b == 168 -> true            // 192.168.0.0/16 (RFC 1918)
            a >= 224 -> true                        // multicast / reserved
            else -> false
        }
    }

    private fun isPrivateIpv6(raw: String): Boolean {
        val addrStr = raw.substringBefore('%')
        val addr = try {
            InetAddress.getByName(addrStr)
        } catch (_: Exception) {
            // パース不能な不正 IPv6 は安全側（非ローカル / あるいは利用側が拒否）だが、
            // SSRF 防御側では isPrivateAddress(InetAddress) で別途検証する。
            return false
        }
        return isPrivateInetAddress(addr)
    }

    /** 解決済み [InetAddress] がローカル・プライベート・予約帯域か厳密判定（SSRF 防御用）。 */
    fun isPrivateInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (bytes.size == 4) {
            return isPrivateIpv4(
                intArrayOf(
                    bytes[0].toInt() and 0xFF,
                    bytes[1].toInt() and 0xFF,
                    bytes[2].toInt() and 0xFF,
                    bytes[3].toInt() and 0xFF
                )
            )
        }
        if (bytes.size == 16) {
            val first = bytes[0].toInt() and 0xFF
            // fc00::/7 (Unique Local Address)
            if ((first and 0xFE) == 0xFC) return true
            // IPv4-mapped IPv6 (::ffff:a.b.c.d)
            var isV4Mapped = true
            for (i in 0 until 10) if (bytes[i].toInt() != 0) isV4Mapped = false
            if (isV4Mapped && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF) {
                return isPrivateIpv4(
                    intArrayOf(
                        bytes[12].toInt() and 0xFF,
                        bytes[13].toInt() and 0xFF,
                        bytes[14].toInt() and 0xFF,
                        bytes[15].toInt() and 0xFF
                    )
                )
            }
        }
        return false
    }

    /**
     * 外部サービス（Google s2 等）へホスト名を送信しないための判定。
     * ローカルホストに加えてすべての IP リテラルへの外部問い合わせを抑止する。
     */
    fun shouldSkipExternalLookupForHost(host: String): Boolean {
        val h = host.trim().lowercase().trimEnd('.')
        if (h.isEmpty()) return true
        if (isIpv4Literal(h) || isIpv6Literal(h)) return true
        return isStrictlyPrivateOrLocalHost(h)
    }
}

/** 平文 HTTP の公開サイト判定と HTTPS アップグレード URL 生成（JVM単体テスト可能）。 */
internal object HttpSecurityPolicy {
    fun extractHost(url: String?): String? = UrlPolicy.extractHost(url)

    /**
     * 公開サイト向けの平文 `http://` かどうかを判定する。
     * - ローカル／プライベート IP・ホスト名は警告対象外（`false`）。
     * - パブリック IPv4 / IPv6 を含む公開ホストは警告対象（`true`）。
     * - ホスト抽出に失敗した不正 `http://` URL は Fail-Closed（`true`）とする。
     */
    fun isPublicCleartextHttp(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return false
        val host = extractHost(trimmed) ?: return true
        return !UrlPolicy.isStrictlyPrivateOrLocalHost(host)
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
