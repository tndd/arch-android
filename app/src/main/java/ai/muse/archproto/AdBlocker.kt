package ai.muse.archproto

/**
 * Shallow ad / tracker host filter matched by exact host or subdomain suffix.
 * Deliberately a small fixed list: no fetching, no updates, no user editing.
 */
internal object AdBlocker {

    private val blockedHosts: Set<String> = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "googletagservices.com",
        "ads.yahoo.com", "advertising.com", "adnxs.com", "adsrvr.org",
        "amazon-adsystem.com", "taboola.com", "outbrain.com", "criteo.com",
        "criteo.net", "rubiconproject.com", "pubmatic.com", "openx.net",
        "casalemedia.com", "contextweb.com", "smartadserver.com", "adform.net",
        "bidswitch.net", "sharethrough.com", "triplelift.com", "indexww.com",
        "adsafeprotected.com", "doubleverify.com", "scorecardresearch.com",
        "quantserve.com", "quantcount.com", "moatads.com", "zedo.com",
        "adtech.com", "serving-sys.com", "sizmek.com", "flashtalking.com",
        "innovid.com", "spotxchange.com", "teads.tv", "yieldmo.com",
        "sharethis.com", "addthis.com", "mathtag.com", "bluekai.com",
        "demdex.net", "everesttech.net", "adsymptotic.com", "pippio.com",
        "liadm.com", "33across.com", "gumgum.com", "undertone.com",
        "facebook.net", "analytics.twitter.com", "ads.twitter.com",
        "bat.bing.com", "ads.linkedin.com", "advertising.yahoo.com"
    )

    fun isBlockedHost(host: String): Boolean {
        val h = host.lowercase()
        if (h in blockedHosts) return true
        var dot = h.indexOf('.')
        while (dot >= 0) {
            if (h.substring(dot + 1) in blockedHosts) return true
            dot = h.indexOf('.', dot + 1)
        }
        return false
    }
}
