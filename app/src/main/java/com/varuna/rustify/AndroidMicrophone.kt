package com.varuna.rustify

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.varuna.rustify.ui.Microphone
import com.varuna.rustify.ui.Sound
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
fun rememberAndroidMicrophone(): Microphone {
    val context = LocalContext.current.applicationContext
    val microphone = remember { AndroidMicrophone(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { microphone.answered(it) }
    microphone.ask = { launcher.launch(Manifest.permission.RECORD_AUDIO) }
    return microphone
}

class AndroidMicrophone(private val context: Context) : Microphone {
    var ask: () -> Unit = {}
    private var asking: CompletableDeferred<Boolean>? = null

    fun answered(granted: Boolean) {
        asking?.complete(granted)
    }

    private suspend fun allowed(): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        val answer = CompletableDeferred<Boolean>().also { asking = it }
        ask()
        return answer.await()
    }

    @SuppressLint("MissingPermission") // [allowed] is that check.
    override suspend fun record(ms: Int): Sound? {
        if (!allowed()) return null
        return withContext(Dispatchers.IO) {
            val room = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE)
            val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, room)
            try {
                if (recorder.state != AudioRecord.STATE_INITIALIZED) return@withContext null
                recorder.startRecording()
                val samples = ShortArray((RATE.toLong() * ms / 1_000).toInt())
                var have = 0
                while (have < samples.size) {
                    ensureActive()
                    val read = recorder.read(samples, have, minOf(samples.size - have, RATE / 10))
                    if (read <= 0) return@withContext null
                    have += read
                }
                Sound(samples, RATE)
            } finally {
                recorder.release()
            }
        }
    }

    private companion object {
        const val RATE = 16_000
    }
}
