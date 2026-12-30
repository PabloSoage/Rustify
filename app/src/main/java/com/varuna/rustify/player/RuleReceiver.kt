package com.varuna.rustify.player

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.varuna.rustify.AndroidAppServices
import com.varuna.rustify.bridge.AndroidLocalMusicScanner
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ui.AndroidAppPlatform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What starts a [Rules.Rule] with nobody looking: its hour, or its car or loudspeaker being connected. */
open class RuleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val prefs = AndroidAppPlatform(app).prefs()
        // Most phones have none, and headphones come and go all day.
        val rules = Rules.load(prefs)
        if (rules.none { it.on }) return
        val touched = intent.getStringExtra(TOUCHED)?.let { id -> rules.firstOrNull { it.id == id } }
        val device = if (intent.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) null else {
            if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
            val name = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.let { nameOf(app, it) } ?: return
            if (rules.none { it.on && it.device == name }) return
            name
        }
        val pending = goAsync()
        scope.launch {
            // The system gives a receiver ten seconds; what was started goes on without it.
            val work = launch {
                try {
                    val services = AndroidAppServices(app)
                    if (device == null && intent.action != WAKE && touched == null) return@launch Rules.set(prefs, services, rules)
                    val player = AudioPlayerService.getInstance(app)
                    if (SpotifyRepository.instance == null) SpotifyRepository(AndroidAppPlatform(app), AndroidLocalMusicScanner(app))
                    Rules.ready(player, AndroidAppPlatform(app))
                    RustifyForegroundService.wake(app)
                    when {
                        touched != null -> { BackgroundSound.offered(app); touched.what.play(player) }
                        device == null -> {
                            if (!BackgroundSound.allowed(app)) player.soundAsAlarm(true)
                            Rules.wake(prefs, services, player)
                        }
                        else -> {
                            delay(DisconnectResume.SETTLE_MS)
                            Rules.connected(prefs, player, device) { what ->
                                if (what.pause || BackgroundSound.allowed(app)) what.play(player)
                                else Rules.list.firstOrNull { it.device == device && it.what == what }?.let { rule ->
                                    BackgroundSound.offer(app, what.name, Intent(app, RuleReceiver::class.java).putExtra(TOUCHED, rule.id))
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("RuleReceiver", "a rule could not be done", e)
                }
            }
            withTimeoutOrNull(9_000) { work.join() }
            pending.finish()
        }
    }

    companion object {
        /** The rule whose offer was touched. */
        private const val TOUCHED = "rule"
        private const val WAKE = "com.varuna.rustify.rules.WAKE"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        fun schedule(app: Context, at: Long?) {
            val manager = app.getSystemService(AlarmManager::class.java)
            val intent = PendingIntent.getBroadcast(app, 0, Intent(app, RuleReceiver::class.java).setAction(WAKE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            when {
                at == null -> manager.cancel(intent)
                // Exact, and so allowed to start playing.
                Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms() -> manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                else -> manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }
    }
}

/** The door Bluetooth's messages come in by, which are not the system's own: nothing else gets through it. */
class RuleDeviceReceiver : RuleReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) super.onReceive(context, intent)
    }
}

private fun allowed(context: Context) = Build.VERSION.SDK_INT < 31 ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission") // [allowed] is that check.
private fun nameOf(context: Context, device: BluetoothDevice): String? = if (allowed(context)) device.name?.ifBlank { null } else null

/** The names of what this phone is paired with. */
@SuppressLint("MissingPermission")
@Composable
fun rememberBluetoothDevices(): (suspend () -> List<String>)? {
    val context = LocalContext.current.applicationContext
    val adapter = remember { context.getSystemService(BluetoothManager::class.java)?.adapter } ?: return null
    val answers = remember { arrayOfNulls<CompletableDeferred<Unit>>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answers[0]?.complete(Unit) }
    return remember(launcher) {
        suspend {
            if (!allowed(context)) {
                val answer = CompletableDeferred<Unit>().also { answers[0] = it }
                launcher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                answer.await()
            }
            if (allowed(context)) adapter.bondedDevices.orEmpty().mapNotNull { nameOf(context, it) }.distinct().sorted() else emptyList()
        }
    }
}
