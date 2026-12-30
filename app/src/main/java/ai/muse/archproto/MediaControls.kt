package ai.muse.archproto

internal const val MediaControls = """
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

          window.__archMediaControl = function(cmd, expectedId) {
            try {
              var el = pickMediaElement();
              if (expectedId && (!el || mediaIds.get(el) !== expectedId)) {
                // 遅れて届いた終了操作で、次の動画や通知まで停止しない。
                var original = collectMediaElements(true).find(function(item) {
                  return mediaIds.get(item) === expectedId;
                });
                if (cmd === 'stop' && original) {
                  if (resumeTarget === original) cancelResume();
                  original.pause();
                }
                return;
              }
              if (!el) return;
              if (cmd === 'play') {
                safePlay(el);
              } else if (cmd === 'pause') {
                cancelResume();
                el.pause();
              } else if (cmd === 'toggle') {
                if (el.paused) {
                  safePlay(el);
                } else {
                  cancelResume();
                  el.pause();
                }
              } else if (cmd === 'stop') {
                cancelResume();
                el.pause();
                stopPolling();
                clearReport();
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
"""
