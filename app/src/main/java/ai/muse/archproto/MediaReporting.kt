package ai.muse.archproto

internal const val MediaReporting = """
          function stopPolling() {
            if (pollTimer !== null) {
              clearInterval(pollTimer);
              pollTimer = null;
            }
          }

          function ensurePolling() {
            if (pollTimer === null) {
              // SPA の URL だけが変わる場合など、イベントのない更新も再生中だけ補う。
              pollTimer = setInterval(function() { reportState(false); }, 1500);
            }
          }

          function extractArtworkUrl() {
            try {
              if (navigator.mediaSession && navigator.mediaSession.metadata &&
                  navigator.mediaSession.metadata.artwork && navigator.mediaSession.metadata.artwork.length > 0) {
                var arts = navigator.mediaSession.metadata.artwork;
                var best = arts[arts.length - 1];
                var bestArea = 0;
                for (var i = 0; i < arts.length; i++) {
                  var a = arts[i];
                  if (!a || !a.src) continue;
                  var sz = (a.sizes || '').split('x');
                  var area = (parseInt(sz[0], 10) || 0) * (parseInt(sz[1], 10) || 0);
                  if (area >= bestArea) { bestArea = area; best = a; }
                }
                if (best && best.src) return best.src;
              }
            } catch (e) {}
            try {
              if (/youtube\.com$/i.test(location.hostname)) {
                var m = /[?&]v=([a-zA-Z0-9_-]{6,})/.exec(location.search || '');
                if (m && m[1]) return 'https://i.ytimg.com/vi/' + m[1] + '/hqdefault.jpg';
              }
            } catch (e) {}
            return '';
          }

          function sendMediaState(hasMedia, playing, title, artist, artwork, pos, dur, vw, vh, id) {
            var b = window.ArchMediaBridge;
            if (!b) return;
            if (typeof b.onMediaStateAuth === 'function') {
              b.onMediaStateAuth(__archBridgeToken, hasMedia, playing, title, artist, artwork, pos, dur, vw, vh, id);
            } else if (typeof b.onMediaState === 'function') {
              b.onMediaState(hasMedia, playing, title, artist, artwork, pos, dur, vw, vh, id);
            }
          }

          // CSS 座標を表示中の領域に対する比率で渡し、ページ拡大時も端末の px と混同しない。
          function reportVideoBounds(el) {
            var b = window.ArchMediaBridge;
            if (!isTopFrame || pipActive || !el || !b) return;
            var r = el.getBoundingClientRect();
            var v = window.visualViewport;
            var x = v ? v.offsetLeft : 0, y = v ? v.offsetTop : 0;
            var w = v ? v.width : innerWidth, h = v ? v.height : innerHeight;
            if (w <= 0 || h <= 0) return;
            var l = (r.left-x)/w, t = (r.top-y)/h, ri = (r.right-x)/w, bo = (r.bottom-y)/h;
            if (typeof b.onVideoBoundsAuth === 'function') {
              b.onVideoBoundsAuth(__archBridgeToken, l, t, ri, bo);
            } else if (typeof b.onVideoBounds === 'function') {
              b.onVideoBounds(l, t, ri, bo);
            }
          }

          var visibilityFrame = null;
          function checkVideo() {
            if (!activeEl || activeEl.paused || visibilityFrame !== null) return;
            visibilityFrame = requestAnimationFrame(function() {
              visibilityFrame = null;
              reportState(false);
            });
          }
          document.addEventListener('scroll', checkVideo, true);
          document.addEventListener('fullscreenchange', checkVideo);
          window.addEventListener('resize', checkVideo);

          // 同じタブでもフレーム・ページ・動画の異なる通知を区別する。
          var frameId = (isTopFrame ? 'top:' : 'child:') + Math.random().toString(36).slice(2);
          var mediaIds = new WeakMap();
          var nextId = 0;
          function mediaId(el) {
            if (!mediaIds.has(el)) mediaIds.set(el, frameId + ':' + (++nextId));
            return mediaIds.get(el);
          }

          function clearReport() {
            if (!hadMediaInFrame) return;
            hadMediaInFrame = false;
            lastSig = 'none';
            sendMediaState(false, false, '', '', '', 0, 0, 0, 0, lastMediaId);
          }
          var lastMediaId = '';

          function reportState(force) {
            var b = window.ArchMediaBridge;
            if (!b || (typeof b.onMediaStateAuth !== 'function' && typeof b.onMediaState !== 'function')) return;
            var el = pickMediaElement();
            if (!el) {
              stopPolling();
              cancelResume();
              activeEl = null;
              pipCandidate = null;
              clearReport();
              return;
            }
            if (resumeTarget && resumeTarget !== el) cancelResume();
            var playing = !el.paused && !el.ended;
            var cand = eligibleVideo(el) ? el : null;
            // 広告などのサブフレームにある非表示・未再生メディアがメインフレームの PiP 状態を上書きしないようにする。
            if (!isTopFrame && !hadMediaInFrame && (!playing || (el.tagName === 'VIDEO' && !cand))) {
              return;
            }
            activeEl = el;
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
            var artwork = extractArtworkUrl();
            var pos = isFinite(el.currentTime) ? Math.floor(el.currentTime) : 0;
            var dur = isFinite(el.duration) ? Math.floor(el.duration) : 0;
            pipCandidate = cand;
            var vw = pipCandidate ? Math.floor(el.videoWidth) : 0;
            var vh = pipCandidate ? Math.floor(el.videoHeight) : 0;
            lastMediaId = mediaId(el);
            var sig = [lastMediaId, hasMedia, playing, title, artist, artwork, dur, vw, vh].join('|');
            hadMediaInFrame = true;
            if (force || sig !== lastSig) {
              lastSig = sig;
              sendMediaState(hasMedia, playing, title, artist, artwork, pos, dur, vw, vh, lastMediaId);
            }
            reportVideoBounds(pipCandidate);
          }
"""
