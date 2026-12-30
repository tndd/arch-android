package ai.muse.archproto

internal const val MediaEvents = """
          function bindEl(el) {
            if (!el || el.__archMediaBound) return;
            el.__archMediaBound = true;
            ['play', 'playing', 'pause', 'ended', 'emptied', 'loadedmetadata', 'loadeddata', 'canplay', 'resize', 'volumechange'].forEach(function(evName) {
              el.addEventListener(evName, function() {
                if (evName === 'emptied') {
                  if (userVideo === el) userVideo = null;
                  if (el === pipTargetEl) window.__archSetPipMode(false);
                  if (el === resumeTarget) cancelResume();
                  if (el === activeEl) clearReport();
                  mediaIds.delete(el);
                }
                if (pipActive && el !== pipTargetEl) return;
                if (evName === 'play' || evName === 'playing') {
                  activeEl = el;
                } else if (evName === 'pause' && scheduleResume(el)) {
                  return;
                } else if (evName === 'ended' || evName === 'emptied') {
                  if (resumeTarget === el) cancelResume();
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
            scanTimer = requestAnimationFrame(function() {
              scanTimer = null;
              scanAll();
              reportState(false);
            });
          }

          window.__archForceReportMedia = function() {
            scanAll();
            reportState(true);
          };

          function observeMedia() {
            ['yt-navigate-finish', 'yt-page-data-updated', 'popstate'].forEach(function(name) {
              window.addEventListener(name, scheduleScan);
            });
            scanAll();
            new MutationObserver(function(mutations) {
              if (pipTargetEl && !isElementConnected(pipTargetEl)) {
                window.__archSetPipMode(false);
              }
              for (var i = 0; i < mutations.length; i++) {
                var change = mutations[i];
                if (change.type === 'attributes') {
                  if (activeEl && change.target.contains(activeEl)) checkVideo();
                  continue;
                }
                if (activeEl && !isElementConnected(activeEl)) scheduleScan();
                for (var j = 0; j < change.addedNodes.length; j++) {
                  var node = change.addedNodes[j];
                  if (node.nodeType === 1 && (node.matches('video,audio') || node.querySelector('video,audio') || node.shadowRoot)) {
                    scheduleScan();
                    return;
                  }
                }
              }
            }).observe(document, { childList:true, subtree:true, attributes:true,
                attributeFilter:['style','class','hidden','disablepictureinpicture'] });
          }
"""
