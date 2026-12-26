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
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Foreground service hosting a platform [MediaSession], [AudioFocusRequest],
 * and [Notification.MediaStyle] player in the notification shade / lock screen
 * so YouTube and other web audio/video keep playing reliably in the background (#39).
 */
class MediaPlaybackService : Service() {

    private var mediaSession: MediaSession? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var pausedByTransientLoss: Boolean = false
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

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                pausedByTransientLoss = false
                commandListener?.invoke("pause")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (currentPlaying) {
                    pausedByTransientLoss = true
                    commandListener?.invoke("pause")
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByTransientLoss) {
                    pausedByTransientLoss = false
                    commandListener?.invoke("play")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
        audioManager = getSystemService(AudioManager::class.java)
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
                    if (newArtUrl.startsWith("https://") || newArtUrl.startsWith("http://")) {
                        fetchArtworkAsync(newArtUrl)
                    }
                }
                if (currentPlaying) {
                    cancelScheduledDetach()
                    requestAudioFocus()
                } else {
                    scheduleDelayedDetach()
                }
                updateSessionAndNotification()
            }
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
        abandonAudioFocus()
        artExecutor.shutdownNow()
        serviceRunning = false
        isForegroundActive = false
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
            .build()
            .also { audioFocusRequest = it }
        try {
            am.requestAudioFocus(req)
        } catch (_: Exception) {
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        val req = audioFocusRequest ?: return
        try {
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
        audioFocusRequest = null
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
            if (!currentPlaying && isForegroundActive) {
                try {
                    stopForeground(STOP_FOREGROUND_DETACH)
                    isForegroundActive = false
                } catch (_: Exception) {
                }
                abandonAudioFocus()
            }
        }
        detachRunnable = r
        mainHandler.postDelayed(r, PAUSE_DETACH_DELAY_MS)
    }

    private fun fetchArtworkAsync(urlStr: String) {
        if (artExecutor.isShutdown) return
        artExecutor.execute {
            var conn: HttpURLConnection? = null
            val bmp = try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }
                } else null
            } catch (_: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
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
        abandonAudioFocus()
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

    private fun updateSessionAndNotification() {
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
            if (currentPlaying || !isForegroundActive) {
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
            // Best-effort: fallback to standard notification if foreground elevation is restricted.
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
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                try {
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
