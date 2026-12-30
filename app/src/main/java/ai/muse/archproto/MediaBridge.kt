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
          $MediaSelection
          $MediaResume
          $MediaReporting
          $MediaEvents
          $MediaPipPresentation
          $MediaControls
          observeMedia();
        })();
    """.trimIndent()
}
