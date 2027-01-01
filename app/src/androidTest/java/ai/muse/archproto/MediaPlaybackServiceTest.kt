package ai.muse.archproto

import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Test

class MediaPlaybackServiceTest {
    @Before fun resetState() = resetAppState()

    @Test fun rapidSwitch_keepsLatestPlaybackAndStopsCleanly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val notifications = context.getSystemService(NotificationManager::class.java)
        fun awaitPlayback(title: String?) {
            val deadline = SystemClock.elapsedRealtime() + 8000
            do {
                val active = notifications.activeNotifications.firstOrNull {
                    it.notification.channelId == "arch_media_playback"
                }
                if (title == null && active == null) return
                if (title != null && active?.notification?.extras?.getCharSequence("android.title") == title &&
                    active.notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE != 0
                ) return
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            throw AssertionError("再生通知が期待した状態になりませんでした $title")
        }
        // OS がタイムアウトを再現しない端末でも、停止と競合する起動方法への逆戻りを検知する。
        val caller = object : ContextWrapper(activity) {
            override fun startForegroundService(service: Intent): Nothing =
                throw AssertionError("動画切替中に昇格期限付きの起動を要求しました")
        }
        fun play(title: String) = MediaPlaybackService.update(caller, title, "", "", true, 0, 10000)
        try {
            instrumentation.runOnMainSync {
                repeat(4) {
                    play("前の動画")
                    MediaPlaybackService.stop(activity)
                }
                play("次の動画")
            }
            awaitPlayback("次の動画")
            MediaPlaybackService.stop(activity)
            awaitPlayback(null)
        } finally {
            MediaPlaybackService.stop(activity)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun pauseBeforeServiceCreation_isNotDropped() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val notifications = context.getSystemService(NotificationManager::class.java)
        fun toggleLabel() = notifications.activeNotifications
            .firstOrNull { it.notification.channelId == "arch_media_playback" }
            ?.notification?.actions?.getOrNull(1)?.title?.toString()
        try {
            // 同じメインスレッド処理内なので、2件目の時点でサービスはまだ生成されていない。
            instrumentation.runOnMainSync {
                MediaPlaybackService.update(activity, "動画", "", "", true, 0, 10000)
                MediaPlaybackService.update(activity, "動画", "", "", false, 1000, 10000)
            }
            val deadline = SystemClock.elapsedRealtime() + 8000
            while (toggleLabel() != "再生" && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            org.junit.Assert.assertEquals("一時停止の更新が通知に反映されていません", "再生", toggleLabel())
        } finally {
            MediaPlaybackService.stop(activity)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
