package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockerTest {

    @Test
    fun isBlockedHost_matchesExactAndSubdomains() {
        assertTrue(AdBlocker.isBlockedHost("doubleclick.net"))
        assertTrue(AdBlocker.isBlockedHost("googleads.g.doubleclick.net"))
        assertTrue(AdBlocker.isBlockedHost("AD.DOUBLECLICK.NET"))
        assertFalse(AdBlocker.isBlockedHost("notdoubleclick.net"))
        assertFalse(AdBlocker.isBlockedHost("github.com"))
        assertFalse(AdBlocker.isBlockedHost("www.youtube.com"))
    }
}
