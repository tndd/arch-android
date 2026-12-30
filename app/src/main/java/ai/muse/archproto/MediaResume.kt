package ai.muse.archproto

internal const val MediaResume = """
          function safePlay(el) {
            if (!el) return;
            try {
              var p = el.play();
              if (p && typeof p.catch === 'function') p.catch(function() {});
            } catch (e) {}
          }

          // 同じ離脱中は play / playing を受け取っても再試行回数を戻さない。
          var resumeTarget = null;
          var resumeTimer = null;
          var resumeUntil = 0;
          var resumeAttempts = 0;
          // 再生と停止を繰り返すページでの負荷を抑えるため、最大3回まで間隔を延ばす。
          var retryDelays = [140, 380, 750];

          function cancelResume() {
            clearTimeout(resumeTimer);
            resumeTimer = null;
            resumeTarget = null;
            resumeUntil = 0;
          }

          function guardPlayback(el) {
            if (!el || el.paused || el.ended || !isElementConnected(el)) return;
            if (resumeTarget === el && (pipActive || Date.now() < resumeUntil)) return;
            cancelResume();
            resumeTarget = el;
            resumeAttempts = 0;
            // 通常の離脱は画面切替直後のみ、PiP は解除まで保護する。
            resumeUntil = Date.now() + 3000;
          }

          function canResume(el) {
            return el === resumeTarget && el === activeEl && isElementConnected(el) &&
              el.paused && !el.ended && (pipActive ? el === pipTargetEl : Date.now() < resumeUntil);
          }

          function scheduleResume(el) {
            if (!canResume(el) || resumeAttempts >= retryDelays.length) return false;
            if (resumeTimer !== null) return true;
            resumeTimer = setTimeout(function() {
              resumeTimer = null;
              if (!canResume(el)) return;
              resumeAttempts++;
              safePlay(el);
            }, retryDelays[resumeAttempts]);
            return true;
          }

          window.__archSetAppBackgrounded = function(bg) {
            if (bg) guardPlayback(pickMediaElement());
            else cancelResume();
          };
"""
