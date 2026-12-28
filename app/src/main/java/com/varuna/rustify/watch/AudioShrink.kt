package com.varuna.rustify.watch

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.varuna.rustify.audio.AudioDecode
import java.io.File
import java.nio.ByteOrder

/** A song made small for the watch: AAC in an .m4a, by the phone's own codecs. */
object AudioShrink {
    private const val BITS = 160_000
    private const val WAIT_US = 10_000L

    /** False when [uri] could not be read to its end. */
    suspend fun toAac(context: Context, uri: Uri, out: File): Boolean {
        var encoder: Encoder? = null
        try {
            val whole = AudioDecode.decode(context, uri) { rate, channels ->
                val to = Encoder(out, rate, channels)
                encoder = to
                fun(pcm: FloatArray, n: Int): Boolean {
                    to.push(pcm, n)
                    return true
                }
            }
            if (whole) encoder?.finish()
            return whole && encoder != null
        } finally {
            encoder?.release()
        }
    }

    private class Encoder(out: File, rate: Int, private val channelsIn: Int) {
        // No AAC decoder takes more than 48 kHz for sure: 96 is halved, averaging.
        private val step = (rate + 47_999) / 48_000
        private val rateOut = rate / step
        private val channels = channelsIn.coerceAtMost(2)
        private val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var framesIn = 0L
        private var shorts = ShortArray(0)

        init {
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rateOut, channels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, BITS)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            codec.start()
        }

        fun push(pcm: FloatArray, n: Int) {
            val frames = n / channelsIn / step
            if (shorts.size < frames * channels) shorts = ShortArray(frames * channels)
            for (f in 0 until frames) for (c in 0 until channels) {
                var sum = 0f
                for (s in 0 until step) sum += pcm[(f * step + s) * channelsIn + c]
                shorts[f * channels + c] = (sum / step * 32_767f).toInt().coerceIn(-32_768, 32_767).toShort()
            }
            var from = 0
            while (from < frames * channels) {
                val i = codec.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    val room = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                    // Whole frames only: half of one would swap left and right from there on.
                    val take = minOf(room.remaining() / channels * channels, frames * channels - from)
                    room.put(shorts, from, take)
                    codec.queueInputBuffer(i, 0, take * 2, framesIn * 1_000_000 / rateOut, 0)
                    framesIn += take / channels
                    from += take
                }
                drain()
            }
        }

        fun finish() {
            while (true) {
                val i = codec.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    codec.queueInputBuffer(i, 0, 0, framesIn * 1_000_000 / rateOut, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain()
            }
            while (!drain(WAIT_US)) Unit
            muxer.stop()
        }

        /** True once the last of it is written. */
        private fun drain(waitUs: Long = 0): Boolean {
            while (true) {
                val o = codec.dequeueOutputBuffer(info, waitUs)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    continue
                }
                if (o < 0) return false
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            }
        }

        fun release() {
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer.release() }
        }
    }
}
