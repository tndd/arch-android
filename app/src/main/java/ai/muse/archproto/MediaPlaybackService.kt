package ai.muse.archproto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** アートワーク画像の安全な読み込み（バイト上限・ダウンサンプリング計算）を担う純粋ヘルパー。 */
internal object ArtworkDecoder {
    const val MAX_ARTWORK_BYTES = 2 * 1024 * 1024
    const val MAX_ARTWORK_DIM_PX = 512

    fun readBoundedBytes(input: InputStream, maxBytes: Int = MAX_ARTWORK_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun computeInSampleSize(width: Int, height: Int, maxDimPx: Int = MAX_ARTWORK_DIM_PX): Int {
        if (width <= 0 || height <= 0 || maxDimPx <= 0) return 1
        var sample = 1
        while ((width / sample) > maxDimPx * 2 || (height / sample) > maxDimPx * 2) {
            sample *= 2
        }
        if ((width / sample) > maxDimPx || (height / sample) > maxDimPx) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    fun decodeBounded(input: InputStream): Bitmap? {
        val bytes = readBoundedBytes(input) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

/**
 * Foreground service hosting a platform [MediaSession],
 * and [Notification.MediaStyle] player in the notification shade / lock screen
 * so YouTube and other web audio/video keep playing reliably in the background (#39).
 */
class MediaPlaybackService : Service() {

    private var mediaSession: MediaSession? = null
    private var isForegroundActive: Boolean = false

    private var currentTitle: String = ""
    private var currentArtist: String = ""
    private var currentArtworkUrl: String = ""
    private var currentArtworkBitmap: Bitmap? = null
    private var currentPlaying: Boolean = false
    private var currentPositionMs: Long = 0L
    private var currentDurationMs: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor()
    private var detachRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
        ensureNotificationChannel()
        val session = MediaSession(this, "ArchMediaSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { commandListener?.invoke("play") }
                override fun onPause() { commandListener?.invoke("pause") }
                override fun onSkipToPrevious() { commandListener?.invoke("prev") }
                override fun onSkipToNext() { commandListener?.invoke("next") }
                override fun onRewind() { commandListener?.invoke("seek:-10") }
                override fun onFastForward() { commandListener?.invoke("seek:10") }
                override fun onSeekTo(pos: Long) { commandListener?.invoke("seekTo:${pos / 1000L}") }
                override fun onStop() {
                    commandListener?.invoke("stop")
                    stopSelfSafely()
                }
            })
            isActive = true
        }
        mediaSession = session
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE -> {
                currentTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "メディアを再生中" }
                currentArtist = intent.getStringExtra(EXTRA_ARTIST).orEmpty()
                currentPlaying = intent.getBooleanExtra(EXTRA_PLAYING, false)
                currentPositionMs = intent.getLongExtra(EXTRA_POSITION_MS, 0L)
                currentDurationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
                val newArtUrl = intent.getStringExtra(EXTRA_ARTWORK_URL).orEmpty()
                if (newArtUrl != currentArtworkUrl) {
                    currentArtworkUrl = newArtUrl
                    currentArtworkBitmap = null
                    if (newArtUrl.startsWith("https://", ignoreCase = true)) {
                        fetchArtworkAsync(newArtUrl)
                    }
                }
                val startedAsForeground = intent.getBooleanExtra(EXTRA_STARTED_FOREGROUND, false)
                if (currentPlaying) {
                    cancelScheduledDetach()
                    // 音声フォーカスは実際に音を出すWebViewに任せる。二重に要求すると再生が止まる。
                } else {
                    scheduleDelayedDetach()
                }
                updateSessionAndNotification(forceStartForeground = startedAsForeground)
            }
            ACTION_PIP_AUDIO -> commandListener?.invoke("pipAudio")
            ACTION_PIP_CLOSE -> commandListener?.invoke("pipClose")
            ACTION_TOGGLE -> commandListener?.invoke("toggle")
            ACTION_PREV -> commandListener?.invoke("prev")
            ACTION_NEXT -> commandListener?.invoke("next")
            ACTION_REWIND -> commandListener?.invoke("seek:-10")
            ACTION_FORWARD -> commandListener?.invoke("seek:10")
            ACTION_STOP -> {
                commandListener?.invoke("stop")
                stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cancelScheduledDetach()
        artExecutor.shutdownNow()
        serviceRunning = false
        isForegroundActive = false
        try {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        } catch (_: Exception) {
        }
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun cancelScheduledDetach() {
        detachRunnable?.let { mainHandler.removeCallbacks(it) }
        detachRunnable = null
    }

    /**
     * Keep the foreground service alive briefly during pauses / buffering / track changes
     * so resuming from the notification on Android 12+ never hits
     * ForegroundServiceStartNotAllowedException. Only detach after 5 minutes paused.
     */
    private fun scheduleDelayedDetach() {
        cancelScheduledDetach()
        val r = Runnable {
            detachRunnable = null
            if (!currentPlaying) {
                // 一時停止 5 分経過後は操作不能なゾンビ通知を残さず確実に停止・消去する。
                stopSelfSafely()
            }
        }
        detachRunnable = r
        mainHandler.postDelayed(r, PAUSE_DETACH_DELAY_MS)
    }

    private fun fetchArtworkAsync(urlStr: String) {
        if (artExecutor.isShutdown) return
        artExecutor.execute {
            val bytes = SafeHttpClient.getBytes(
                urlString = urlStr,
                maxBytes = ArtworkDecoder.MAX_ARTWORK_BYTES,
                connectTimeoutMs = 4_000,
                readTimeoutMs = 4_000
            )
            val bmp = bytes?.let { ArtworkDecoder.decodeBounded(java.io.ByteArrayInputStream(it)) }
            if (bmp != null) {
                mainHandler.post {
                    if (currentArtworkUrl == urlStr && serviceRunning) {
                        currentArtworkBitmap = bmp
                        updateSessionAndNotification()
                    }
                }
            }
        }
    }

    private fun stopSelfSafely() {
        cancelScheduledDetach()
        isForegroundActive = false
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "メディア再生",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "バックグラウンド再生中のメディアプレイヤー"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateSessionAndNotification(forceStartForeground: Boolean = false) {
        val session = mediaSession ?: return
        val metaBuilder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
        if (currentDurationMs > 0L) {
            metaBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, currentDurationMs)
        }
        currentArtworkBitmap?.let { art ->
            metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ART, art)
            metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
        }
        session.setMetadata(metaBuilder.build())

        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        val stateCode = if (currentPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val pbState = PlaybackState.Builder()
            .setActions(actions)
            .setState(stateCode, currentPositionMs, if (currentPlaying) 1f else 0f)
            .build()
        session.setPlaybackState(pbState)

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_previous),
            "戻る",
            actionPendingIntent(this, ACTION_PREV, 1)
        ).build()

        val playPauseAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(
                this,
                if (currentPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            ),
            if (currentPlaying) "一時停止" else "再生",
            actionPendingIntent(this, ACTION_TOGGLE, 2)
        ).build()

        val nextAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_next),
            "進む",
            actionPendingIntent(this, ACTION_NEXT, 3)
        ).build()

        val stopAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "終了",
            actionPendingIntent(this, ACTION_STOP, 4)
        ).build()

        val style = Notification.MediaStyle()
            .setMediaSession(session.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        val notifBuilder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist.ifBlank { "arch" })
            .setSmallIcon(if (currentPlaying) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
            .setContentIntent(contentPi)
            .setOngoing(currentPlaying)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(stopAction)
            .setStyle(style)
        currentArtworkBitmap?.let { notifBuilder.setLargeIcon(it) }
        val notif = notifBuilder.build()

        try {
            if (forceStartForeground || currentPlaying || !isForegroundActive) {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                isForegroundActive = true
            } else {
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            if (forceStartForeground && !isForegroundActive) {
                stopSelfSafely()
                return
            }
            try {
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "arch_media_playback"
        private const val NOTIF_ID = 4101
        private const val PAUSE_DETACH_DELAY_MS = 5L * 60L * 1000L

        const val ACTION_UPDATE = "ai.muse.archproto.media.UPDATE"
        const val ACTION_TOGGLE = "ai.muse.archproto.media.TOGGLE"
        const val ACTION_PREV = "ai.muse.archproto.media.PREV"
        const val ACTION_PIP_AUDIO = "ai.muse.archproto.media.PIP_AUDIO"
        const val ACTION_PIP_CLOSE = "ai.muse.archproto.media.PIP_CLOSE"
        const val ACTION_NEXT = "ai.muse.archproto.media.NEXT"
        const val ACTION_REWIND = "ai.muse.archproto.media.REWIND"
        const val ACTION_FORWARD = "ai.muse.archproto.media.FORWARD"
        const val ACTION_STOP = "ai.muse.archproto.media.STOP"

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ARTIST = "artist"
        private const val EXTRA_ARTWORK_URL = "artworkUrl"
        private const val EXTRA_PLAYING = "playing"
        private const val EXTRA_POSITION_MS = "positionMs"
        private const val EXTRA_DURATION_MS = "durationMs"
        private const val EXTRA_STARTED_FOREGROUND = "startedForeground"

        @Volatile
        var commandListener: ((String) -> Unit)? = null

        @Volatile
        private var serviceRunning: Boolean = false

        fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent =
            PendingIntent.getService(
                context, reqCode,
                Intent(context, MediaPlaybackService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        fun update(
            context: Context,
            title: String,
            artist: String,
            artworkUrl: String = "",
            playing: Boolean,
            positionMs: Long,
            durationMs: Long
        ) {
            if (!playing && !serviceRunning) return
            val intent = Intent(context, MediaPlaybackService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ARTIST, artist)
                putExtra(EXTRA_ARTWORK_URL, artworkUrl)
                putExtra(EXTRA_PLAYING, playing)
                putExtra(EXTRA_POSITION_MS, positionMs)
                putExtra(EXTRA_DURATION_MS, durationMs)
            }
            try {
                if (playing && !serviceRunning) {
                    intent.putExtra(EXTRA_STARTED_FOREGROUND, true)
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                try {
                    intent.putExtra(EXTRA_STARTED_FOREGROUND, true)
                    context.startForegroundService(intent)
                } catch (_: Exception) {
                }
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, MediaPlaybackService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
