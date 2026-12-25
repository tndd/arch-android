package ai.muse.archproto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * Foreground service hosting a platform [MediaSession] and [Notification.MediaStyle]
 * mini-player in the notification shade / lock screen so YouTube and other web
 * audio/video keep playing smoothly when the app is backgrounded.
 */
class MediaPlaybackService : Service() {

    private var mediaSession: MediaSession? = null
    private var currentTitle: String = ""
    private var currentArtist: String = ""
    private var currentPlaying: Boolean = false
    private var currentPositionMs: Long = 0L
    private var currentDurationMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
        ensureNotificationChannel()
        val session = MediaSession(this, "ArchMediaSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { commandListener?.invoke("play") }
                override fun onPause() { commandListener?.invoke("pause") }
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
                updateSessionAndNotification()
            }
            ACTION_TOGGLE -> commandListener?.invoke("toggle")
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
        serviceRunning = false
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun stopSelfSafely() {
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
            description = "バックグラウンド再生中の簡易プレイヤー"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateSessionAndNotification() {
        val session = mediaSession ?: return
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
            .apply {
                if (currentDurationMs > 0L) {
                    putLong(MediaMetadata.METADATA_KEY_DURATION, currentDurationMs)
                }
            }
            .build()
        session.setMetadata(meta)

        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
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

        fun actionPi(action: String, reqCode: Int): PendingIntent =
            PendingIntent.getService(
                this, reqCode,
                Intent(this, MediaPlaybackService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val rewAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_rew),
            "10秒戻る",
            actionPi(ACTION_REWIND, 1)
        ).build()

        val playPauseAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(
                this,
                if (currentPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            ),
            if (currentPlaying) "一時停止" else "再生",
            actionPi(ACTION_TOGGLE, 2)
        ).build()

        val fwdAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_ff),
            "10秒進む",
            actionPi(ACTION_FORWARD, 3)
        ).build()

        val stopAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "終了",
            actionPi(ACTION_STOP, 4)
        ).build()

        val style = Notification.MediaStyle()
            .setMediaSession(session.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist.ifBlank { "arch" })
            .setSmallIcon(if (currentPlaying) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
            .setContentIntent(contentPi)
            .setOngoing(currentPlaying)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(rewAction)
            .addAction(playPauseAction)
            .addAction(fwdAction)
            .addAction(stopAction)
            .setStyle(style)
            .build()

        try {
            if (currentPlaying) {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIF_ID, notif)
                }
            } else {
                // Keep the paused media notification visible for easy resume,
                // but detach the foreground priority lock to save power.
                stopForeground(STOP_FOREGROUND_DETACH)
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            // Best-effort: never crash if foreground start is restricted by OS policy.
        }
    }

    companion object {
        private const val CHANNEL_ID = "arch_media_playback"
        private const val NOTIF_ID = 4101

        private const val ACTION_UPDATE = "ai.muse.archproto.media.UPDATE"
        private const val ACTION_TOGGLE = "ai.muse.archproto.media.TOGGLE"
        private const val ACTION_REWIND = "ai.muse.archproto.media.REWIND"
        private const val ACTION_FORWARD = "ai.muse.archproto.media.FORWARD"
        private const val ACTION_STOP = "ai.muse.archproto.media.STOP"

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ARTIST = "artist"
        private const val EXTRA_PLAYING = "playing"
        private const val EXTRA_POSITION_MS = "positionMs"
        private const val EXTRA_DURATION_MS = "durationMs"

        @Volatile
        var commandListener: ((String) -> Unit)? = null

        @Volatile
        private var serviceRunning: Boolean = false

        fun update(
            context: Context,
            title: String,
            artist: String,
            playing: Boolean,
            positionMs: Long,
            durationMs: Long
        ) {
            if (!playing && !serviceRunning) return
            val intent = Intent(context, MediaPlaybackService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ARTIST, artist)
                putExtra(EXTRA_PLAYING, playing)
                putExtra(EXTRA_POSITION_MS, positionMs)
                putExtra(EXTRA_DURATION_MS, durationMs)
            }
            try {
                if (playing) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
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
