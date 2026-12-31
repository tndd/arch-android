package ai.muse.archproto

import android.app.Application
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.test.runner.AndroidJUnitRunner
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URL
import java.net.URLStreamHandler
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class OfflineRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, name: String, context: Context): Application =
        super.newApplication(cl, OfflineApplication::class.java.name, context)
}

class OfflineApplication : Application(), WebResourceProvider {
    private data class Page(val title: String, val body: String = "Local visit", val requests: AtomicInteger = AtomicInteger())
    private val pages = ConcurrentHashMap<Pair<Long, String>, Page>()

    override fun onCreate() {
        super.onCreate()
        BrowserState.seedForTest().currentSpace().tabs.forEach { serve(it.id, it.url, it.title) }
        // WebView interception does not cover favicon, suggestion or artwork downloads.
        URL.setURLStreamHandlerFactory { protocol ->
            if (protocol == "http" || protocol == "https") object : URLStreamHandler() {
                override fun openConnection(url: URL): Nothing = throw IOException("Offline instrumentation")
            } else null
        }
    }

    fun serve(tabId: Long, url: String, title: String, body: String = "Local visit"): AtomicInteger {
        val page = Page(title, body)
        pages[tabId to url] = page
        return page.requests
    }

    fun requested(tabId: Long, url: String) = (pages[tabId to url]?.requests?.get() ?: 0) > 0

    override fun intercept(tabId: Long, request: WebResourceRequest): WebResourceResponse? {
        if (!request.isForMainFrame) {
            return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
        }
        // 予約済みの .invalid は名前解決できず、外部に接続せずに読み込みの失敗を再現できる。
        if (request.url.host == UNREACHABLE_HOST) return null
        if (request.url.toString().endsWith(".zip")) {
            return WebResourceResponse("application/zip", null, 200, "OK",
                mapOf("Content-Disposition" to "attachment; filename=a.zip"), ByteArrayInputStream(ByteArray(8)))
        }
        val page = pages[tabId to request.url.toString()]
            ?: return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                emptyMap(), ByteArrayInputStream(ByteArray(0)))
        page.requests.incrementAndGet()
        val title = page.title
        val html = "<!doctype html><title>$title</title><body>${page.body}</body>"
        return WebResourceResponse("text/html", "UTF-8", 200, "OK",
            mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(html.toByteArray()))
    }

    companion object {
        const val UNREACHABLE_HOST = "unreachable.invalid"
    }
}
