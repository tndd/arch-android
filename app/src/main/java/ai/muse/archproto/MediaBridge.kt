package ai.muse.archproto

import kotlin.math.roundToInt

/**
 * Pure-Kotlin aspect ratio clamping for Android Picture-in-Picture params
 * (Android requires aspect ratios strictly within [1/2.39 .. 2.39/1]).
 */
internal object MediaPipAspectRatio {
    private const val MIN_RATIO = 0.45f
    private const val MAX_RATIO = 2.35f

    fun clampRationalPair(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 16 to 9
        val ratio = (width.toFloat() / height.toFloat()).coerceIn(MIN_RATIO, MAX_RATIO)
        val num = (ratio * 100f).roundToInt().coerceAtLeast(1)
        return num to 100
    }
}

/**
 * Page Visibility API shim + HTML5 <video>/<audio> observer + PiP video
 * isolation bridge injected when background media playback is enabled (#39).
 * Keeps sites like YouTube from pausing when the Activity moves to the
 * background and bridges playback state, artwork, video dimensions, and
 * transport controls with [MediaPlaybackService] via `window.ArchMediaBridge`.
 */
internal object MediaBridge {

    const val JS_INTERFACE_NAME = "ArchMediaBridge"

    val script: String = """
        (function() {
          if (window.__archMediaBridgeInstalled) {
            if (typeof window.__archForceReportMedia === 'function') window.__archForceReportMedia();
            return;
          }
          window.__archMediaBridgeInstalled = true;

          // 1. Page Visibility API shim (both Document.prototype & document) so
          //    YouTube / music sites never auto-pause when backgrounded.
          function installVisibilityShim(target) {
            if (!target) return;
            try { Object.defineProperty(target, 'hidden', { configurable: true, get: function() { return false; } }); } catch (e) {}
            try { Object.defineProperty(target, 'webkitHidden', { configurable: true, get: function() { return false; } }); } catch (e) {}
            try { Object.defineProperty(target, 'visibilityState', { configurable: true, get: function() { return 'visible'; } }); } catch (e) {}
            try { Object.defineProperty(target, 'webkitVisibilityState', { configurable: true, get: function() { return 'visible'; } }); } catch (e) {}
            try { target.hasFocus = function() { return true; }; } catch (e) {}
          }
          if (typeof Document !== 'undefined' && Document.prototype) {
            installVisibilityShim(Document.prototype);
          }
          installVisibilityShim(document);

          var stopVis = function(ev) {
            try { ev.stopImmediatePropagation(); } catch (e) {}
          };
          document.addEventListener('visibilitychange', stopVis, true);
          document.addEventListener('webkitvisibilitychange', stopVis, true);
          document.addEventListener('freeze', stopVis, true);
          window.addEventListener('visibilitychange', stopVis, true);
          window.addEventListener('pagehide', stopVis, true);
          window.addEventListener('blur', stopVis, true);

          var isTopFrame = (function() {
            try { return window === window.top; } catch (e) { return false; }
          })();
          var hadMediaInFrame = false;

          // 2. Track active <video>/<audio> elements, artwork, dimensions & controls
          var activeEl = null;
          var lastSig = '';
          var pollTimer = null;
          var scanTimer = null;
          var userRequestedPauseUntil = 0;
          var bgResumeGuardUntil = 0;
          var bgAutoResumeCount = 0;
          var lastPlayingAt = 0;
          var pipActive = false;
          var pipTargetEl = null;
          var pipAncestors = [];
          var pipHiddenSiblings = [];

          function collectMediaElements(includeShadow) {
            var out = [];
            var direct = document.querySelectorAll('video, audio');
            for (var d = 0; d < direct.length; d++) out.push(direct[d]);
            if (!includeShadow) return out;
            function walkShadow(root) {
              if (!root || !root.querySelectorAll) return;
              var all = root.querySelectorAll('*');
              for (var j = 0; j < all.length; j++) {
                var sr = all[j].shadowRoot;
                if (sr) {
                  var found = sr.querySelectorAll('video, audio');
                  for (var k = 0; k < found.length; k++) out.push(found[k]);
                  walkShadow(sr);
                }
              }
            }
            walkShadow(document);
            return out;
          }

          function isElementConnected(el) {
            if (!el) return false;
            if (typeof el.isConnected === 'boolean') return el.isConnected;
            return document.contains(el);
          }

          function visibleVideoArea(el) {
            var r = el.getBoundingClientRect();
            var w = Math.min(innerWidth, r.right) - Math.max(0, r.left);
            var h = Math.min(innerHeight, r.bottom) - Math.max(0, r.top);
            return (w > 0 && h > 0) ? (w * h) : 0;
          }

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
            if (activeEl && isElementConnected(activeEl) && !activeEl.paused && !activeEl.ended &&
                activeEl.readyState >= 1 && eligibleVideo(activeEl)) {
              return activeEl;
            }
            var els = collectMediaElements(false);
            var bestVideo = null;
            var bestArea = -1;
            for (var i = 0; i < els.length; i++) {
              var cand = els[i];
              if (!cand.paused && !cand.ended && cand.readyState >= 1 && eligibleVideo(cand)) {
                var area = visibleVideoArea(cand);
                if (area > bestArea) {
                  bestArea = area;
                  bestVideo = cand;
                }
              }
            }
            if (bestVideo) return bestVideo;
            if (els.length === 0) {
              els = collectMediaElements(true);
              for (var s = 0; s < els.length; s++) {
                var sCand = els[s];
                if (!sCand.paused && !sCand.ended && sCand.readyState >= 1 && eligibleVideo(sCand)) {
                  var sArea = visibleVideoArea(sCand);
                  if (sArea > bestArea) {
                    bestArea = sArea;
                    bestVideo = sCand;
                  }
                }
              }
              if (bestVideo) return bestVideo;
            }
            if (activeEl && isElementConnected(activeEl) && !activeEl.paused && !activeEl.ended && activeEl.readyState >= 1) {
              return activeEl;
            }
            for (var k = 0; k < els.length; k++) {
              if (!els[k].paused && !els[k].ended && els[k].readyState >= 1) return els[k];
            }
            if (activeEl && isElementConnected(activeEl) && (activeEl.currentSrc || activeEl.readyState >= 1)) {
              return activeEl;
            }
            for (var j = 0; j < els.length; j++) {
              if (els[j].readyState >= 1 || els[j].currentSrc) return els[j];
            }
            return null;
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

          // 通知は音声だけでも継続する。PiPには実際に見えている再生中の動画だけを渡す。
          var pipCandidate = null;
          var userVideo = null;
          document.addEventListener('pointerdown', function(e) {
            if (!e.isTrusted) return;
            var els = collectMediaElements(true);
            for (var i = 0; i < els.length; i++) {
              if (els[i].tagName !== 'VIDEO') continue;
              var r = els[i].getBoundingClientRect();
              if (r.left <= e.clientX && e.clientX <= r.right && r.top <= e.clientY && e.clientY <= r.bottom) {
                userVideo = els[i];
                reportState(false);
                break;
              }
            }
          }, true);

          function eligibleVideo(el) {
            // 一時停止中も PiP の縦横比を維持する。再生可否は playing で別に判定する。
            if (pipActive && el && el === pipTargetEl && el.videoWidth && el.videoHeight) return true;
            if (!el || el.tagName !== 'VIDEO' || el.paused || el.ended || el.readyState < 2 ||
                !el.videoWidth || !el.videoHeight) return false;
            var r = el.getBoundingClientRect();
            var w = Math.min(innerWidth, r.right) - Math.max(0, r.left);
            var h = Math.min(innerHeight, r.bottom) - Math.max(0, r.top);
            if (w < 48 || h < 48 || w*h < Math.min(r.width*r.height, innerWidth*innerHeight)*0.5) return false;
            // Shorts のメイン動画は消音で始まり、ブラウザ標準の PiP も無効化される。
            // Arch の小窓は Activity を縮小するため、視聴ページ中央の大きな動画だけ許可する。
            // 同一ページ内の遷移でも一覧に戻れば通常の制限を適用する。
            var mainShort = isTopFrame && /^(?:(?:m|www)\.)?youtube\.com$/i.test(location.hostname) &&
                /^\/shorts(?:\/|$)/.test(location.pathname) &&
                h >= innerHeight * 0.5 && w >= Math.min(innerWidth, innerHeight) * 0.25 &&
                r.left <= innerWidth / 2 && r.right >= innerWidth / 2 &&
                r.top <= innerHeight / 2 && r.bottom >= innerHeight / 2;
            if (!mainShort) {
              if (el.disablePictureInPicture) return false;
              if ((el.muted || el.volume === 0) && userVideo !== el &&
                  !(document.fullscreenElement && document.fullscreenElement.contains(el))) return false;
            }
            for (var node = el; node; node = node.parentElement) {
              var style = getComputedStyle(node);
              if (style.visibility !== 'visible' || Number(style.opacity) === 0) return false;
            }
            return true;
          }

          // CSS 座標を表示中の領域に対する比率で渡し、ページ拡大時も端末の px と混同しない。
          function reportVideoBounds(el) {
            if (!isTopFrame || pipActive || !el || !window.ArchMediaBridge.onVideoBounds) return;
            var r = el.getBoundingClientRect();
            var v = window.visualViewport;
            var x = v ? v.offsetLeft : 0, y = v ? v.offsetTop : 0;
            var w = v ? v.width : innerWidth, h = v ? v.height : innerHeight;
            if (w <= 0 || h <= 0) return;
            window.ArchMediaBridge.onVideoBounds((r.left-x)/w, (r.top-y)/h, (r.right-x)/w, (r.bottom-y)/h);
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

          function reportState(force) {
            if (!window.ArchMediaBridge || typeof window.ArchMediaBridge.onMediaState !== 'function') return;
            var el = pickMediaElement();
            if (!el) {
              stopPolling();
              pipCandidate = null;
              if (!hadMediaInFrame) return;
              hadMediaInFrame = false;
              if (force || lastSig !== 'none') {
                lastSig = 'none';
                window.ArchMediaBridge.onMediaState(false, false, '', '', '', 0, 0, 0, 0);
              }
              return;
            }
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
            var sig = [hasMedia, playing, title, artist, artwork, dur, vw, vh].join('|');
            hadMediaInFrame = true;
            if (force || sig !== lastSig) {
              lastSig = sig;
              window.ArchMediaBridge.onMediaState(hasMedia, playing, title, artist, artwork, pos, dur, vw, vh);
            }
            reportVideoBounds(pipCandidate);
          }

          function safePlay(el) {
            if (!el) return;
            try {
              var p = el.play();
              if (p && typeof p.catch === 'function') p.catch(function() {});
            } catch (e) {}
          }

          function bindEl(el) {
            if (!el || el.__archMediaBound) return;
            el.__archMediaBound = true;
            ['play', 'playing', 'pause', 'ended', 'emptied', 'loadedmetadata', 'loadeddata', 'canplay', 'resize', 'volumechange'].forEach(function(evName) {
              el.addEventListener(evName, function() {
                if (evName === 'emptied' && userVideo === el) userVideo = null;
                if (evName === 'play' || evName === 'playing') {
                  activeEl = el;
                  lastPlayingAt = Date.now();
                  bgAutoResumeCount = 0;
                  ensurePolling();
                } else if (evName === 'pause') {
                  var now = Date.now();
                  // If YouTube / WebView auto-paused during app backgrounding or PiP resize
                  // (and not by user control), nudge play so audio/video keeps playing.
                  var inGuard = (now < bgResumeGuardUntil || pipActive);
                  if (bgAutoResumeCount < 3 && inGuard && now > userRequestedPauseUntil && !el.ended) {
                    bgAutoResumeCount++;
                    var delay = bgAutoResumeCount === 1 ? 140 : (bgAutoResumeCount === 2 ? 380 : 750);
                    setTimeout(function() {
                      if (el.paused && !el.ended && Date.now() > userRequestedPauseUntil) {
                        safePlay(el);
                      }
                    }, delay);
                    return;
                  }
                  stopPolling();
                } else if (evName === 'ended' || evName === 'emptied') {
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
            var els = collectMediaElements(true);
            for (var i = 0; i < els.length; i++) bindEl(els[i]);
          }

          function scheduleScan() {
            if (scanTimer !== null) return;
            scanTimer = setTimeout(function() {
              scanTimer = null;
              scanAll();
            }, 350);
          }

          function clickFirstVisible(selectors) {
            for (var i = 0; i < selectors.length; i++) {
              var btn = document.querySelector(selectors[i]);
              if (btn && !btn.disabled && btn.getAttribute('aria-disabled') !== 'true') {
                btn.click();
                return true;
              }
            }
            return false;
          }

          window.__archForceReportMedia = function() {
            scanAll();
            reportState(true);
          };

          window.__archSetAppBackgrounded = function(bg) {
            if (bg) {
              bgAutoResumeCount = 0;
              bgResumeGuardUntil = Date.now() + 3000;
              var el = pickMediaElement();
              if (el && el.paused && !el.ended && (Date.now() - lastPlayingAt) < 1500 && Date.now() > userRequestedPauseUntil) {
                setTimeout(function() {
                  if (el.paused && !el.ended && Date.now() > userRequestedPauseUntil) safePlay(el);
                }, 150);
              }
            } else {
              bgResumeGuardUntil = 0;
            }
          };

          window.__archPreparePipEnter = function() {
            bgAutoResumeCount = 0;
            bgResumeGuardUntil = Date.now() + 3000;
            var el = pickMediaElement();
            if (el && eligibleVideo(el)) pipCandidate = el;
          };

          window.__archSetPipMode = function(enabled) {
            try {
              if (enabled) {
                var el = (pipCandidate && isElementConnected(pipCandidate)) ? pipCandidate : null;
                if (!el) {
                  var fallback = pickMediaElement();
                  if (fallback && fallback.tagName === 'VIDEO' && fallback.videoWidth && fallback.videoHeight) {
                    el = fallback;
                    pipCandidate = fallback;
                  }
                }
                if (!el) return;
                if (pipActive) return;
                var wasPlaying = (!el.paused && !el.ended) || (Date.now() - lastPlayingAt) < 1500;
                pipActive = true;
                pipTargetEl = el;
                pipAncestors = [];
                pipHiddenSiblings = [];
                var style = document.getElementById('arch-pip-style');
                if (!style) {
                  style = document.createElement('style');
                  style.id = 'arch-pip-style';
                  style.textContent =
                    'html.arch-pip-active, html.arch-pip-active body { overflow:hidden!important; background:#000!important; margin:0!important; padding:0!important; width:100vw!important; height:100vh!important; }' +
                    'html.arch-pip-active .arch-pip-ancestor { position:static!important; transform:none!important; filter:none!important; perspective:none!important; contain:none!important; overflow:visible!important; margin:0!important; padding:0!important; max-width:none!important; max-height:none!important; }' +
                    'html.arch-pip-active .arch-pip-hidden { display:none!important; visibility:hidden!important; }' +
                    'html.arch-pip-active video.arch-pip-video { position:fixed!important; top:0!important; left:0!important; right:0!important; bottom:0!important; width:100vw!important; height:100vh!important; min-width:100vw!important; min-height:100vh!important; max-width:100vw!important; max-height:100vh!important; object-fit:contain!important; object-position:center center!important; background:#000!important; margin:0!important; padding:0!important; transform:none!important; z-index:2147483647!important; }';
                  (document.head || document.documentElement).appendChild(style);
                }
                document.documentElement.classList.add('arch-pip-active');
                var node = el;
                while (node && node.parentElement && node !== document.body) {
                  var parent = node.parentElement;
                  var siblings = parent.children;
                  for (var i = 0; i < siblings.length; i++) {
                    var sib = siblings[i];
                    if (sib !== node && sib.tagName !== 'STYLE' && sib.tagName !== 'SCRIPT') {
                      sib.classList.add('arch-pip-hidden');
                      pipHiddenSiblings.push(sib);
                    }
                  }
                  if (parent !== document.body && parent !== document.documentElement) {
                    parent.classList.add('arch-pip-ancestor');
                    pipAncestors.push(parent);
                  }
                  node = parent;
                }
                el.classList.add('arch-pip-video');
                if (wasPlaying) {
                  [180, 520].forEach(function(ms) {
                    setTimeout(function() {
                      if (pipActive && el.paused && !el.ended && Date.now() > userRequestedPauseUntil) {
                        safePlay(el);
                      }
                    }, ms);
                  });
                }
              } else {
                if (!pipActive) return;
                pipActive = false;
                document.documentElement.classList.remove('arch-pip-active');
                for (var a = 0; a < pipAncestors.length; a++) {
                  pipAncestors[a].classList.remove('arch-pip-ancestor');
                }
                pipAncestors = [];
                for (var h = 0; h < pipHiddenSiblings.length; h++) {
                  pipHiddenSiblings[h].classList.remove('arch-pip-hidden');
                }
                pipHiddenSiblings = [];
                if (pipTargetEl) {
                  pipTargetEl.classList.remove('arch-pip-video');
                  pipTargetEl = null;
                }
                var existing = document.getElementById('arch-pip-style');
                if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                // Shorts は復帰時に古い PiP の高さで動画を中央寄せする場合がある。
                // 元のスタイルがレイアウトに反映された次のフレームで再計算を促す。
                requestAnimationFrame(function() {
                  requestAnimationFrame(function() {
                    if (!pipActive) window.dispatchEvent(new Event('resize'));
                  });
                });
                // 復帰直後の過渡レイアウトで動画寸法が落ちた場合でも、配置安定後に速やかに再報告する。
                [250, 750].forEach(function(ms) {
                  setTimeout(function() {
                    if (!pipActive) reportState(false);
                  }, ms);
                });
              }
            } catch (e) {}
          };

          window.__archMediaControl = function(cmd) {
            try {
              var el = pickMediaElement();
              if (!el) return;
              if (cmd === 'play') {
                userRequestedPauseUntil = 0;
                safePlay(el);
              } else if (cmd === 'pause') {
                userRequestedPauseUntil = Date.now() + 3000;
                el.pause();
              } else if (cmd === 'toggle') {
                if (el.paused) {
                  userRequestedPauseUntil = 0;
                  safePlay(el);
                } else {
                  userRequestedPauseUntil = Date.now() + 3000;
                  el.pause();
                }
              } else if (cmd === 'stop') {
                userRequestedPauseUntil = Date.now() + 5000;
                el.pause();
                stopPolling();
                hadMediaInFrame = false;
                lastSig = 'none';
                if (window.ArchMediaBridge) window.ArchMediaBridge.onMediaState(false, false, '', '', '', 0, 0, 0, 0);
                return;
              } else if (cmd === 'next') {
                var clickedNext = clickFirstVisible([
                  '.ytp-next-button',
                  'button[aria-label*="Next"]',
                  'button[aria-label*="次の動画"]',
                  'button[aria-label*="次へ"]'
                ]);
                if (!clickedNext) {
                  var nextPos = (el.currentTime || 0) + 10;
                  if (isFinite(el.duration) && nextPos > el.duration) nextPos = el.duration;
                  el.currentTime = nextPos;
                }
              } else if (cmd === 'prev') {
                if ((el.currentTime || 0) > 5) {
                  el.currentTime = 0;
                } else {
                  var clickedPrev = clickFirstVisible([
                    '.ytp-prev-button',
                    'button[aria-label*="Previous"]',
                    'button[aria-label*="前の動画"]',
                    'button[aria-label*="前へ"]'
                  ]);
                  if (!clickedPrev) {
                    var prevPos = Math.max(0, (el.currentTime || 0) - 10);
                    el.currentTime = prevPos;
                  }
                }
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

          window.addEventListener('yt-navigate-finish', function() {
            setTimeout(function() { scanAll(); reportState(true); }, 350);
          });
          window.addEventListener('yt-page-data-updated', function() {
            setTimeout(function() { scanAll(); reportState(true); }, 350);
          });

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
