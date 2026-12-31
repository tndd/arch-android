package ai.muse.archproto

/**
 * 1つの WebView が受け取るページ通知から、閲覧履歴に残す移動かどうかを判定する。
 *
 * - 通常の読み込みは完了時に記録する。失敗したページと、タブの復元などの静かな読み込みは除く。
 * - `history.pushState` のように読み込みを伴わない移動は、URL の確定時に記録する。
 *   `replaceState` は戻る/進む履歴の位置が変わらないため、同じ訪問とみなす。
 */
internal class HistoryVisitTracker {
    private var loading = false
    /** 読み込み中のページ自身の URL が確定したか。失敗時は完了の通知より後に確定する。 */
    private var documentCommitted = true
    private var failedUrl: String? = null
    private var lastIndex = -1
    private var lastUrl: String? = null

    fun onPageStarted() {
        loading = true
        documentCommitted = false
    }

    fun onPageFailed(url: String) {
        failedUrl = url
    }

    /** [previousUrl] は戻る/進む履歴で [index] の1つ前にある URL。記録すべき移動なら true。 */
    fun onUrlCommitted(url: String, index: Int, previousUrl: String?): Boolean {
        // 履歴が上限に達すると移動しても位置が変わらないため、直前の URL が1つ前へずれたかも見る。
        val moved = index != lastIndex || (url != lastUrl && previousUrl != null && previousUrl == lastUrl)
        lastIndex = index
        lastUrl = url
        val sameDocument = documentCommitted && !loading
        documentCommitted = true
        return moved && sameDocument && isHistoryRecordableUrl(url)
    }

    /** 記録すべき読み込み完了なら true。[quiet] は利用者の移動ではない読み込み。 */
    fun onPageFinished(url: String, quiet: Boolean): Boolean {
        loading = false
        val failed = failedUrl == url
        failedUrl = null
        return !quiet && !failed && isHistoryRecordableUrl(url)
    }
}
