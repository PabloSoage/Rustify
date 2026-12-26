package com.varuna.rustify.player

import android.content.Context
import android.hardware.input.InputManager
import android.hardware.lights.Light
import android.hardware.lights.LightState
import android.hardware.lights.LightsManager
import android.hardware.lights.LightsRequest
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.ui.Lights
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The lights of what is plugged into the phone (keyboards and controllers, Android 12 on), and the
 * music for the core's: here the player is Android's, so the core has to be given what it plays.
 */
class DeviceLights(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun show(choice: Lights.Choice, playing: Boolean) {
        val hears = choice.beat && playing
        if (AudioTap.forLights != choice.beat) {
            AudioTap.forLights = choice.beat
            scope.launch(Dispatchers.Main) { AudioPlayerService.getInstance(app).applyAudioOffload() }
        }
        job?.cancel()
        job = if (!choice.any) null else scope.launch {
            val lamps = if (Build.VERSION.SDK_INT >= 31) runCatching { Lamps(app) }.getOrNull() else null
            try {
                // Still, the colour is asked for once; with the beat, thirty times a second.
                do {
                    val colour = CoreRequests.lightsHear(AudioTap.sampleRate, if (hears) heard(AudioTap.sampleRate / 30) else ByteArray(0))
                    if (Build.VERSION.SDK_INT >= 31) lamps?.show(colour)
                    delay(33)
                } while (hears && isActive)
                if (lamps != null) kotlinx.coroutines.awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DeviceLights", "not lit", e)
            } finally {
                if (Build.VERSION.SDK_INT >= 31) lamps?.close()
            }
        }
    }

    private fun heard(n: Int): ByteArray {
        val out = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (x in AudioTap.latest(n)) out.putShort((x.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
        return out.array()
    }

    /** The coloured lights an app may set, held while it is; closing gives them back. */
    @RequiresApi(31)
    private class Lamps(app: Context) {
        private val held: List<Pair<LightsManager.LightsSession, List<Light>>> =
            app.getSystemService(InputManager::class.java).let { input ->
                input.inputDeviceIds.toList().mapNotNull { id ->
                    val manager = input.getInputDevice(id)?.lightsManager ?: return@mapNotNull null
                    val coloured = manager.lights.filter { it.hasRgbControl() }
                    if (coloured.isEmpty()) null else manager.openSession() to coloured
                }
            }

        fun show(rgb: Int) {
            val state = LightState.Builder().setColor(0xFF000000.toInt() or rgb).build()
            for ((session, lights) in held) {
                session.requestLights(LightsRequest.Builder().apply { lights.forEach { addLight(it, state) } }.build())
            }
        }

        fun close() = held.forEach { (session, _) -> runCatching { session.close() } }
    }
}
