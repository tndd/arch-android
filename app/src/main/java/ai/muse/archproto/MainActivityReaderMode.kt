package ai.muse.archproto

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.json.JSONTokener

// ---- Reader Mode (clean distraction-free article view) -------------------

internal object ReaderModeExtractor {
    /**
     * Extracts the main article element (`<article>` -> `<main>`/`[role=main]` ->
     * densest paragraph container), strips noisy chrome and unsafe attributes,
     * and returns a JSON payload `{ title, byline, html }`.
     */
    val script: String = """
        (function() {
          function textLen(el) {
            return (el && el.innerText ? el.innerText.trim().length : 0);
          }
          function pickRoot() {
            var articles = Array.prototype.slice.call(document.querySelectorAll('article'));
            var bestArticle = null, bestArticleLen = 0;
            articles.forEach(function(a) {
              var l = textLen(a);
              if (l > bestArticleLen) { bestArticle = a; bestArticleLen = l; }
            });
            if (bestArticle && bestArticleLen >= 180) return bestArticle;

            var mains = Array.prototype.slice.call(document.querySelectorAll('main, [role="main"]'));
            var bestMain = null, bestMainLen = 0;
            mains.forEach(function(m) {
              var l = textLen(m);
              if (l > bestMainLen) { bestMain = m; bestMainLen = l; }
            });
            if (bestMain && bestMainLen >= 180) return bestMain;

            var scores = new Map();
            var paras = document.querySelectorAll('p');
            for (var i = 0; i < paras.length; i++) {
              var p = paras[i];
              var len = (p.innerText || '').trim().length;
              if (len < 30) continue;
              var parent = p.parentElement;
              if (!parent) continue;
              scores.set(parent, (scores.get(parent) || 0) + len);
            }
            var bestNode = null, bestScore = 0;
            scores.forEach(function(score, node) {
              if (score > bestScore) { bestScore = score; bestNode = node; }
            });
            if (bestNode && bestScore >= 160) return bestNode;
            return null;
          }

          var root = pickRoot();
          if (!root) return null;

          var clone = root.cloneNode(true);
          var dropSelector = [
            'script', 'style', 'noscript', 'iframe', 'object', 'embed', 'svg',
            'form', 'button', 'input', 'select', 'textarea',
            'nav', 'aside', 'footer',
            '[role="navigation"]', '[role="banner"]', '[role="complementary"]',
            '[aria-hidden="true"]',
            '.ad', '.ads', '.advertisement', '.promo', '.social-share', '.share',
            '.comments', '#comments', '.related', '.newsletter'
          ].join(',');
          clone.querySelectorAll(dropSelector).forEach(function(el) { el.remove(); });

          var allowedTags = new Set([
            'P', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6',
            'UL', 'OL', 'LI', 'BLOCKQUOTE', 'PRE', 'CODE',
            'STRONG', 'B', 'EM', 'I', 'U', 'S', 'BR', 'HR',
            'A', 'IMG', 'FIGURE', 'FIGCAPTION', 'TABLE', 'THEAD', 'TBODY', 'TR', 'TH', 'TD',
            'DIV', 'SECTION', 'SPAN', 'SUP', 'SUB', 'TIME'
          ]);

          function sanitize(node) {
            var children = Array.prototype.slice.call(node.childNodes);
            for (var i = 0; i < children.length; i++) {
              var ch = children[i];
              if (ch.nodeType === 1) {
                var tag = ch.tagName.toUpperCase();
                if (!allowedTags.has(tag)) {
                  ch.remove();
                  continue;
                }
                var attrs = Array.prototype.slice.call(ch.attributes);
                for (var j = 0; j < attrs.length; j++) {
                  var name = attrs[j].name.toLowerCase();
                  if (tag === 'A' && name === 'href') {
                    var href = (attrs[j].value || '').trim();
                    if (!/^https?:\/\//i.test(href) && !/^#/i.test(href) && !/^\/(?!\/)/i.test(href)) {
                      ch.removeAttribute(attrs[j].name);
                    }
                  } else if (tag === 'IMG' && (name === 'src' || name === 'alt')) {
                    if (name === 'src') {
                      var src = (attrs[j].value || '').trim();
                      if (!/^https?:\/\//i.test(src) && !/^data:image\//i.test(src) && !/^\/(?!\/)/i.test(src)) {
                        ch.removeAttribute(attrs[j].name);
                      }
                    }
                  } else if (tag === 'IMG' && name === 'data-src') {
                    var dsrc = (attrs[j].value || '').trim();
                    if (/^https?:\/\//i.test(dsrc) && !ch.getAttribute('src')) {
                      ch.setAttribute('src', dsrc);
                    }
                    ch.removeAttribute(attrs[j].name);
                  } else {
                    ch.removeAttribute(attrs[j].name);
                  }
                }
                sanitize(ch);
              } else if (ch.nodeType === 8) {
                ch.remove();
              }
            }
          }
          sanitize(clone);

          var h1 = clone.querySelector('h1') || document.querySelector('h1');
          var title = (h1 && h1.innerText ? h1.innerText.trim() : '') || (document.title || '').trim();
          var metaAuthor = document.querySelector('meta[name="author"], meta[property="article:author"]');
          var metaTime = document.querySelector('time, meta[property="article:published_time"]');
          var bylineParts = [];
          if (metaAuthor && metaAuthor.content) bylineParts.push(metaAuthor.content.trim());
          if (metaTime) {
            var tv = metaTime.getAttribute('datetime') || metaTime.content || metaTime.innerText || '';
            if (tv.trim()) bylineParts.push(tv.trim().slice(0, 24));
          }

          return JSON.stringify({
            title: title,
            byline: bylineParts.join(' · '),
            html: clone.innerHTML
          });
        })();
    """.trimIndent()
}

