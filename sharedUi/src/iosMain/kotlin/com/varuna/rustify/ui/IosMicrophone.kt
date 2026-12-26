package com.varuna.rustify.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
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
    override suspend fun record(ms: Int): Sound? {
        val session = AVAudioSession.sharedInstance()
        val granted = CompletableDeferred<Boolean>()
        session.requestRecordPermission { granted.complete(it) }
        if (!granted.await()) return null
        val options = AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetooth
        session.setCategory(AVAudioSessionCategoryPlayAndRecord, AVAudioSessionModeDefault, options, null)
        val engine = AVAudioEngine()
        val input = engine.inputNode
        val format = input.outputFormatForBus(0u)
        val rate = format.sampleRate.toInt()
        val pieces = Channel<ShortArray>(Channel.UNLIMITED)
        try {
            if (rate <= 0) return null
            input.installTapOnBus(0u, bufferSize = 4_096u, format = format) { buffer, _ ->
                val channel = buffer?.floatChannelData?.get(0)
                if (buffer != null && channel != null) {
                    pieces.trySend(ShortArray(buffer.frameLength.toInt()) { (channel[it] * 32_767f).toInt().coerceIn(-32_768, 32_767).toShort() })
                }
            }
            engine.prepare()
            if (!engine.startAndReturnError(null)) return null
            val samples = ShortArray((rate.toLong() * ms / 1_000).toInt())
            var have = 0
            while (have < samples.size) {
                val piece = pieces.receive()
                val taken = minOf(piece.size, samples.size - have)
                piece.copyInto(samples, have, 0, taken)
                have += taken
            }
            return Sound(samples, rate)
        } finally {
            input.removeTapOnBus(0u)
            engine.stop()
            session.setCategory(AVAudioSessionCategoryPlayback, null)
        }
    }
}
