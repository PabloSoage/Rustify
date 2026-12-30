package com.varuna.rustify.player

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.varuna.rustify.MainActivity
import com.varuna.rustify.R
import com.varuna.rustify.ui.AndroidAppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The music alarm on Android ([AlarmClock]). It starts the player and, forty seconds later, looks
 * whether anything was ever heard: with no network, or nothing to play, the phone's own alarm sound
 * rings instead, from a notification that does not need this process.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                when (intent.action) {
                    RING -> ring(app)
                    CHECK -> if (!prefs(app).getBoolean(HEARD, false)) sound(app)
                    STOP -> stop(app)
                    SNOOZE -> { stop(app); wake(app, System.currentTimeMillis() + SNOOZE_MS, clock = true) }
                    // The phone started, the clock or its zone changed, or the app was updated: alarms are gone or wrong.
                    else -> AlarmClock.set(prefs(app), services(app), AlarmClock.load(prefs(app)))
                }
            } catch (e: Exception) {
                Log.e("AlarmReceiver", "alarm failed", e)
                if (intent.action == RING) sound(app)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val RING = "com.varuna.rustify.alarm.RING"
        private const val CHECK = "com.varuna.rustify.alarm.CHECK"
        private const val STOP = "com.varuna.rustify.alarm.STOP"
        private const val SNOOZE = "com.varuna.rustify.alarm.SNOOZE"
        private const val HEARD = "alarm_heard"
        private const val CHANNEL = "rustify_alarm"
        private const val CHANNEL_SOUND = "rustify_alarm_sound"
        private const val NOTIFICATION = 7_001
        private const val SNOOZE_MS = 10 * 60_000L
        private const val CHECK_MS = 40_000L

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        /** The volume going up. */
        private var rising: Job? = null

        private fun prefs(app: Context) = AndroidAppPlatform(app).prefs()
        private fun services(app: Context) = com.varuna.rustify.AndroidAppServices(app)

        private fun broadcast(app: Context, action: String) = PendingIntent.getBroadcast(
            app, 0, Intent(app, AlarmReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun open(app: Context) = PendingIntent.getActivity(app, 2, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** Sets the alarm for [at], or takes it away. */
        fun schedule(app: Context, at: Long?) {
            if (at == null) app.getSystemService(AlarmManager::class.java).cancel(broadcast(app, RING)) else wake(app, at, clock = true)
        }

        private fun wake(app: Context, at: Long, clock: Boolean) {
            val manager = app.getSystemService(AlarmManager::class.java)
            // As an alarm clock: on time in Doze, shown by the system, and allowed to start playing.
            if (clock) manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, open(app)), broadcast(app, RING))
            else manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, broadcast(app, CHECK))
        }

        private suspend fun ring(app: Context) {
            val prefs = prefs(app)
            val alarm = AlarmClock.load(prefs)
            prefs.putBoolean(HEARD, false)
            // First of all, in case nothing after this works.
            wake(app, System.currentTimeMillis() + CHECK_MS, clock = false)
            AlarmClock.again(prefs, services(app))
            notify(app, CHANNEL, sounds = false)
            RustifyForegroundService.wake(app)
            val player = AudioPlayerService.getInstance(app)
            if (!BackgroundSound.allowed(app)) player.soundAsAlarm(true)
            rise(app, player, alarm.volume)
            AlarmClock.ring(player, alarm)
        }

        /** From low to [percent] in half a minute, and notes that something was heard. */
        private fun rise(app: Context, player: AudioPlayerService, percent: Int) {
            rising?.cancel()
            rising = scope.launch {
                val audio = app.getSystemService(AudioManager::class.java)
                val stream = player.stream
                val top = (audio.getStreamMaxVolume(stream) * percent / 100).coerceAtLeast(1)
                val from = (top / 4).coerceAtLeast(1)
                audio.setStreamVolume(stream, from, 0)
                withTimeoutOrNull(CHECK_MS) { player.state.first { it.isPlaying && !it.isBuffering && it.positionMs > 0 } } ?: return@launch
                prefs(app).putBoolean(HEARD, true)
                for (volume in from + 1..top) {
                    delay(30_000L / (top - from))
                    // Somebody is at the volume keys: theirs is the last word.
                    if (audio.getStreamVolume(stream) != volume - 1) return@launch
                    audio.setStreamVolume(stream, volume, 0)
                }
            }
        }

        private fun stop(app: Context) {
            rising?.cancel()
            app.getSystemService(AlarmManager::class.java).cancel(broadcast(app, CHECK))
            app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
            val player = AudioPlayerService.getInstance(app)
            if (player.state.value.isPlaying) player.togglePlayPause()
            player.soundAsAlarm(false)
        }

        /** The phone's own alarm, until it is answered. */
        private fun sound(app: Context) = notify(app, CHANNEL_SOUND, sounds = true)

        private fun notify(app: Context, channel: String, sounds: Boolean) {
            val manager = app.getSystemService(NotificationManager::class.java)
            val name = app.getString(R.string.alarm)
            manager.createNotificationChannel(NotificationChannel(channel, name, NotificationManager.IMPORTANCE_HIGH).apply {
                if (sounds) setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                ) else setSound(null, null)
                enableVibration(sounds)
            })
            val notification = NotificationCompat.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_tile_music)
                .setContentTitle(name)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(open(app))
                .setDeleteIntent(if (sounds) broadcast(app, STOP) else null)
                .addAction(0, app.getString(R.string.alarm_snooze), broadcast(app, SNOOZE))
                .addAction(0, app.getString(R.string.alarm_stop), broadcast(app, STOP))
                .build()
            // Again and again, not once.
            if (sounds) notification.flags = notification.flags or android.app.Notification.FLAG_INSISTENT
            manager.notify(NOTIFICATION, notification)
        }
    }
}
