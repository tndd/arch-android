package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class WebSecurityTest {

    @Test
    fun isSafeFallbackUrl_onlyAllowsHttpAndHttps() {
        assertTrue(MainActivity.isSafeFallbackUrl("https://example.com/path"))
        assertTrue(MainActivity.isSafeFallbackUrl("http://localhost:8080/"))
        assertTrue(MainActivity.isSafeFallbackUrl("  HTTPS://EXAMPLE.COM  "))
        assertFalse(MainActivity.isSafeFallbackUrl(null))
        assertFalse(MainActivity.isSafeFallbackUrl(""))
        assertFalse(MainActivity.isSafeFallbackUrl("javascript:alert(1)"))
        assertFalse(MainActivity.isSafeFallbackUrl("file:///etc/passwd"))
        assertFalse(MainActivity.isSafeFallbackUrl("intent://foo#Intent;end"))
        assertFalse(MainActivity.isSafeFallbackUrl("content://settings/secure"))
    }

    @Test
    fun isPrivateOrLocalHost_identifiesLocalAndIntranetHosts() {
        assertTrue(FaviconCache.isPrivateOrLocalHost("localhost"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("sub.localhost"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("127.0.0.1"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("192.168.1.1"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("10.0.2.2"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("printer.local"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("router.lan"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("nas.home.arpa"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("intranet"))
        assertTrue(FaviconCache.isPrivateOrLocalHost("::1"))

        assertFalse(FaviconCache.isPrivateOrLocalHost("github.com"))
        assertFalse(FaviconCache.isPrivateOrLocalHost("youtube.com"))
        assertFalse(FaviconCache.isPrivateOrLocalHost("mail.google.com"))
    }

    @Test
    fun sanitizeDownloadFileName_stripsPathsAndUnsafeCharacters() {
        assertEquals("report_2026.pdf", sanitizeDownloadFileName("../../report:2026.pdf", "bin"))
        assertEquals("photo_1_.png", sanitizeDownloadFileName("dir\\photo\"1\".png", "png"))
        assertTrue(sanitizeDownloadFileName("...", "txt").endsWith(".txt"))
    }

    @Test
    fun buildBlobDownloadScript_safelyQuotesControlCharacters() {
        val script = buildBlobDownloadScript("blob:https://example.com/a\n'\"\\b", "tok\n1")
        assertTrue(script.contains("\\n"))
        assertFalse(script.contains("blob:https://example.com/a\n"))
    }

    @Test
    fun runtimePermissionQueue_processesOverlappingRequestsSequentially() {
        val granted = mutableSetOf<String>()
        val launched = mutableListOf<List<String>>()
        val results = mutableListOf<Pair<String, Boolean>>()
        val queue = RuntimePermissionQueue(
            isGranted = { it in granted },
            launchSystemRequest = { perms -> launched += perms.toList() }
        )

        queue.enqueue(arrayOf("CAMERA")) { results += "first" to it }
        queue.enqueue(arrayOf("RECORD_AUDIO")) { results += "second" to it }
        // Only the first request is in flight while the second waits in the queue.
        assertEquals(listOf(listOf("CAMERA")), launched)
        assertTrue(results.isEmpty())

        granted += "CAMERA"
        queue.onSystemResult(true)
        assertEquals(listOf("first" to true), results)
        assertEquals(listOf(listOf("CAMERA"), listOf("RECORD_AUDIO")), launched)

        queue.onSystemResult(false)
        assertEquals(listOf("first" to true, "second" to false), results)
    }

    @Test
    fun artworkDecoder_boundsBytesAndComputesDownsampleFactor() {
        assertEquals(1, ArtworkDecoder.computeInSampleSize(512, 512, 512))
        assertEquals(2, ArtworkDecoder.computeInSampleSize(1024, 512, 512))
        assertEquals(4, ArtworkDecoder.computeInSampleSize(2048, 2048, 512))
        assertEquals(8, ArtworkDecoder.computeInSampleSize(4096, 2160, 512))

        val within = ArtworkDecoder.readBoundedBytes(ByteArrayInputStream(ByteArray(100)), maxBytes = 100)
        assertNotNull(within)
        assertEquals(100, within!!.size)

        val oversized = ArtworkDecoder.readBoundedBytes(ByteArrayInputStream(ByteArray(101)), maxBytes = 100)
        assertNull(oversized)
    }

    @Test
    fun httpSecurityPolicy_flagsPublicCleartextOnlyAndUpgradesToHttps() {
        assertTrue(HttpSecurityPolicy.isPublicCleartextHttp("http://example.com/page"))
        assertTrue(HttpSecurityPolicy.isPublicCleartextHttp("http://93.184.216.34/page"))
        assertTrue(HttpSecurityPolicy.isPublicCleartextHttp("http://[2606:2800:220:1:248:1893:25c8:1946]/"))
        assertTrue(HttpSecurityPolicy.isPublicCleartextHttp("http://example.com/?q=日本語"))
        assertTrue(HttpSecurityPolicy.isPublicCleartextHttp("http://sub_a.example.com/"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("https://example.com/page"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://localhost:8080/"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://127.0.0.1:8080/"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://10.0.0.1/status"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://172.16.5.4/status"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://192.168.1.10/status"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://[fc00::1]/"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://[::1]:8080/"))
        assertFalse(HttpSecurityPolicy.isPublicCleartextHttp("http://printer.local/"))
        assertEquals("https://example.com/path?a=1", HttpSecurityPolicy.toHttpsUpgradeUrl("http://example.com/path?a=1"))
    }

    @Test
    fun readerModeSanitizer_stripsDangerousTagsEventsAndProtocolRelativeUrls() {
        val dirty = """
            <p onclick="alert(1)">Hello</p>
            <script>evil()</script>
            <iframe src="https://evil.example"></iframe>
            <meta http-equiv="refresh" content="0;url=https://evil.example" />
            <a href="javascript:alert(1)">bad</a>
            <img src="//evil.example/tracker.png" />
            <a href="https://safe.example/doc">good</a>
        """.trimIndent()
        val clean = ReaderModeSanitizer.sanitize(dirty)
        assertFalse(clean.contains("<script"))
        assertFalse(clean.contains("<iframe"))
        assertFalse(clean.contains("<meta"))
        assertFalse(clean.contains("onclick"))
        assertFalse(clean.contains("javascript:"))
        assertFalse(clean.contains("//evil.example"))
        assertTrue(clean.contains("https://safe.example/doc"))
        assertTrue(clean.contains("Hello"))
    }

    @Test
    fun faviconDecoder_computeInSampleSize_boundsLargeImages() {
        assertEquals(1, FaviconDecoder.computeInSampleSize(128, 128))
        assertEquals(1, FaviconDecoder.computeInSampleSize(384, 384))
        assertEquals(2, FaviconDecoder.computeInSampleSize(512, 512))
        assertEquals(16, FaviconDecoder.computeInSampleSize(4096, 4096))
    }

    @Test
    fun sitePermissions_roundTripThroughBrowserStateJson() {
        val state = BrowserState.defaults()
        state.setSitePermission("www.Example.com", SITE_PERM_LOCATION, true)
        state.setSitePermission("example.com", SITE_PERM_CAMERA, false)
        assertEquals(true, state.getSitePermission("example.com", SITE_PERM_LOCATION))
        assertEquals(false, state.getSitePermission("www.example.com", SITE_PERM_CAMERA))

        val restored = BrowserState.fromJson(state.toJson())!!
        assertEquals(true, restored.getSitePermission("example.com", SITE_PERM_LOCATION))
        assertEquals(false, restored.getSitePermission("example.com", SITE_PERM_CAMERA))

        restored.removeSitePermission("example.com", SITE_PERM_CAMERA)
        assertNull(restored.getSitePermission("example.com", SITE_PERM_CAMERA))
        assertEquals(true, restored.getSitePermission("example.com", SITE_PERM_LOCATION))
    }

    @Test
    fun historyCap_holdsMoreThanLegacy200Entries() {
        val state = BrowserState.defaults()
        for (i in 1..450) {
            state.addHistory("Page $i", "https://example.com/$i", 1_700_000_000_000L + i)
        }
        assertEquals(450, state.history.size)
        assertEquals(3000, MAX_HISTORY_ENTRIES)
    }
}
