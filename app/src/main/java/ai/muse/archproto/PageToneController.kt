package ai.muse.archproto

import android.webkit.WebView

/**
 * WebView 群のページ明暗（`PageLook`）とダーク時背景画像フィルタ（`DarkBackgroundImageController`）の
 * 適用・復元・ライフサイクルを一元的に調停する。
 */
internal class PageToneController(
    private val pageLookForUrl: (String?) -> PageLook,
    isWebViewAlive: (WebView) -> Boolean
) {
    private val darkBgFilter = DarkBackgroundImageController(isWebViewAlive)

    /** プール内の全 WebView へ現在の全体・サイト別設定を反映する。 */
    fun applyAll(pool: Map<Long, WebView>, fallbackUrl: (Long) -> String?) {
        for ((id, wv) in pool) {
            val url = wv.url?.takeIf { it.isNotBlank() } ?: fallbackUrl(id)
            apply(wv, url)
        }
    }

    /** 単一 WebView へ設定を反映する。ダーク ON/OFF の切り替え時は背景画像フィルタも同期する。 */
    fun apply(wv: WebView, url: String?, allowImmediateFilter: Boolean = true) {
        val arch = wv as? ArchWebView ?: return
        val prevDarkens = arch.pageLook?.darkens == true
        val next = pageLookForUrl(url)
        arch.applyPageLook(next)
        if (!next.darkens && prevDarkens) {
            darkBgFilter.clear(wv)
        } else if (allowImmediateFilter && next.darkens && !prevDarkens && isFilterableUrl(wv.url)) {
            darkBgFilter.scheduleApply(wv, withFollowUp = false)
        }
    }

    /** 新規生成した WebView へ初期の明暗設定を適用する。 */
    fun applyInitial(wv: ArchWebView, initialUrl: String?) {
        wv.applyPageLook(pageLookForUrl(initialUrl))
    }

    fun onPageStarted(wv: WebView, url: String) {
        darkBgFilter.onPageStarted(wv)
        apply(wv, url, allowImmediateFilter = false)
    }

    fun onDocumentCommitted(wv: WebView, url: String) {
        apply(wv, url, allowImmediateFilter = false)
        if (isFilterableUrl(url)) darkBgFilter.scheduleApply(wv, withFollowUp = true)
    }

    fun onPageFinished(wv: WebView, url: String) {
        if (isFilterableUrl(url)) darkBgFilter.scheduleApply(wv, withFollowUp = true)
    }

    /** 非表示中にダーク設定が変わっていたタブを再表示する際、背景画像フィルタを補完する。 */
    fun onTabShown(wv: WebView) {
        if ((wv as? ArchWebView)?.pageLook?.darkens == true && isFilterableUrl(wv.url)) {
            darkBgFilter.scheduleApply(wv, withFollowUp = false)
        }
    }

    fun onWebViewDisposed(wv: WebView) {
        darkBgFilter.onWebViewDisposed(wv)
    }

    fun shutdown() {
        darkBgFilter.shutdown()
    }

    private fun isFilterableUrl(url: String?): Boolean =
        !url.isNullOrBlank() && !isNewTabUrl(url)
}
