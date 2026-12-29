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
        assertEquals("[320,180]", js("reports[reports.length-1].slice(7,9)"))
        assertEquals("user pause survives PiP resume guard", "true", js("clip.paused"))
        js("window.__archSetPipMode(false)")
        assertEquals(initial, js("[clip.offsetWidth,caption.offsetHeight,ready.offsetHeight]"))
        js("reports.length=0; window.__archMediaControl('play')")
        await("!clip.paused && reports.some(r=>r[0] && r[1])")
        js("reports.length=0; clip.pause()")
        await("clip.paused && reports.some(r=>r[0] && !r[1])")
    }

    @Test
    fun pipRestoresScrolledVideoPosition() {
        page("""
            <style>body {margin:0} section {height:400px} video {display:block;width:200px;height:400px}</style>
            <div id="feed" style="height:400px;overflow:auto">
              <section></section>
              <section style="transform:translateY(0)"><video id="clip" muted playsinline></video></section>
              <section></section>
            </div>
            <script>
              window.ArchMediaBridge={onMediaState(){}};
              const canvas=document.createElement('canvas');
              canvas.width=180;canvas.height=360;
              const ctx=canvas.getContext('2d');
              clip.srcObject=canvas.captureStream(10);
              setInterval(()=>ctx.fillRect(0,0,180,360),100);
              feed.scrollTop=400;
            </script>
        """)
        js(MediaBridge.script)
        js("clip.play()")
        await("clip.currentTime>0 && clip.getBoundingClientRect().top===0")
        js("clip.muted=false;window.__archForceReportMedia(); window.__archSetPipMode(true)")
        await("getComputedStyle(clip).position==='fixed' && clip.offsetHeight===innerHeight")
        val initialHeight = js("innerHeight").toInt()
        instrumentation.runOnMainSync {
            val smallHeight = view.height / 2
            view.layoutParams = view.layoutParams.apply { height = smallHeight }
        }
        await("innerHeight < $initialHeight")
        instrumentation.runOnMainSync { view.layoutParams = view.layoutParams.apply { height = -1 } }
        await("innerHeight === $initialHeight")
        // Shorts と同様に、復帰直後の配置に小窓の高さが残る状態を作る。
        js("""
            clip.style.position="relative";
            clip.style.top="-160px";
            window.addEventListener("resize", () => {
              if (!document.documentElement.classList.contains("arch-pip-active"))
                clip.style.top=(feed.clientHeight-clip.offsetHeight)/2+"px";
            });
            window.__archSetPipMode(false);
        """)
        await("clip.getBoundingClientRect().top===0")
        assertEquals("[400,0,400]", js("[feed.scrollTop,clip.getBoundingClientRect().top,clip.getBoundingClientRect().bottom]"))
    }

    private fun awaitMain(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = check() }
            if (ready) return
            SystemClock.sleep(80)
        }
        fail("Activity state timed out")
    }

    private fun videoInPip(): MainActivity {
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SEED_FOR_TEST, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as MainActivity
        awaitMain { activity.isWebViewInitialized() && activity.webView.progress == 100 && activity.webView.isShown }
        instrumentation.runOnMainSync { view = activity.webView }
        js("""
            document.body.innerHTML='<video id="clip" playsinline style="width:100%;height:50vh"></video>';
            const canvas=document.createElement('canvas');
            canvas.width=320;canvas.height=180;
            const ctx=canvas.getContext('2d');
            const stream=canvas.captureStream(10);
            const audio=new AudioContext();
            const dest=audio.createMediaStreamDestination();
            const tone=audio.createOscillator();
            const gain=audio.createGain();
            gain.gain.value=0.0001;
            tone.connect(gain).connect(dest);
            tone.start();
            stream.addTrack(dest.stream.getAudioTracks()[0]);
            clip.srcObject=stream;
            setInterval(()=>ctx.fillRect(0,0,320,180),100);
            clip.play();
        """)
        await("clip.currentTime>0 && !clip.paused")
        awaitMain { activity.webViewManager.canEnterPip() }
        awaitMain { activity.buildPipParams().sourceRectHint?.let { it.width() > 0 && it.height() in 1 until view.height } == true }
        var fullWidth = 0
        var fullHeight = 0
        instrumentation.runOnMainSync {
            fullWidth = view.width
            fullHeight = view.height
        }
        instrumentation.runOnMainSync { assertTrue(activity.enterPipModeIfVideoPlaying()) }
        awaitMain { activity.isInPictureInPictureMode && activity.window.decorView.width < fullWidth }
        await("document.documentElement.classList.contains('arch-pip-active')")
        instrumentation.runOnMainSync {
            assertEquals("PiP keeps the original viewport width", fullWidth, view.width)
            assertEquals("PiP keeps the original viewport height", fullHeight, view.height)
            val parent = view.parent as ViewGroup
            assertEquals(parent.width / 2f, view.x + view.width * view.scaleX / 2f, 1f)
            assertEquals(parent.height / 2f, view.y + view.height * view.scaleY / 2f, 1f)
        }
        return activity
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test
    fun pipAudioKeepsPlayingInBackground() {
        val activity = videoInPip()
        instrumentation.runOnMainSync {
            val actions = activity.buildPipParams().actions
            assertEquals(listOf("音声のみ", "一時停止", "進む"), actions.map { it.title })
            actions.first().actionIntent.send()
        }
        awaitMain { !activity.isInPictureInPictureMode && activity.window.decorView.windowVisibility != android.view.View.VISIBLE }
        assertFalse(activity.isDestroyed)
        val time = js("clip.currentTime").toDouble()
        await("!clip.paused && clip.currentTime > " + (time + 0.5) + " && clip.srcObject.getAudioTracks()[0].readyState==='live'")
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test
    fun pipSystemDismissStopsPlayback() {
        val activity = videoInPip()
        // システムが独自アクションを呼ばずに背面へ移した場合。
        instrumentation.runOnMainSync { assertTrue(activity.moveTaskToBack(true)) }
        awaitMain { !activity.isInPictureInPictureMode && !activity.webViewManager.isBackgroundMediaPlaying() }
        await("clip.paused")
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test
    fun pipCloseStopsPlayback() {
        val activity = videoInPip()
        instrumentation.runOnMainSync { activity.buildPipParams().closeAction!!.actionIntent.send() }
        awaitMain { activity.isDestroyed && MediaPlaybackService.commandListener == null }
    }
}
