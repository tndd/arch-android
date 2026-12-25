package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
