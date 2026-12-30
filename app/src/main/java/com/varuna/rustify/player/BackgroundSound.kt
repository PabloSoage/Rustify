package com.varuna.rustify.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.varuna.rustify.R

/**
 * Music that nobody touched the phone for. From Android 17 the system lets it be heard only as an alarm at the hour it was set for;
 * anything else plays on **muted, without an error**, so it has to be asked about before.
 */
object BackgroundSound {
    private const val CHANNEL = "rustify_rules"
    private const val NOTE = 7_002

    /** Whether music started now would be heard. After [RustifyForegroundService.wake], which it depends on. */
    fun allowed(app: Context): Boolean {
        if (Build.VERSION.SDK_INT < 37) return true
        val manager = app.getSystemService(AudioManager::class.java)
        // Somebody else's music is there, and would be lowered for an instant.
        val ask = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .build()
        val granted = manager.requestAudioFocus(ask) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        manager.abandonAudioFocusRequest(ask)
        return granted
    }

    /** Offers [name] instead of playing it: with a touch it is allowed. */
    fun offer(app: Context, name: String, play: Intent) {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.rules), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        val touch = PendingIntent.getBroadcast(app, 0, play, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(NOTE, NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile_music).setContentTitle(app.getString(R.string.rule_play)).setContentText(name.ifEmpty { null })
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setTimeoutAfter(15 * 60_000L)
            .setContentIntent(touch).addAction(0, app.getString(R.string.rule_play), touch).build())
    }

    fun offered(app: Context) = app.getSystemService(NotificationManager::class.java).cancel(NOTE)
}
