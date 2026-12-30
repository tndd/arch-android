package ai.muse.archproto

internal const val MediaPipPresentation = """
          var pipActive = false;
          var pipTargetEl = null;
          var pipAncestors = [];
          var pipHiddenSiblings = [];
          window.__archPreparePipEnter = function() {
            var el = pickMediaElement();
            pipCandidate = eligibleVideo(el) ? el : null;
            if (pipCandidate) guardPlayback(el);
          };

          window.__archSetPipMode = function(enabled, expectedId, restoreToken) {
            try {
              if (enabled) {
                if (pipActive) return;
                var el = pipCandidate;
                if (!el || !isElementConnected(el) || !eligibleVideo(el) ||
                    (expectedId && mediaId(el) !== expectedId)) {
                  cancelResume();
                  reportState(true);
                  return;
                }
                guardPlayback(el);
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
              } else {
                if (!pipActive) { cancelResume(); return 'done'; }
                cancelResume();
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
                var notifyToken = Number(restoreToken) || 0;
                // Shorts は復帰時に古い PiP の高さで動画を中央寄せする場合がある。
                // 元のスタイルがレイアウトに反映された次のフレームで再計算を促す。
                requestAnimationFrame(function() {
                  requestAnimationFrame(function() {
                    if (!pipActive) window.dispatchEvent(new Event('resize'));
                    if (notifyToken && window.ArchMediaBridge) {
                      if (typeof window.ArchMediaBridge.onPipLayoutRestoredAuth === 'function') {
                        window.ArchMediaBridge.onPipLayoutRestoredAuth(__archBridgeToken, notifyToken);
                      } else if (typeof window.ArchMediaBridge.onPipLayoutRestored === 'function') {
                        window.ArchMediaBridge.onPipLayoutRestored(notifyToken);
                      }
                    }
                  });
                });
                reportState(false);
                return notifyToken ? 'pending' : 'done';
              }
            } catch (e) {}
          };
"""
