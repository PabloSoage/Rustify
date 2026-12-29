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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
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
        withContext(Dispatchers.Main) { ask() }
        return answer.await()
    }

    @SuppressLint("MissingPermission") // [allowed] is that check.
    override fun hear(): Flow<Sound> = flow {
        if (!allowed()) return@flow
        val room = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE)
        val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, room)
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return@flow
            recorder.startRecording()
            while (true) {
                val piece = ShortArray(RATE / 20)
                val read = recorder.read(piece, 0, piece.size)
                if (read <= 0) return@flow
                emit(Sound(if (read == piece.size) piece else piece.copyOf(read), RATE))
            }
        } finally {
            recorder.release()
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val RATE = 16_000
    }
}