internal object ReaderModeSanitizer {
    private val DANGEROUS_BLOCK_TAG = Regex(
        """<(script|style|iframe|object|embed|form|noscript|svg|math)\b[^>]*>[\s\S]*?</\1\s*>""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val DANGEROUS_SINGLE_TAG = Regex(
        """</?(script|style|iframe|object|embed|form|input|button|textarea|select|meta|base|link|frame|frameset)\b[^>]*>""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val EVENT_HANDLER_ATTR = Regex(
        """\s+on[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val UNSAFE_URI_ATTR = Regex(
        """\s+(href|src)\s*=\s*(?:"\s*(?:javascript:|vbscript:|data:(?!image/)|//)[^"]*"|'\s*(?:javascript:|vbscript:|data:(?!image/)|//)[^']*')""",
        setOf(RegexOption.IGNORE_CASE)
    )

    /** ページ側 JS のプロトタイプ汚染を想定した Kotlin 側の二次サニタイズ防壁。 */
    fun sanitize(html: String): String = html
        .replace(DANGEROUS_BLOCK_TAG, "")
        .replace(DANGEROUS_SINGLE_TAG, "")
        .replace(EVENT_HANDLER_ATTR, "")
        .replace(UNSAFE_URI_ATTR, "")
}

internal object ReaderModeHtml {
    private fun hexColor(color: Int): String =
        String.format("#%06X", 0xFFFFFF and color)

    fun build(
        title: String,
        sourceHost: String,
        byline: String,
        sanitizedBodyHtml: String,
        palette: ThemePalette,
        darkMode: Boolean,
        textZoomPercent: Int
    ): String {
        val safeBody = ReaderModeSanitizer.sanitize(sanitizedBodyHtml)
        val bg = if (darkMode) hexColor(palette.sidebarBottom) else "#F7F5F0"
        val fg = if (darkMode) "#ECEEF6" else "#1E2028"
        val sub = if (darkMode) "#A3A8C2" else "#5D6270"
        val rule = if (darkMode) "rgba(163,168,194,0.22)" else "rgba(30,32,40,0.14)"
        val codeBg = if (darkMode) "rgba(255,255,255,0.08)" else "rgba(0,0,0,0.06)"
        val linkColor = hexColor(palette.accentColor)
        val baseFontPx = (16f * (textZoomPercent.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM) / 100f))

