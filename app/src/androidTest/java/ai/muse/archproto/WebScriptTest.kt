package ai.muse.archproto

import android.accounts.AccountManager
import android.app.Activity
import android.app.Instrumentation
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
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
    @Test
    fun googleAccount_pickerReturnsToOriginalPage() {
        val url = "https://accounts.google.com/v3/signin/identifier"
        page("""<input id="identifierId" name="identifier" type="text" autocomplete="username webauthn">""", url)
        val result = Intent()
            .putExtra(AccountManager.KEY_ACCOUNT_TYPE, "com.google")
            .putExtra(AccountManager.KEY_ACCOUNT_NAME, "selected@example.invalid")
        val chooser = AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null)
        val monitor = instrumentation.addMonitor(chooser.component!!.className,
            Instrumentation.ActivityResult(Activity.RESULT_OK, result), true)
        try {
            instrumentation.runOnMainSync {
                val activity = view.context as MainActivity
                activity.webView = view
                activity.googleAccountLogin.offer(view, url, manual = true)
            }
            val device = UiDevice.getInstance(instrumentation)
            val button = device.wait(Until.findObject(By.text("アカウントを選択")), 5000)
            assertNotNull("選択ボタンが表示されない", button)
            button!!.click()
            await("identifierId.value === 'selected@example.invalid'")
            assertEquals(1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun googleAccount_onlyFillsEmptyGoogleIdentifier() {
        val url = "https://accounts.google.com/v3/signin/identifier"
        val email = "test'quoted@example.invalid"
        val input = """<input id="identifierId" type="email" oninput="window.updated=true">
            <input id="password" type="password">"""
        assertTrue(GoogleAccountLogin.matches(url))
        for (other in listOf("http://accounts.google.com/", "https://accounts.google.com.example.org/",
                "https://accounts.google.com@evil.invalid/", "https://accounts.google.com:444/")) {
            assertFalse(GoogleAccountLogin.matches(other))
        }
        page(input)
        assertEquals("false", js(GoogleAccountLogin.script(email)))
        assertEquals("\"\"", js("identifierId.value"))
        page(input, url)
        assertEquals("true", js(GoogleAccountLogin.script()))
        assertEquals("true", js(GoogleAccountLogin.script(email)))
        assertEquals("true", js("window.updated && !password.value"))
        assertEquals("false", js(GoogleAccountLogin.script("other@example.invalid")))
        assertEquals("\"$email\"", js("identifierId.value"))
        js("identifierId.value=''; identifierId.hidden=true")
        assertEquals("false", js(GoogleAccountLogin.script(email)))
        js("identifierId.hidden=false; identifierId.type='password'")
        assertEquals("false", js(GoogleAccountLogin.script(email)))
    }


    private fun page(body: String, url: String = "https://fixture.invalid/") {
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
            view.loadDataWithBaseURL(url, """
                <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Clip - YouTube</title><body>$body<div id="ready">Visible</div></body>
            """.trimIndent(), "text/html", "UTF-8", url)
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
        js("clip.play()")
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
