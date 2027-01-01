package ai.muse.archproto

/**
 * ページが横方向の指の動きを使っているかを、ページ側で記録して問い合わせる。
 * 指が触れた時点で、その場所が横にスクロールできるか（`touch-action` で横を自分で扱う場合を含む）を調べ、
 * 移動中は `touchmove` を `preventDefault` したかを見る。
 */
internal object PageSwipeClaim {
    /** 画面の左右端からこの幅で始めたスワイプは、ページに聞かずアプリが使う。 */
    const val EDGE_ZONE_DP = 40

    /** ページが `preventDefault` し始めるまで待つ距離。 */
    const val ASK_DISTANCE_DP = 24

    /** この時間ページから応答がなければ、アプリが使う。 */
    const val ANSWER_TIMEOUT_MS = 250L

    /** 返事が保留の時に聞き直すまでの間隔。 */
    const val RETRY_MS = 16L

    /**
     * 読み込み開始時に注入する。`window.__archSwipeClaim(direction, maxAge, released)` は、指が右（1）か
     * 左（-1）へ動くのをページが使うなら true。直近 maxAge ミリ秒に触れた記録がない時は、指が iframe などの
     * 中にあって調べられないので true。指が速いと、ページが `preventDefault` する前に聞くことになるため、
     * `touchmove` が数回届くか指が離れるまでは null（保留）を返す。
     */
    val SCRIPT: String = """
        (function() {
          if (window !== window.top || window.__archSwipeClaim) return;
          var touchedAt = -1, usesLeft = false, usesRight = false, moves = [];
          function inspect(path) {
            usesLeft = false; usesRight = false;
            var viewport = window.visualViewport;
            if (viewport && viewport.scale > 1.01) {
              usesRight = viewport.offsetLeft > 1;
              usesLeft = viewport.offsetLeft + viewport.width < window.innerWidth - 1;
            }
            var root = document.scrollingElement;
            for (var i = 0; i < path.length; i++) {
              var el = path[i];
              if (!el || el.nodeType !== 1) continue;
              if (el.matches('iframe,frame,object,embed,canvas,input[type=range]')) {
                usesLeft = usesRight = true;
                return;
              }
              var style = getComputedStyle(el);
              var action = style.touchAction;
              if (!(action === 'auto' || action === 'manipulation' || /pan-(x|left|right)/.test(action))) {
                usesLeft = usesRight = true;
                return;
              }
              var isRoot = el === root || el === document.body;
              var view = isRoot ? root : el;
              var scrolls = isRoot ? !/hidden|clip/.test(style.overflowX) : /auto|scroll/.test(style.overflowX);
              if (view && scrolls && view.scrollWidth > view.clientWidth + 1) {
                if (view.scrollLeft > 1) usesRight = true;
                if (view.scrollLeft < view.scrollWidth - view.clientWidth - 1) usesLeft = true;
              }
            }
          }
          window.addEventListener('touchstart', function(event) {
            touchedAt = performance.now();
            moves = [];
            try { inspect(event.composedPath()); } catch (e) { usesLeft = usesRight = false; }
          }, { capture: true, passive: true });
          window.addEventListener('touchmove', function(event) {
            if (moves.length < 60) moves.push(event);
          }, { capture: true, passive: true });
          window.__archSwipeClaim = function(direction, maxAge, released) {
            if (touchedAt < 0 || performance.now() - touchedAt > maxAge) return true;
            if (moves.some(function(event) { return event.defaultPrevented; })) return true;
            if (direction > 0 ? usesRight : usesLeft) return true;
            return released || moves.length >= 3 ? false : null;
          };
        })();
    """.trimIndent()

    fun queryJs(direction: Int, maxAgeMs: Long, released: Boolean): String =
        "window.__archSwipeClaim ? window.__archSwipeClaim($direction, $maxAgeMs, $released) : false"
}
