package ai.muse.archproto

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/**
 * タブごとの document-start スクリプト（メディア橋渡し・広告ブロック・スワイプ判定）と
 * 読み込み時の補助注入・トークン・破棄時解放を一元管理する。
 */
internal class DocumentScriptRegistry {
    private val mediaDocStartScripts = mutableMapOf<Long, ScriptHandler>()
    private val adDocStartScripts = mutableMapOf<Long, ScriptHandler>()
    private val mediaBridgeTokens = mutableMapOf<Long, String>()

    fun tokenFor(tabId: Long): String =
        mediaBridgeTokens.getOrPut(tabId) { UUID.randomUUID().toString() }

    /** 新規生成した WebView へ初期の document-start スクリプト一式を登録する。 */
    fun registerInitial(tabId: Long, wv: WebView, backgroundPlayback: Boolean, adBlock: Boolean) {
        syncMediaScript(tabId, wv, backgroundPlayback)
        syncAdScript(tabId, wv, adBlock)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(wv, PageSwipeClaim.SCRIPT, setOf("*"))
            } catch (_: Exception) {
            }
        }
    }

    fun syncMediaScript(tabId: Long, wv: WebView, enabled: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (enabled) {
            if (!mediaDocStartScripts.containsKey(tabId)) {
                val token = tokenFor(tabId)
                try {
                    mediaDocStartScripts[tabId] = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        MediaBridge.buildScript(token),
                        setOf("*")
                    )
                } catch (_: Exception) {
                }
            }
        } else {
            mediaDocStartScripts.remove(tabId)?.remove()
        }
    }

    fun syncAdScript(tabId: Long, wv: WebView, enabled: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        adDocStartScripts.remove(tabId)?.remove()
        if (!enabled) return
        try {
            adDocStartScripts[tabId] = WebViewCompat.addDocumentStartJavaScript(
                wv,
                AdBlocker.documentStartScript,
                setOf("*")
            )
        } catch (_: Exception) {
        }
    }

    fun injectOnNavigation(
        tabId: Long?,
        wv: WebView,
        url: String,
        adBlock: Boolean,
        backgroundPlayback: Boolean
    ) {
        if (adBlock) {
            val host = Uri.parse(url).host
            if (AdBlocker.isYouTubeHost(host)) wv.evaluateJavascript(AdBlocker.youtubeAdBlockScript, null)
            if (AdBlocker.isGoogleHost(host)) wv.evaluateJavascript(AdBlocker.googleSearchAdHideScript, null)
        }
        // 読み込み開始時の注入に対応しない WebView 向け。二重には登録されない。
        wv.evaluateJavascript(PageSwipeClaim.SCRIPT, null)
        if (backgroundPlayback) {
            val token = tabId?.let { mediaBridgeTokens[it] } ?: ""
            wv.evaluateJavascript(MediaBridge.buildScript(token), null)
        }
    }

    fun clearTab(tabId: Long) {
        try {
            mediaDocStartScripts.remove(tabId)?.remove()
        } catch (_: Exception) {
        }
        try {
            adDocStartScripts.remove(tabId)?.remove()
        } catch (_: Exception) {
        }
        mediaBridgeTokens.remove(tabId)
    }

    fun clearAll() {
        for (handler in mediaDocStartScripts.values) {
            try {
                handler.remove()
            } catch (_: Exception) {
            }
        }
        mediaDocStartScripts.clear()
        for (handler in adDocStartScripts.values) {
            try {
                handler.remove()
            } catch (_: Exception) {
            }
        }
        adDocStartScripts.clear()
        mediaBridgeTokens.clear()
    }
}
