package ai.muse.archproto

internal const val MediaSelection = """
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

          function pickMediaElement() {
            if (pipActive) return isElementConnected(pipTargetEl) ? pipTargetEl : null;
            if (activeEl && isElementConnected(activeEl) && !activeEl.paused && !activeEl.ended &&
                activeEl.readyState >= 1 && eligibleVideo(activeEl)) {
              return activeEl;
            }
            var els = collectMediaElements(false);
            if (!els.length) els = collectMediaElements(true);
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

          // 通知は音声だけでも継続する。PiPには実際に見えている再生中の動画だけを渡す。
          var pipCandidate = null;
          var userVideo = null;
          document.addEventListener('pointerdown', function(e) {
            if (!e.isTrusted) return;
            var els = collectMediaElements(false);
            if (!els.length && activeEl && activeEl.tagName === 'VIDEO') els = [activeEl];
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
"""