        val safeTitle = WebErrorPage.escapeHtml(title.ifBlank { sourceHost })
        val safeHost = WebErrorPage.escapeHtml(sourceHost)
        val safeByline = WebErrorPage.escapeHtml(byline)
        val metaLine = listOfNotNull(
            safeHost.takeIf { it.isNotBlank() },
            safeByline.takeIf { it.isNotBlank() }
        ).joinToString(" · ")

        return """
            <!DOCTYPE html>
            <html lang="ja">
            <head>
              <meta charset="utf-8" />
              <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https: data:; style-src 'unsafe-inline';" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$safeTitle</title>
              <style>
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Hiragino Sans", "Noto Sans JP", Roboto, sans-serif;
                  font-size: ${String.format(java.util.Locale.US, "%.1f", baseFontPx)}px;
                  line-height: 1.8;
                  -webkit-font-smoothing: antialiased;
                }
                article.arch-reader {
                  max-width: 680px;
                  margin: 0 auto;
                  padding: 24px 20px 64px;
                  word-wrap: break-word;
                  overflow-wrap: break-word;
                }
                header.arch-reader-head {
                  margin-bottom: 24px;
                  padding-bottom: 16px;
                  border-bottom: 1px solid $rule;
                }
                h1.arch-reader-title {
                  margin: 0 0 10px;
                  font-size: 1.5em;
                  line-height: 1.35;
                  font-weight: 700;
                }
                .arch-reader-meta {
                  font-size: 0.8em;
                  color: $sub;
                }
                h2, h3, h4 {
                  margin: 1.5em 0 0.55em;
                  line-height: 1.4;
                }
                p { margin: 0 0 1.05em; }
                a { color: $linkColor; text-decoration: none; }
                img {
                  max-width: 100%;
                  height: auto;
                  border-radius: 10px;
                  margin: 12px 0;
                  display: block;
                }
                figure { margin: 16px 0; }
                figcaption { font-size: 0.82em; color: $sub; margin-top: 6px; }
                blockquote {
                  margin: 1.2em 0;
                  padding: 6px 0 6px 14px;
                  border-left: 3px solid $linkColor;
                  color: $sub;
                }
                pre, code {
                  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
                  background: $codeBg;
                  border-radius: 6px;
                }
                code { padding: 2px 5px; font-size: 0.88em; }
                pre { padding: 12px; overflow-x: auto; font-size: 0.84em; line-height: 1.55; }
                pre code { background: none; padding: 0; }
                ul, ol { padding-left: 1.4em; margin: 0 0 1.1em; }
                hr { border: none; border-top: 1px solid $rule; margin: 24px 0; }
                table { width: 100%; border-collapse: collapse; margin: 14px 0; font-size: 0.9em; }
                th, td { border: 1px solid $rule; padding: 6px 8px; text-align: left; }
              </style>
            </head>
            <body>
              <article class="arch-reader">
                <header class="arch-reader-head">
                  <h1 class="arch-reader-title">$safeTitle</h1>
                  <div class="arch-reader-meta">$metaLine</div>
                </header>
                $safeBody
              </article>
            </body>
            </html>
        """.trimIndent()
    }
}

internal fun MainActivity.isReaderModeShown(): Boolean =
    readerOverlay != null

