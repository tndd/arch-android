package ai.muse.archproto

/**
 * Page Visibility API shim + HTML5 <video>/<audio> observer injected when
 * background media playback is enabled. Keeps sites like YouTube from pausing
 * when the Activity goes into the background and bridges playback state and
 * controls with [MediaPlaybackService] via `window.ArchMediaBridge`.
 */
internal object MediaBridge {

    const val JS_INTERFACE_NAME = "ArchMediaBridge"

    val script: String = """
        (function() {
          if (window.__archMediaBridgeInstalled) return;
          window.__archMediaBridgeInstalled = true;

          // 1. Page Visibility API shim so YouTube/music sites never auto-pause on background
          try {
            Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
            Object.defineProperty(document, 'webkitHidden', { configurable: true, get: function() { return false; } });
            Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
            Object.defineProperty(document, 'webkitVisibilityState', { configurable: true, get: function() { return 'visible'; } });
          } catch (e) {}

          var stopVis = function(ev) {
            try { ev.stopImmediatePropagation(); } catch (e) {}
          };
          document.addEventListener('visibilitychange', stopVis, true);
          document.addEventListener('webkitvisibilitychange', stopVis, true);
          window.addEventListener('pagehide', stopVis, true);

          // 2. Track active <video>/<audio> elements and report state to native service
          var activeEl = null;
          var lastSig = '';
          var pollTimer = null;
          var scanTimer = null;

          function stopPolling() {
            if (pollTimer !== null) {
              clearInterval(pollTimer);
              pollTimer = null;
            }
          }

          function ensurePolling() {
            if (pollTimer === null) {
              pollTimer = setInterval(function() {
                var el = pickMediaElement();
                if (!el || el.paused || el.ended) {
                  stopPolling();
                  reportState(false);
                  return;
                }
                reportState(false);
              }, 1500);
            }
          }

          function pickMediaElement() {
            if (activeEl && document.contains(activeEl) && !activeEl.paused && !activeEl.ended && activeEl.readyState >= 2) {
              return activeEl;
            }
            var els = document.querySelectorAll('video, audio');
            for (var i = 0; i < els.length; i++) {
              if (!els[i].paused && !els[i].ended && els[i].readyState >= 2) return els[i];
            }
            if (activeEl && document.contains(activeEl)) return activeEl;
            for (var j = 0; j < els.length; j++) {
              if (els[j].readyState >= 1 || els[j].currentSrc) return els[j];
            }
            return null;
          }

          function reportState(force) {
            if (!window.ArchMediaBridge || typeof window.ArchMediaBridge.onMediaState !== 'function') return;
            var el = pickMediaElement();
            if (!el) {
              stopPolling();
              if (lastSig !== 'none') {
                lastSig = 'none';
                window.ArchMediaBridge.onMediaState(false, false, '', '', 0, 0);
              }
              return;
            }
            activeEl = el;
            var playing = !el.paused && !el.ended;
            if (playing) ensurePolling(); else stopPolling();
            var hasMedia = !!(el.currentSrc || el.readyState >= 1);
            var title = '';
            var artist = '';
            try {
              if (navigator.mediaSession && navigator.mediaSession.metadata) {
                title = navigator.mediaSession.metadata.title || '';
                artist = navigator.mediaSession.metadata.artist || '';
              }
            } catch (e) {}
            if (!title) title = (document.title || '').replace(/\s*-\s*YouTube\s*$/i, '').trim() || location.hostname;
            if (!artist) artist = location.hostname.replace(/^www\./, '');
            var pos = isFinite(el.currentTime) ? Math.floor(el.currentTime) : 0;
            var dur = isFinite(el.duration) ? Math.floor(el.duration) : 0;
            var sig = [hasMedia, playing, title, artist, dur].join('|');
            if (force || sig !== lastSig) {
              lastSig = sig;
              window.ArchMediaBridge.onMediaState(hasMedia, playing, title, artist, pos, dur);
            }
          }

          function bindEl(el) {
            if (!el || el.__archMediaBound) return;
            el.__archMediaBound = true;
            ['play', 'playing', 'pause', 'ended', 'emptied', 'loadedmetadata'].forEach(function(evName) {
              el.addEventListener(evName, function() {
                if (evName === 'play' || evName === 'playing') {
                  activeEl = el;
                  ensurePolling();
                } else if (evName === 'pause' || evName === 'ended' || evName === 'emptied') {
                  stopPolling();
                }
                reportState(true);
              });
            });
            if (!el.paused && !el.ended) {
              activeEl = el;
              ensurePolling();
              reportState(true);
            }
          }

          function scanAll() {
            var els = document.querySelectorAll('video, audio');
            for (var i = 0; i < els.length; i++) bindEl(els[i]);
          }

          function scheduleScan() {
            if (scanTimer !== null) return;
            scanTimer = setTimeout(function() {
              scanTimer = null;
              scanAll();
            }, 400);
          }

          window.__archMediaControl = function(cmd) {
            try {
              var el = pickMediaElement();
              if (!el) return;
              if (cmd === 'play') {
                var p = el.play();
                if (p && typeof p.catch === 'function') p.catch(function(){});
              } else if (cmd === 'pause') {
                el.pause();
              } else if (cmd === 'toggle') {
                if (el.paused) {
                  var p2 = el.play();
                  if (p2 && typeof p2.catch === 'function') p2.catch(function(){});
                } else {
                  el.pause();
                }
              } else if (cmd === 'stop') {
                el.pause();
                stopPolling();
                lastSig = 'none';
                if (window.ArchMediaBridge) window.ArchMediaBridge.onMediaState(false, false, '', '', 0, 0);
                return;
              } else if (cmd.indexOf('seek:') === 0) {
                var delta = parseFloat(cmd.substring(5)) || 0;
                var next = (el.currentTime || 0) + delta;
                if (next < 0) next = 0;
                if (isFinite(el.duration) && next > el.duration) next = el.duration;
                el.currentTime = next;
              } else if (cmd.indexOf('seekTo:') === 0) {
                var pos = parseFloat(cmd.substring(7));
                if (isFinite(pos) && pos >= 0) el.currentTime = pos;
              }
              reportState(true);
            } catch (e) {}
          };

          scanAll();
          if (document.documentElement) {
            new MutationObserver(function(mutations) {
              for (var i = 0; i < mutations.length; i++) {
                if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                  scheduleScan();
                  break;
                }
              }
            }).observe(document.documentElement, { childList: true, subtree: true });
          }
        })();
    """.trimIndent()
}
