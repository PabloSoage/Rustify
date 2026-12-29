package com.varuna.rustify.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionModeDefault

/** The microphone through AVAudioEngine; the session goes back to playback when it ends, as the DJ's does. */
@OptIn(ExperimentalForeignApi::class)
class IosMicrophone : Microphone {
    override fun hear(): Flow<Sound> = flow {
        val session = AVAudioSession.sharedInstance()
        val granted = CompletableDeferred<Boolean>()
        session.requestRecordPermission { granted.complete(it) }
        if (!granted.await()) return@flow
        val options = AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetooth
        session.setCategory(AVAudioSessionCategoryPlayAndRecord, AVAudioSessionModeDefault, options, null)
        val engine = AVAudioEngine()
        val input = engine.inputNode
        val format = input.outputFormatForBus(0u)
        val rate = format.sampleRate.toInt()
        val pieces = Channel<ShortArray>(Channel.UNLIMITED)
        try {
            if (rate <= 0) return@flow
            input.installTapOnBus(0u, bufferSize = 4_096u, format = format) { buffer, _ ->
                val channel = buffer?.floatChannelData?.get(0)
                if (buffer != null && channel != null) {
                    pieces.trySend(ShortArray(buffer.frameLength.toInt()) { (channel[it] * 32_767f).toInt().coerceIn(-32_768, 32_767).toShort() })
                }
            }
            engine.prepare()
            if (!engine.startAndReturnError(null)) return@flow
            for (piece in pieces) emit(Sound(piece, rate))
        } finally {
            input.removeTapOnBus(0u)
            engine.stop()
            session.setCategory(AVAudioSessionCategoryPlayback, null)
        }
    }
}
