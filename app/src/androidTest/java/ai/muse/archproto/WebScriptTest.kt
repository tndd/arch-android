package ai.muse.archproto

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** A visible WebView with no automatic injection or network access. */
class WebScriptTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var view: WebView

    @Before fun resetState() = resetAppState()

    private fun page(body: String, baseUrl: String = "https://fixture.invalid/") {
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
            view.loadDataWithBaseURL(baseUrl, """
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
    fun shortsSequence_dropsOnlyAdEntries() {
        page("""
            <script>
              // 通信はせず、ショートの次の動画一覧と同じ形の応答を返す。
              const entry=(id,extra)=>({command:{reelWatchEndpoint:Object.assign({videoId:id},extra)}});
              window.sequence=JSON.stringify({entries:[
                entry('first'),
                entry('ad',{adClientParams:{isAd:true}}),
                entry('notAd',{adClientParams:{isAd:false}}),
                entry('last')
              ]});
              window.fetch=()=>Promise.resolve(
                new Response(sequence,{headers:{'content-type':'application/json'}}));
              window.ids=list=>list.map(e=>e.command.reelWatchEndpoint.videoId).join();
            </script>
        """)
        js(AdBlocker.youtubeAdBlockScript)
        js("""
            fetch(new Request('https://m.youtube.com/youtubei/v1/reel/reel_watch_sequence?prettyPrint=false'))
              .then(r=>r.json()).then(d=>window.fetched=ids(d.entries));
        """)
        await("window.fetched==='first,notAd,last'")
        // 別の応答に包まれて届く場合は JSON.parse の側で取り除く。
        assertEquals(
            "\"first,notAd,last\"",
            js("ids(JSON.parse('{\"reelWatchSequenceResponse\":'+sequence+'}').reelWatchSequenceResponse.entries)")
        )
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

    private fun mediaPage() {
        page("""
            <video id="first" playsinline style="width:80vw;height:40vh"></video>
            <video id="second" playsinline style="width:80vw;height:40vh"></video>
            <script>
              const canvas=document.createElement('canvas');
              canvas.width=180;canvas.height=320;
              const ctx=canvas.getContext('2d');
              first.srcObject=second.srcObject=canvas.captureStream(10);
              setInterval(()=>ctx.fillRect(0,0,180,320),80);
              window.reports=[];
              window.ArchMediaBridge={onMediaState(...state){reports.push(state)}};
            </script>
        """)
        js(MediaBridge.script)
        js("first.play()")
        await("first.currentTime>0 && reports.some(r=>r[7]===180)")
    }

    @Test
    fun backgroundResume_cancelsOldVideoOnSwitchAndForeground() {
        mediaPage()
        js("""
            window.oldVideo=first;
            window.oldPlays=0;
            const play=oldVideo.play.bind(oldVideo);
            oldVideo.play=()=>{oldPlays++;return play()};
            window.__archSetAppBackgrounded(true);
            first.addEventListener('pause',()=>{
              oldVideo.remove();
              second.play();
              window.__archSetAppBackgrounded(false);
            },{once:true});
            first.pause();
        """)
        await("second.currentTime>1 && !second.paused")
        assertEquals("0", js("oldPlays"))
    }

    @Test
    fun foreground_cancelsPendingResumeWithVideoStillAttached() {
        mediaPage()
        js("""
            window.__archSetAppBackgrounded(true);
            first.addEventListener('pause',()=>window.__archSetAppBackgrounded(false),{once:true});
            first.pause();
        """)
        await("first.paused")
        SystemClock.sleep(350)
        assertEquals("true", js("first.paused"))
    }

    @Test
    fun pipResume_stopsAfterThreeRetries() {
        mediaPage()
        js("""
            window.__archSetPipMode(true);
            window.resumes=0;
            first.addEventListener('playing',()=>{
              resumes++;
              if(resumes<=3) first.pause();
            });
            first.pause();
        """)
        await("resumes>=3")
        // 最長の再試行間隔を過ぎても、新たな再生要求がないことを確認する。
        SystemClock.sleep(1000)
        assertEquals("3", js("resumes"))
        assertEquals("true", js("first.paused"))
    }

    @Test
    fun pipEntry_rechecksCandidateAndDoesNotReplaceLostTarget() {
        mediaPage()
        assertEquals("false", js("""
            window.__archPreparePipEnter();
            first.style.display='none';
            window.__archSetPipMode(true);
            document.documentElement.classList.contains('arch-pip-active')
        """))
        js("first.style.display='block';second.play()")
        await("second.currentTime>0")
        js("window.__archSetPipMode(true)")
        await("second.classList.contains('arch-pip-video')")
        js("second.remove()")
        await("!document.documentElement.classList.contains('arch-pip-active')")
        assertEquals("false", js("first.classList.contains('arch-pip-video')"))
    }

    @Test
    fun shortsPip_requiresVisibleMainPlayerOnShortsPage() {
        page("""
            <style>body{margin:0} video{width:100vw;height:90vh}</style>
            <video id="clip" muted playsinline disablepictureinpicture></video>
            <script>
              window.reports=[];
              window.ArchMediaBridge={onMediaState(...state){reports.push(state)}};
              const canvas=document.createElement('canvas');
              canvas.width=180;canvas.height=320;
              const ctx=canvas.getContext('2d');
              clip.srcObject=canvas.captureStream(10);
              setInterval(()=>ctx.fillRect(0,0,180,320),100);
            </script>
        """, "https://m.youtube.com/")
        js(MediaBridge.script)
        js("clip.play()")
        await("clip.currentTime>0 && reports.length>0")
        fun checkWidth(expected: Int, change: String) {
            js(change)
            await("reports.length>0 && reports[reports.length-1][7]===$expected")
        }
        checkWidth(0, "clip.muted=false")
        checkWidth(180, "history.pushState({},'', '/shorts/example')")
        checkWidth(180, "clip.muted=true")
        checkWidth(0, "clip.style.opacity='0'")
        checkWidth(180, "clip.style.cssText=''")
        checkWidth(0, "clip.style.cssText='transform:translateY(110vh)'")
        checkWidth(180, "clip.style.cssText=''")
        checkWidth(0, "clip.style.cssText='height:20vh;margin-top:40vh'")
        checkWidth(180, "clip.style.cssText=''")
        checkWidth(0, "clip.pause()")
        js("clip.play()")
        await("!clip.paused && clip.readyState>=2")
        checkWidth(180, "history.replaceState({},'', '/shorts/next')")
        checkWidth(0, "history.pushState({},'', '/watch?v=example')")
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

    private fun startMainActivityWithPlayingVideo(): MainActivity {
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
        awaitMain { activity.webViewManager.pipMedia.canEnterPip() }
        awaitMain { activity.buildPipParams().sourceRectHint?.let { it.width() > 0 && it.height() in 1 until view.height } == true }
        return activity
    }

    private fun videoInPip(): MainActivity {
        val activity = startMainActivityWithPlayingVideo()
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

    @Test
    fun mediaBridge_keepsMainVideoDuringIframePlayback() {
        val activity = startMainActivityWithPlayingVideo()
        // 先頭にオフスクリーンの再生中動画、および非表示動画を含む iframe を追加しても PiP 適格を維持する。
        js("""
            const hidden=document.createElement('video');
            hidden.id='hiddenClip';
            hidden.muted=true;
            hidden.playsInline=true;
            hidden.style.cssText='position:fixed;top:200vh;width:160px;height:90px';
            hidden.srcObject=clip.srcObject;
            document.body.insertBefore(hidden, clip);
            hidden.play();

            const frame=document.createElement('iframe');
            frame.id='adFrame';
            frame.srcdoc='<!doctype html><body style="margin:0"><video playsinline style="width:100vw;height:100vh"></video></body>';
            frame.onload=()=>{
              const ad=frame.contentDocument.querySelector('video');
              const adCanvas=document.createElement('canvas');
              adCanvas.width=180;adCanvas.height=320;
              const adCtx=adCanvas.getContext('2d');
              ad.srcObject=adCanvas.captureStream(10);
              setInterval(()=>adCtx.fillRect(0,0,180,320),80);
              ad.play();
            };
            document.body.appendChild(frame);
        """)
        await("!hiddenClip.paused && frame.contentWindow.__archMediaBridgeInstalled && " +
            "frame.contentDocument.querySelector('video').currentTime>0.4")
        instrumentation.runOnMainSync {
            assertTrue(activity.webViewManager.pipMedia.canEnterPip())
            assertEquals(178 to 100, activity.webViewManager.pipMedia.activeVideoAspectRatioPair())
        }
        js("frame.contentDocument.querySelector('video').pause()")
        await("frame.contentDocument.querySelector('video').paused && clip.currentTime>1")
        instrumentation.runOnMainSync { assertTrue(activity.webViewManager.pipMedia.canEnterPip()) }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            instrumentation.runOnMainSync {
                assertTrue(activity.buildPipParams().isAutoEnterEnabled)
            }
        }
    }

    private fun playOtherTab(activity: MainActivity) {
        instrumentation.runOnMainSync {
            val other = TabData(activity.state.newId(), "https://fixture.invalid/other", "Other")
            (activity.application as OfflineApplication).serve(other.id, other.url, other.title)
            activity.space.tabs += other
            activity.selectTab(other)
            view = activity.webView
        }
        await("document.title==='Other' && !!window.__archMediaBridgeInstalled")
        js("""
            document.body.innerHTML='<video id="otherClip" playsinline style="width:60vw;height:60vh"></video>';
            const source=document.createElement('canvas');
            source.width=180;source.height=320;
            const painter=source.getContext('2d');
            otherClip.srcObject=source.captureStream(10);
            setInterval(()=>painter.fillRect(0,0,180,320),80);
            otherClip.play();
        """)
        await("otherClip.currentTime>0")
        awaitMain { activity.webViewManager.pipMedia.canEnterPip() &&
            activity.webViewManager.pipMedia.activeVideoAspectRatioPair().first < 100 }
    }

    @Test
    fun pipLayout_restoresOriginalViewAfterMediaOwnerChanges() {
        val activity = startMainActivityWithPlayingVideo()
        val original = view
        // OS の遷移と独立に、表示開始と解除の間で通知の再生元を変更する。
        lateinit var stopOriginal: () -> Unit
        instrumentation.runOnMainSync {
            activity.webViewManager.setPipVideoPresentation(true)
            stopOriginal = checkNotNull(activity.webViewManager.pipMedia.pipStopAction())
        }
        await("clip.classList.contains('arch-pip-video')")
        playOtherTab(activity)
        instrumentation.runOnMainSync { activity.webViewManager.setPipVideoPresentation(false) }
        assertEquals("true", js("!otherClip.paused && !document.getElementById('arch-pip-style')"))
        instrumentation.runOnMainSync { stopOriginal() }
        val other = view
        view = original
        await("clip.paused")
        await("!clip.classList.contains('arch-pip-video') && !document.getElementById('arch-pip-style')")
        view = other
        val position = js("otherClip.currentTime").toDouble()
        await("!otherClip.paused && otherClip.currentTime > " + (position + 0.3))
        instrumentation.runOnMainSync { assertTrue(activity.webViewManager.pipMedia.canEnterPip()) }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 31)
    @Test
    fun pipRecoversAfterTabSwitchAndCommandBar() {
        val activity = startMainActivityWithPlayingVideo()
        lateinit var videoTab: TabData
        instrumentation.runOnMainSync {
            videoTab = activity.space.activeTab()!!
            assertTrue(activity.buildPipParams().isAutoEnterEnabled)
            activity.showCommandBar(autoFocus = false)
            assertFalse(activity.webViewManager.pipMedia.canEnterPip())
            assertFalse(activity.buildPipParams().isAutoEnterEnabled)
            activity.hideCommandBar()
        }
        awaitMain { activity.webViewManager.pipMedia.canEnterPip() && activity.buildPipParams().isAutoEnterEnabled }

        // 別タブへ移って別メディアを再生・停止し、動画タブへ戻っても PiP 可否と自動移行が回復する。
        playOtherTab(activity)
        js("otherClip.pause()")
        await("otherClip.paused")
        awaitMain { !activity.webViewManager.pipMedia.canEnterPip() && !activity.buildPipParams().isAutoEnterEnabled }
        instrumentation.runOnMainSync {
            activity.selectTab(videoTab)
            view = activity.webView
        }
        awaitMain { activity.webViewManager.pipMedia.canEnterPip() && activity.buildPipParams().isAutoEnterEnabled }
        instrumentation.runOnMainSync { assertTrue(activity.enterPipModeIfVideoPlaying()) }
        awaitMain { activity.isInPictureInPictureMode }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 31)
    @Test
    fun pipReentersRepeatedlyViaHomeKey() {
        val activity = startMainActivityWithPlayingVideo()
        val context = instrumentation.targetContext
        val bringToFront = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        repeat(3) { round ->
            awaitMain { activity.webViewManager.pipMedia.canEnterPip() && activity.buildPipParams().isAutoEnterEnabled }
            if (round == 2) {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else {
                instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
            }
            awaitMain { activity.isInPictureInPictureMode }
            await("document.documentElement.classList.contains('arch-pip-active')")
            val position = js("clip.currentTime").toDouble()
            await("!clip.paused && clip.currentTime > " + (position + 0.3))
            context.startActivity(bringToFront)
            awaitMain { !activity.isInPictureInPictureMode && activity.webView.isShown }
            await("!document.documentElement.classList.contains('arch-pip-active') && !clip.paused")
            // OS の PiP 解除アニメーション (exiting-pip) 完了を待ってから次の離脱を行う。
            SystemClock.sleep(800)
        }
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
        // 通常ページの下半分に目印を置く。PiP 中は動画の背後に隠れる。
        js("""clip.insertAdjacentHTML('afterend',
            '<div style="position:fixed;bottom:0;width:100%;height:40vh;background:cyan"></div>')""")
        val device = UiDevice.getInstance(instrumentation)
        val bounds = Rect()
        awaitMain {
            val pip = instrumentation.uiAutomation.windows.firstOrNull { it.isInPictureInPictureMode }
            pip?.getBoundsInScreen(bounds)
            !bounds.isEmpty && bounds.width() < device.displayWidth
        }
        // 画面の下端はナビゲーション領域。中央下の OS の削除先へドラッグする。
        device.waitForIdle()
        val x = device.displayWidth / 2
        val y = device.displayHeight - (64 * view.resources.displayMetrics.density).toInt()
        device.executeShellCommand("input swipe ${bounds.centerX()} ${bounds.centerY()} $x $y 450")
        awaitMain { !activity.isInPictureInPictureMode && !activity.webViewManager.pipMedia.isBackgroundMediaPlaying() }
        await("clip.paused")

        val context = instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!)
        awaitMain { view.hasWindowFocus() && view.isShown }
        await("clip.paused && !document.documentElement.classList.contains('arch-pip-active')")
        // DOM が復元されても古い描画や覆いが残ることがあるため、画面上の色を確認する。
        instrumentation.runOnMainSync { assertTrue(view.getGlobalVisibleRect(bounds)) }
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            val screen = instrumentation.uiAutomation.takeScreenshot() ?: continue
            val pixel = screen.getPixel(bounds.centerX(), bounds.bottom - bounds.height() / 5)
            screen.recycle()
            if (Color.green(pixel) > Color.red(pixel) + 60 && Color.blue(pixel) > Color.red(pixel) + 60) return
            SystemClock.sleep(80)
        }
        fail("Normal page did not become visible after PiP dismissal")
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test
    fun pipCloseStopsPlayback() {
        val activity = videoInPip()
        instrumentation.runOnMainSync { activity.buildPipParams().closeAction!!.actionIntent.send() }
        awaitMain { activity.isDestroyed && MediaPlaybackService.commandListener == null }
    }

    @Test
    fun evictedTab_reacquiresDocumentStartMediaScript() {
        val activity = startMainActivityWithPlayingVideo()
        lateinit var firstTab: TabData
        instrumentation.runOnMainSync {
            val app = activity.application as OfflineApplication
            firstTab = TabData(activity.state.newId(), "https://fixture.invalid/evict-first", "EvictFirst")
            app.serve(
                firstTab.id,
                firstTab.url,
                firstTab.title,
                "<script>window.__hadBridgeAtParse = !!window.__archMediaBridgeInstalled;</script>"
            )
            activity.space.tabs += firstTab
            activity.selectTab(firstTab)
            // LRU 上限(8)を超えるタブを開いて firstTab の WebView を追い出す。
            repeat(9) { i ->
                val t = TabData(activity.state.newId(), "https://fixture.invalid/evict-$i", "Evict$i")
                app.serve(t.id, t.url, t.title)
                activity.space.tabs += t
                activity.selectTab(t)
            }
            assertFalse(activity.webViewPool.containsKey(firstTab.id))
            activity.selectTab(firstTab)
            view = activity.webView
        }
        await("document.title==='EvictFirst' && window.__hadBridgeAtParse === true")
    }

    @Test
    fun pipExitBeforeStop_masksRestoreAndIgnoresOffscreenDraw() {
        val activity = startMainActivityWithPlayingVideo()
        val archView = view as ArchWebView
        instrumentation.runOnMainSync {
            activity.webViewManager.onActivityPause()
            activity.webViewManager.onPipModeChanged(
                isInPip = true,
                isChangingConfigurations = false,
                hasFullscreenView = false
            )
        }
        await("clip.classList.contains('arch-pip-video')")
        // OS によっては PiP 終了通知が onStop より先に届く。
        instrumentation.runOnMainSync {
            activity.webViewManager.onPipModeChanged(
                isInPip = false,
                isChangingConfigurations = false,
                hasFullscreenView = false
            )
            activity.webViewManager.onActivityStop(isChangingConfigurations = false)
            assertTrue(archView.isRestoringAfterPip)
            assertFalse(archView.isPipTransformed)
            // オフスクリーンのスナップショット描画で覆いの解除処理が進まないこと。
            val offscreen = Bitmap.createBitmap(64, 64, Bitmap.Config.RGB_565)
            archView.draw(Canvas(offscreen))
            offscreen.recycle()
            assertTrue(archView.isRestoringAfterPip)
        }
        await("clip.paused && !clip.classList.contains('arch-pip-video')")
        instrumentation.runOnMainSync {
            activity.webViewManager.pipMedia.onActivityStart()
            activity.webViewManager.onActivityResume()
            archView.invalidate()
        }
        awaitMain { !archView.isRestoringAfterPip }
    }

    @Test
    fun delayedStop_cancelsResumeOnGuardedOriginalVideo() {
        val activity = startMainActivityWithPlayingVideo()
        lateinit var stopOriginal: () -> Unit
        instrumentation.runOnMainSync {
            activity.webViewManager.pipMedia.preparePipEnter()
            stopOriginal = checkNotNull(activity.webViewManager.pipMedia.pipStopAction())
        }
        js("""
            (() => {
              window.__archSetAppBackgrounded(true);
              const clip2=document.createElement('video');
              clip2.id='clip2';
              clip2.playsInline=true;
              clip2.style.cssText='position:fixed;top:0;left:0;width:60vw;height:40vh';
              const c=document.createElement('canvas');
              c.width=320;c.height=180;
              const painter=c.getContext('2d');
              clip2.srcObject=c.captureStream(10);
              setInterval(()=>painter.fillRect(0,0,320,180),80);
              document.body.appendChild(clip2);
              clip2.play();
              clip.style.cssText='position:fixed;left:-2000px;top:0;width:10px;height:10px';
            })();
        """)
        await("clip2.currentTime>0 && !clip.paused")
        instrumentation.runOnMainSync { stopOriginal() }
        await("clip.paused")
        SystemClock.sleep(300)
        assertEquals("true", js("clip.paused && !clip2.paused"))
    }
}
