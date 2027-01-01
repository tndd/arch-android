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
        assertTrue(AdBlocker.isBlockedHost("adservice.google.co.jp"))
        assertFalse(AdBlocker.isBlockedHost("notdoubleclick.net"))
        assertFalse(AdBlocker.isBlockedHost("github.com"))
        assertFalse(AdBlocker.isBlockedHost("www.youtube.com"))
    }

    @Test
    fun shouldBlockRequest_blocksYouTubeAdsWithoutBreakingNormalVideo() {
        // First-party YouTube ad endpoints are blocked
        assertTrue(AdBlocker.shouldBlockRequest("https://m.youtube.com/api/stats/ads?v=1", "m.youtube.com", "/api/stats/ads"))
        assertTrue(AdBlocker.shouldBlockRequest("https://www.youtube.com/pagead/adview?x=1", "www.youtube.com", "/pagead/adview"))
        assertTrue(AdBlocker.shouldBlockRequest("https://www.youtube.com/ptracking?a=1", "www.youtube.com", "/ptracking"))
        assertTrue(AdBlocker.shouldBlockRequest("https://m.youtube.com/get_midroll_info?v=abc", "m.youtube.com", "/get_midroll_info"))

        // Normal YouTube API & watch pages remain allowed
        assertFalse(AdBlocker.shouldBlockRequest("https://m.youtube.com/watch?v=dQw4w9WgXcQ", "m.youtube.com", "/watch"))
        assertFalse(AdBlocker.shouldBlockRequest("https://m.youtube.com/youtubei/v1/player", "m.youtube.com", "/youtubei/v1/player"))

        // Ad-tagged googlevideo streams are blocked; normal video streams are allowed
        assertTrue(AdBlocker.shouldBlockRequest("https://rr1---sn-abc.googlevideo.com/videoplayback?expire=1&oad=1", "rr1---sn-abc.googlevideo.com", "/videoplayback"))
        assertTrue(AdBlocker.shouldBlockRequest("https://rr1---sn-abc.googlevideo.com/videoplayback?adformat=15_2_1", "rr1---sn-abc.googlevideo.com", "/videoplayback"))
        assertTrue(AdBlocker.shouldBlockRequest("https://rr1---sn-abc.googlevideo.com/videoplayback?id=1&ctier=L", "rr1---sn-abc.googlevideo.com", "/videoplayback"))
        assertFalse(AdBlocker.shouldBlockRequest("https://rr1---sn-abc.googlevideo.com/videoplayback?expire=1&itag=18", "rr1---sn-abc.googlevideo.com", "/videoplayback"))
        // Trailing dot FQDN & ctier=L boundary check
        assertTrue(AdBlocker.isBlockedHost("doubleclick.net."))
        assertTrue(AdBlocker.shouldBlockRequest("https://rr1.googlevideo.com/videoplayback?ctier=L&itag=18", "rr1.googlevideo.com", "/videoplayback"))
        assertFalse(AdBlocker.shouldBlockRequest("https://rr1.googlevideo.com/videoplayback?ctier=LIVE&itag=18", "rr1.googlevideo.com", "/videoplayback"))
    }

    @Test
    fun injectedScripts_avoidUnconditionalPollingAndTargetObservers() {
        // AdBlocker YouTube script scopes attribute observation to the player and stops ad timer when idle
        assertTrue(AdBlocker.youtubeAdBlockScript.contains("stopAdTimer"))
        assertTrue(AdBlocker.youtubeAdBlockScript.contains("attachPlayerObserver"))
        assertTrue(AdBlocker.youtubeAdBlockScript.contains("if (document.hidden)"))
        assertTrue(AdBlocker.youtubeAdBlockScript.contains("savedPlaybackRate"))
        assertTrue(AdBlocker.youtubeDocumentStartScript.contains("youtube.com"))

        // MediaBridge debounces DOM scans and clears its polling interval when not playing
        assertTrue(MediaBridge.script.contains("stopPolling"))
        assertTrue(MediaBridge.script.contains("scheduleScan"))
        assertTrue(MediaBridge.script.contains("clearInterval(pollTimer)"))
    }

    @Test
    fun isGoogleHost_matchesSearchHostsOnly() {
        listOf("google.com", "www.google.com", "www.google.co.jp", "google.de", "www.google.com.au").forEach {
            assertTrue(it, AdBlocker.isGoogleHost(it))
        }
        listOf("mail.google.com", "maps.google.co.jp", "google.example.com", "notgoogle.com", "google.com.evil.test", null).forEach {
            assertFalse(it.toString(), AdBlocker.isGoogleHost(it))
        }
    }

    @Test
    fun documentStartScript_coversGoogleSearchAndYouTube() {
        assertTrue(AdBlocker.documentStartScript.contains("#tads"))
        assertTrue(AdBlocker.documentStartScript.contains("ytd-ad-slot-renderer"))
    }
}