internal fun MainActivity.toggleReaderMode() {
    if (isReaderModeShown()) {
        hideReaderMode()
        return
    }
    if (!isWebViewInitialized() || commandBarVisible) {
        showInfoSnackbar("記事ページを開いてから実行してください")
        return
    }
    val pageUrl = webView.url?.takeIf { it.startsWith("http") }
    if (pageUrl == null) {
        showInfoSnackbar("このページではリーダー表示を使えません")
        return
    }
    val sourceTabId = state.activeDisplayTabId()
    webView.evaluateJavascript(ReaderModeExtractor.script) { rawResult ->
        runOnUiThread {
            if (isDestroyed || isFinishing) return@runOnUiThread
            if (state.activeDisplayTabId() != sourceTabId || commandBarVisible) return@runOnUiThread
            if (rawResult.isNullOrBlank() || rawResult == "null") {
                showInfoSnackbar("この記事から本文を抽出できませんでした")
                return@runOnUiThread
            }
            try {
                // evaluateJavascript returns a JSON-encoded string literal.
                val unquoted = JSONTokener(rawResult).nextValue() as? String ?: return@runOnUiThread
                val payload = JSONObject(unquoted)
                val bodyHtml = payload.optString("html", "")
                if (bodyHtml.isBlank()) {
                    showInfoSnackbar("本文が見つかりませんでした")
                    return@runOnUiThread
                }
                val title = payload.optString("title", webView.title ?: "")
                val byline = payload.optString("byline", "")
                showReaderOverlay(pageUrl, title, byline, bodyHtml)
            } catch (_: Exception) {
                showInfoSnackbar("リーダー表示の作成に失敗しました")
            }
        }
    }
}

private fun MainActivity.showReaderOverlay(
    baseUrl: String,
    title: String,
    byline: String,
    sanitizedHtml: String
) {
    hideReaderMode()
    val palette = themePalette
    val host = Uri.parse(baseUrl).host?.removePrefix("www.") ?: baseUrl
    val zoom = state.effectiveTextZoomForUrl(baseUrl)
    val readerDark = isWebDarkModeEffectiveForUrl(baseUrl)
    val html = ReaderModeHtml.build(
        title = title,
        sourceHost = host,
        byline = byline,
        sanitizedBodyHtml = sanitizedHtml,
        palette = palette,
        darkMode = readerDark,
        textZoomPercent = zoom
    )

    val overlay = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        elevation = dpF(6)
        setBackgroundColor(if (readerDark) palette.sidebarBottom else Color.parseColor("#F7F5F0"))
    }

    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(palette.sidebarTop)
        setPadding(dp(16), dp(8), dp(12), dp(8))
    }
    bar.addView(ReaderIconView(this, palette.accentColor), LinearLayout.LayoutParams(dp(18), dp(18)).apply {
        rightMargin = dp(8)
    })
    bar.addView(TextView(this).apply {
        text = "リーダー表示 · $host"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textMain)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    bar.addView(TextView(this).apply {
        text = "元のページ"
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = rounded(palette.accentColor, 9)
        setPadding(dp(11), dp(6), dp(11), dp(6))
        setOnClickListener { hideReaderMode() }
    })
    overlay.addView(bar)

    val rWv = WebView(this).apply {
        settings.javaScriptEnabled = false
        settings.allowFileAccess = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val targetUrl = request.url?.toString() ?: return true
                if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
                    hideReaderMode()
                    openInActiveTab(targetUrl)
                    return true
                }
                return handleExternalScheme(targetUrl, webView)
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): android.webkit.WebResourceResponse? {
                val uri = request.url
                val urlStr = uri.toString()
                if (HttpSecurityPolicy.isPublicCleartextHttp(urlStr)) {
                    val h = HttpSecurityPolicy.extractHost(urlStr)
                    if (h == null || h !in webViewManager.allowedHttpHosts) {
                        return android.webkit.WebResourceResponse(
                            "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0))
                        )
                    }
                }
                if (isStateInitialized() && state.adBlock &&
                    AdBlocker.shouldBlockRequest(urlStr, uri.host, uri.path)
                ) {
                    return android.webkit.WebResourceResponse(
                        "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                return null
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail
            ): Boolean {
                hideReaderMode()
                showInfoSnackbar("リーダー表示を終了しました")
                return true
            }
        }
        loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
    }
    overlay.addView(rWv, LinearLayout.LayoutParams(-1, 0, 1f))

    webContainer.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    readerOverlay = overlay
    readerWebView = rWv
    hapticTick(overlay)
}

internal fun MainActivity.hideReaderMode() {
    val overlay = readerOverlay ?: return
    val wv = readerWebView
    readerOverlay = null
    readerWebView = null
    webContainer.removeView(overlay)
    try {
        wv?.stopLoading()
        wv?.onPause()
        wv?.destroy()
    } catch (_: Exception) {
    }
}
