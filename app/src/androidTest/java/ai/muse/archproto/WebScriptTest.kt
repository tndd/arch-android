package ai.muse.archproto

import android.content.Intent
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** A visible WebView with no automatic injection or network access. */
class WebScriptTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var view: WebView

    private fun page(body: String) {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as MainActivity
        instrumentation.runOnMainSync {
            view = WebView(activity)
            view.settings.javaScriptEnabled = true
            view.settings.blockNetworkLoads = true
            view.settings.mediaPlaybackRequiresUserGesture = false
            activity.addContentView(view, ViewGroup.LayoutParams(-1, -1))
            view.loadDataWithBaseURL("https://fixture.invalid/", """
                <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Clip - YouTube</title><body>$body<div id="ready">Visible</div></body>
            """.trimIndent(), "text/html", "UTF-8", null)
        }
        await("!!document.getElementById('ready') && !document.hidden")
    }

    private fun js(code: String): String {
        val done = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync {
            view.evaluateJavascript(code) { result = it.orEmpty(); done.countDown() }
        }
        assertTrue("renderer timeout", done.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun await(expression: String) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            if (js(expression) == "true") return
            SystemClock.sleep(50)
        }
        fail("WebView condition failed: $expression")
    }

    @Test
    fun adObserver_targetsAdsAndStopsAfterPlaybackResumes() {
        page("""
            <ytd-display-ad-renderer id="ad">ad</ytd-display-ad-renderer>
            <article id="content">Story</article>
            <script>
              window.ytInitialData={feed:[{adSlotRenderer:{}},{title:'Story'}]};
              window.clicks=0;
              const running=new Set(), start=window.setInterval, stop=window.clearInterval;
              window.setInterval=function(...args){const id=start(...args);running.add(id);return id};
              window.clearInterval=function(id){running.delete(id);stop(id)};
            </script>
        """)
        assertEquals("true", js("ad.offsetHeight>0 && content.offsetHeight>0 && ytInitialData.feed.length===2"))
        js(AdBlocker.youtubeAdBlockScript)
        await("ad.offsetHeight===0 && content.offsetHeight>0 && ytInitialData.feed.length===1 && ytInitialData.feed[0].title==='Story'")
        // Player arrives after injection. Observe both the document and the player's class.
        js("""
            document.body.insertAdjacentHTML('beforeend',
              '<div id="movie_player" class="ad-showing"><video id="clip"></video>' +
              '<button class="ytp-skip-ad-button" onclick="clicks++">Skip</button></div>');
        """)
        await("clicks>=2 && clip.muted && clip.playbackRate===16 && running.size===1")
        js("movie_player.classList.remove('ad-showing')")
        await("!clip.muted && clip.playbackRate===1 && running.size===0")
        val clicks = js("clicks").toInt()
        SystemClock.sleep(500)
        assertEquals(clicks, js("clicks").toInt())
        js("movie_player.classList.add('ad-interrupting')")
        await("clip.muted && clicks>$clicks && running.size===1")
        js("movie_player.classList.remove('ad-interrupting')")
        await("!clip.muted && running.size===0")
    }

    @Test
    fun mediaEvents_drivePlaybackReportsAndPipLayout() {
        page("""
            <main><video id="clip" muted playsinline width="160"></video><aside id="caption">Caption</aside></main>
            <script>
              window.reports=[];
              window.ArchMediaBridge={onMediaState(...state){reports.push(state)}};
              const canvas=document.createElement('canvas');
              canvas.width=320;canvas.height=180;
              const ctx=canvas.getContext('2d');
              clip.srcObject=canvas.captureStream(10);
              setInterval(()=>ctx.fillRect(0,0,320,180),100);
            </script>
        """)
        assertEquals("true", js("clip.paused && reports.length===0 && caption.offsetHeight>0"))
        js(MediaBridge.script)
        js("clip.style.display='none'; clip.play()")
        await("reports.some(r=>r[1] && !r[7] && !r[8]) && clip.currentTime>0")
        js("clip.style.display='block'; window.__archForceReportMedia()")
        assertEquals("muted autoplay", "0", js("reports[reports.length-1][7]"))
        js("clip.muted=false; clip.style.opacity='0'; window.__archForceReportMedia()")
        assertEquals("transparent video", "0", js("reports[reports.length-1][7]"))
        js("clip.style.opacity='1'; clip.style.transform='translateY(150vh)'; window.__archForceReportMedia()")
        assertEquals("offscreen video", "0", js("reports[reports.length-1][7]"))
        js("clip.style.transform='none'; window.__archForceReportMedia()")
        await("!clip.paused && reports.some(r=>r[0] && r[1] && r[2]==='Clip' && r[3]==='fixture.invalid' && r[7]===320 && r[8]===180)")
        val initial = js("[clip.offsetWidth,caption.offsetHeight,ready.offsetHeight]")
        js("window.__archSetPipMode(true)")
        await("caption.offsetHeight===0 && ready.offsetHeight===0 && getComputedStyle(clip).position==='fixed' && " +
            "clip.offsetWidth===innerWidth && clip.offsetHeight===innerHeight && getComputedStyle(clip).objectFit==='contain'")
        js("reports.length=0; window.__archMediaControl('pause')")
        await("clip.paused && reports.some(r=>r[0] && !r[1])")
        SystemClock.sleep(650)
        assertEquals("user pause survives PiP resume guard", "true", js("clip.paused"))
        js("window.__archSetPipMode(false)")
        assertEquals(initial, js("[clip.offsetWidth,caption.offsetHeight,ready.offsetHeight]"))
        js("reports.length=0; window.__archMediaControl('play')")
        await("!clip.paused && reports.some(r=>r[0] && r[1])")
        js("reports.length=0; clip.pause()")
        await("clip.paused && reports.some(r=>r[0] && !r[1])")
    }
}
