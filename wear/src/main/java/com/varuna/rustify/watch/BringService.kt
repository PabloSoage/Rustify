package com.varuna.rustify.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Brings the songs asked for from the phone, one after another, the screen on or off. */
class BringService : Service() {
    enum class State { IDLE, RUNNING, PHONE_FAR, FULL }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, 2, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive != true) job = scope.launch {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rustify:bring").apply { acquire(MOST_MS) }
            _state.value = State.RUNNING
            _state.value = bringAll()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun bringAll(): State {
        val app = WatchApplication.of(this)
        var tries = 0
        while (true) {
            val next = app.music.kept.value.missing.firstOrNull() ?: return State.IDLE
            if (filesDir.usableSpace < ROOM_LEFT) return State.FULL
            // Said to be here and it is not: it could not be written.
            if (app.phone.bring(next) && next != app.music.kept.value.missing.firstOrNull()) tries = 0
            else if (++tries >= 3) return State.PHONE_FAR
            else delay(5_000)
        }
    }

    private fun notice(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("bring", getString(R.string.bringing), NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "bring").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(getString(R.string.bringing))
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).build()
    }

    /** Android's own limit for this kind of service. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        awake?.takeIf { it.isHeld }?.release()
        if (_state.value == State.RUNNING) _state.value = State.IDLE
        super.onDestroy()
    }

    companion object {
        private const val STOP = "stop"
        private const val MOST_MS = 3 * 3_600_000L

        /** The watch needs some for itself. */
        private const val ROOM_LEFT = 400L shl 20

        private val _state = MutableStateFlow(State.IDLE)
        val state: StateFlow<State> = _state.asStateFlow()

        fun start(context: Context) { context.startForegroundService(Intent(context, BringService::class.java)) }
        fun stop(context: Context) { context.stopService(Intent(context, BringService::class.java)) }
    }
}
