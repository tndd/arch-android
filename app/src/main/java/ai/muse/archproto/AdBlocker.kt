package ai.muse.archproto

/**
 * Multi-layered ad & tracker blocker supporting general sites, Google Search and YouTube:
 * 1. Network layer ([shouldBlockRequest]): blocks third-party ad/tracker hosts,
 *    YouTube first-party ad endpoints, and ad-tagged googlevideo streams.
 * 2. Page layer ([youtubeAdBlockScript]): hides YouTube mobile/desktop ad DOM
 *    slots, strips ad payloads (`adPlacements`, `playerAds`, `adSlots`) from
 *    `ytInitialPlayerResponse` / `fetch` / `XHR` / `JSON.parse`, and fast-skips
 *    any ad that still enters `.ad-showing` state on the HTML5 player.
 * 3. Page layer ([googleSearchAdHideScript]): hides sponsored blocks that Google
 *    Search renders as first-party HTML, which the network layer cannot block.
 */
internal object AdBlocker {

    private val blockedHosts: Set<String> = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "googletagservices.com",
        "adservice.google.com", "adservice.google.co.jp", "2mdn.net",
        "fundingchoicesmessages.google.com",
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
        "bat.bing.com", "ads.linkedin.com", "advertising.yahoo.com",
        "ads.youtube.com"
    )

    private val youtubeAdPathPrefixes = listOf(
        "/api/stats/ads",
        "/pagead/",
        "/ptracking",
        "/pcs/activeview",
        "/get_midroll_info",
        "/ad_data_204",
        "/youtubei/v1/att/get"
    )

    private val googlevideoCtierLRegex = Regex("""[?&]ctier=L(?:&|$)""")

    fun isBlockedHost(host: String): Boolean {
        val h = host.trim().lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        if (h in blockedHosts) return true
        var dot = h.indexOf('.')
        while (dot >= 0) {
            if (h.substring(dot + 1) in blockedHosts) return true
            dot = h.indexOf('.', dot + 1)
        }
        return false
    }

    /** `www.google.com` や `google.co.jp`。`mail.google.com` などのサブドメインは含めない。 */
    private const val GOOGLE_HOST_PATTERN = "^(www\\.)?google\\.(com|[a-z]{2}|com?\\.[a-z]{2})$"
    private val googleHostRegex = Regex(GOOGLE_HOST_PATTERN)

    fun isGoogleHost(host: String?): Boolean =
        host != null && googleHostRegex.matches(host.trim().lowercase().trimEnd('.'))

    /**
     * 検索結果の広告枠（テキスト広告とショッピング広告）を隠す。クラス名は変わりやすいので
     * ID と data 属性で指定する。同じ文書内の移動でも効くよう、パスでは絞らない。
     */
    val googleSearchAdHideScript: String = """
        (function() {
          if (!/$GOOGLE_HOST_PATTERN/.test(location.hostname)) return;
          function add() {
            if (document.getElementById('arch-google-adblock-css')) return true;
            var root = document.head || document.documentElement;
            if (!root) return false;
            var style = document.createElement('style');
            style.id = 'arch-google-adblock-css';
            style.textContent = '#tads,#tadsb,#bottomads,[data-text-ad],[data-dsktp-pla-or-su]{display:none!important}';
            root.appendChild(style);
            return true;
          }
          if (!add()) {
            new MutationObserver(function(_, observer) { if (add()) observer.disconnect(); })
              .observe(document, { childList: true });
          }
        })();
    """.trimIndent()

    fun isYouTubeHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.trim().lowercase().trimEnd('.')
        return h == "youtube.com" ||
            h.endsWith(".youtube.com") ||
            h == "youtu.be" ||
            h == "youtube-nocookie.com" ||
            h.endsWith(".youtube-nocookie.com")
    }

    fun shouldBlockRequest(url: String, host: String?, path: String? = null): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.trim().lowercase().trimEnd('.')
        if (isBlockedHost(h)) return true

        val p = path ?: extractPath(url)
        if (isYouTubeHost(h)) {
            if (youtubeAdPathPrefixes.any { p.startsWith(it) }) return true
            if (p == "/generate_204" && (url.contains("ad_") || url.contains("adformat="))) {
                return true
            }
        }

        if (h == "googlevideo.com" || h.endsWith(".googlevideo.com")) {
            if (url.contains("&oad=") || url.contains("?oad=") ||
                url.contains("&adformat=") || url.contains("?adformat=") ||
                googlevideoCtierLRegex.containsMatchIn(url)
            ) {
                return true
            }
        }

        return false
    }

    private fun extractPath(url: String): String {
        val schemeIdx = url.indexOf("://")
        val afterScheme = if (schemeIdx >= 0) schemeIdx + 3 else 0
        val queryStart = url.indexOf('?', afterScheme).let { if (it < 0) url.length else it }
        val hashStart = url.indexOf('#', afterScheme).let { if (it < 0) url.length else it }
        val end = minOf(queryStart, hashStart)
        val slashIdx = url.indexOf('/', afterScheme)
        if (slashIdx < 0 || slashIdx >= end) return "/"
        return url.substring(slashIdx, end)
    }

    /**
     * Idempotent script injected on YouTube pages (mobile & desktop) when
     * ad blocking is enabled:
     * - Cosmetic CSS hiding promoted cards, banners, and player ad overlays
     * - Player JSON pruning via JSON.parse / fetch / XHR hooks
     * - Active `.ad-showing` fallback that mutes, seeks to end, and clicks skip
     */
    val youtubeAdBlockScript: String = """
        (function() {
          if (window.__archYtAdBlockInstalled) {
            if (typeof window.__archYtPruneOnce === 'function') window.__archYtPruneOnce();
            return;
          }
          window.__archYtAdBlockInstalled = true;

          // 1. Cosmetic CSS for mobile (ytm-*) and desktop (ytd-*) ad slots
          function ensureStyle() {
            if (document.getElementById('arch-yt-adblock-css')) return;
            var css = [
              'ytm-promoted-sparkles-web-renderer',
              'ytm-promoted-sparkles-text-search-renderer',
              'ytm-promoted-video-renderer',
              'ytm-companion-ad-renderer',
              'ytm-companion-slot',
              'ytm-ad-slot-renderer',
              'ytm-mealbar-promo-renderer',
              'ytm-statement-banner-renderer',
              'ad-slot-renderer',
              'ytd-ad-slot-renderer',
              'ytd-promoted-sparkles-web-renderer',
              'ytd-promoted-video-renderer',
              'ytd-in-feed-ad-layout-renderer',
              'ytd-display-ad-renderer',
              'ytd-companion-slot-renderer',
              'ytd-banner-promo-renderer',
              'ytd-statement-banner-renderer',
              'ytd-video-masthead-ad-v3-renderer',
              'ytd-primetime-promo-renderer',
              '#player-ads',
              '#masthead-ad',
              '.video-ads',
              '.ytp-ad-module',
              '.ytp-ad-overlay-container',
              '.ytp-ad-image-overlay',
              '.ytp-ad-text-overlay',
              '.ytp-ad-player-overlay',
              '.ytp-ad-player-overlay-layout',
              '.ytp-ad-progress-list',
              'a[href^="https://www.googleadservices.com/"]'
            ].join(',') + '{display:none!important;height:0!important;min-height:0!important;visibility:hidden!important;}';
            var style = document.createElement('style');
            style.id = 'arch-yt-adblock-css';
            style.textContent = css;
            (document.head || document.documentElement).appendChild(style);
          }

          // 2. Strip ad payloads from YouTube player / feed JSON objects
          var AD_KEYS = ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams'];
          var AD_RENDERER_KEYS = ['adSlotRenderer', 'promotedSparklesWebRenderer', 'promotedSparklesTextSearchRenderer', 'promotedVideoRenderer'];

          function pruneAdObject(obj, depth) {
            if (!obj || typeof obj !== 'object' || depth > 8) return obj;
            if (Array.isArray(obj)) {
              for (var i = obj.length - 1; i >= 0; i--) {
                var item = obj[i];
                if (item && typeof item === 'object') {
                  var isAd = false;
                  for (var k = 0; k < AD_RENDERER_KEYS.length; k++) {
                    if (AD_RENDERER_KEYS[k] in item) { isAd = true; break; }
                  }
                  if (!isAd && item.richItemRenderer && item.richItemRenderer.content &&
                      ('adSlotRenderer' in item.richItemRenderer.content)) {
                    isAd = true;
                  }
                  // Shorts の広告は、次の動画一覧に印を付けた項目として混ざる。
                  var reel = item.command && item.command.reelWatchEndpoint;
                  if (reel && reel.adClientParams && reel.adClientParams.isAd) isAd = true;
                  if (isAd) {
                    obj.splice(i, 1);
                  } else {
                    pruneAdObject(item, depth + 1);
                  }
                }
              }
              return obj;
            }
            for (var a = 0; a < AD_KEYS.length; a++) {
              if (AD_KEYS[a] in obj) delete obj[AD_KEYS[a]];
            }
            var keys = Object.keys(obj);
            for (var j = 0; j < keys.length; j++) {
              var val = obj[keys[j]];
              if (val && typeof val === 'object') pruneAdObject(val, depth + 1);
            }
            return obj;
          }

          function containsAdMarker(text) {
            return text.indexOf('adPlacements') !== -1 ||
              text.indexOf('playerAds') !== -1 ||
              text.indexOf('adSlots') !== -1 ||
              text.indexOf('adSlotRenderer') !== -1 ||
              text.indexOf('adClientParams') !== -1 ||
              text.indexOf('promotedVideoRenderer') !== -1 ||
              text.indexOf('promotedSparklesWebRenderer') !== -1;
          }

          // Hook JSON.parse for YouTube player/browse payloads
          var origParse = JSON.parse;
          JSON.parse = function(text, reviver) {
            var res = origParse.call(this, text, reviver);
            try {
              if (res && typeof res === 'object' && typeof text === 'string' && containsAdMarker(text)) {
                pruneAdObject(res, 0);
              }
            } catch (e) {}
            return res;
          };

          // Hook fetch for /youtubei/v1/player, /next, /browse, /search, /reel/reel_watch_sequence
          if (typeof window.fetch === 'function') {
            var origFetch = window.fetch;
            window.fetch = function(input, init) {
              var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
              var isYtApi = reqUrl.indexOf('/youtubei/v1/player') !== -1 ||
                            reqUrl.indexOf('/youtubei/v1/next') !== -1 ||
                            reqUrl.indexOf('/youtubei/v1/browse') !== -1 ||
                            reqUrl.indexOf('/youtubei/v1/search') !== -1 ||
                            reqUrl.indexOf('/youtubei/v1/reel/reel_watch_sequence') !== -1;
              if (!isYtApi) return origFetch.apply(this, arguments);
              return origFetch.apply(this, arguments).then(function(resp) {
                try {
                  var ct = resp.headers && resp.headers.get('content-type') || '';
                  if (ct.indexOf('json') === -1) return resp;
                  return resp.clone().text().then(function(body) {
                    if (!containsAdMarker(body)) {
                      return resp;
                    }
                    var data = origParse(body);
                    pruneAdObject(data, 0);
                    var cleanHeaders = new Headers(resp.headers);
                    cleanHeaders.delete('content-length');
                    cleanHeaders.delete('content-encoding');
                    return new Response(JSON.stringify(data), {
                      status: resp.status,
                      statusText: resp.statusText,
                      headers: cleanHeaders
                    });
                  }).catch(function() { return resp; });
                } catch (e) {
                  return resp;
                }
              });
            };
          }

          // 3. Active player ad-skipper fallback (targeted observer + on-demand ad timer)
          var savedMuted = null;
          var savedPlaybackRate = null;
          var adTimer = null;
          var checkDebounce = null;
          var observedPlayer = null;
          var playerObserver = null;
          var rootObserver = null;

          function stopAdTimer() {
            if (adTimer !== null) {
              clearInterval(adTimer);
              adTimer = null;
            }
          }

          function handleActiveAd() {
            try {
              if (document.hidden) {
                stopAdTimer();
                return;
              }
              ensureStyle();
              var player = (observedPlayer && document.contains(observedPlayer))
                ? observedPlayer
                : document.querySelector('#movie_player, .html5-video-player');
              var video = player
                ? (player.querySelector('video.html5-main-video, video') || document.querySelector('video.html5-main-video, video'))
                : document.querySelector('video.html5-main-video, video');
              var isAd = !!(player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting')));
              if (isAd) {
                if (adTimer === null) {
                  adTimer = setInterval(handleActiveAd, 400);
                }
                if (video) {
                  if (savedMuted === null) savedMuted = video.muted;
                  if (savedPlaybackRate === null && video.playbackRate > 0 && video.playbackRate <= 4) {
                    savedPlaybackRate = video.playbackRate;
                  }
                  video.muted = true;
                  if (isFinite(video.duration) && video.duration > 0 && video.currentTime < video.duration - 0.1) {
                    video.currentTime = video.duration;
                  }
                  if (video.playbackRate < 8) {
                    try { video.playbackRate = 16; } catch (e) {}
                  }
                }
                var skipSelectors = [
                  '.ytp-skip-ad-button',
                  '.ytp-ad-skip-button',
                  '.ytp-ad-skip-button-modern',
                  'button.ytp-ad-skip-button-modern',
                  '.ytp-ad-skip-button-slot button'
                ];
                for (var s = 0; s < skipSelectors.length; s++) {
                  var btn = document.querySelector(skipSelectors[s]);
                  if (btn && btn.offsetParent !== null) {
                    btn.click();
                    break;
                  }
                }
              } else {
                stopAdTimer();
                if (savedMuted !== null) {
                  if (video) video.muted = savedMuted;
                  savedMuted = null;
                }
                if (video && video.playbackRate > 4) {
                  try { video.playbackRate = (savedPlaybackRate && savedPlaybackRate > 0) ? savedPlaybackRate : 1; } catch (e) {}
                }
                savedPlaybackRate = null;
              }
            } catch (e) {}
          }

          function scheduleAdCheck() {
            if (checkDebounce !== null) return;
            checkDebounce = setTimeout(function() {
              checkDebounce = null;
              attachPlayerObserver();
              handleActiveAd();
            }, 150);
          }

          function attachPlayerObserver() {
            if (observedPlayer && document.contains(observedPlayer)) return true;
            var player = document.querySelector('#movie_player, .html5-video-player');
            if (!player) return false;
            observedPlayer = player;
            if (playerObserver) {
              try { playerObserver.disconnect(); } catch (e) {}
            }
            playerObserver = new MutationObserver(scheduleAdCheck);
            playerObserver.observe(player, { attributes: true, attributeFilter: ['class'] });
            if (rootObserver) {
              try { rootObserver.disconnect(); } catch (e) {}
              rootObserver = null;
            }
            return true;
          }

          function watchForPlayer() {
            if (attachPlayerObserver() || rootObserver || !document.documentElement) return;
            var rootTimer = null;
            rootObserver = new MutationObserver(function() {
              if (rootTimer !== null) return;
              rootTimer = setTimeout(function() {
                rootTimer = null;
                if (attachPlayerObserver()) {
                  handleActiveAd();
                }
              }, 350);
            });
            rootObserver.observe(document.documentElement, { childList: true, subtree: true });
          }

          window.__archYtPruneOnce = function() {
            try {
              ensureStyle();
              if (window.ytInitialPlayerResponse) pruneAdObject(window.ytInitialPlayerResponse, 0);
              if (window.ytInitialData) pruneAdObject(window.ytInitialData, 0);
              watchForPlayer();
              handleActiveAd();
            } catch (e) {}
          };

          document.addEventListener('visibilitychange', function() {
            if (!document.hidden) scheduleAdCheck();
          });

          window.addEventListener('yt-navigate-finish', function() {
            observedPlayer = null;
            watchForPlayer();
            scheduleAdCheck();
          });

          window.__archYtPruneOnce();
        })();
    """.trimIndent()

    /** `addDocumentStartJavaScript` 用: YouTube ホストでのみ起動するラッパー。 */
    val youtubeDocumentStartScript: String = """
        (function() {
          var h = (location && location.hostname ? location.hostname : '').toLowerCase();
          if (h !== 'youtube.com' && !h.endsWith('.youtube.com') &&
              h !== 'youtu.be' && h !== 'youtube-nocookie.com' && !h.endsWith('.youtube-nocookie.com')) {
            return;
          }
          $youtubeAdBlockScript
        })();
    """.trimIndent()

    /** 広告ブロックが有効な時に、全ページの読み込み開始時へ登録するスクリプト。各部は自分でホストを確かめる。 */
    val documentStartScript: String = googleSearchAdHideScript + "\n" + youtubeDocumentStartScript
}
