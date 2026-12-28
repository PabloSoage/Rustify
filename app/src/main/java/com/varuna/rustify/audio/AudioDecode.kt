package com.varuna.rustify.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/** A whole song decoded by the phone, for the core to do something with its samples. */
object AudioDecode {
    /**
     * Decodes [uri] from start to end. [begin] is told the sample rate and the channels and answers what takes the samples:
     * interleaved, -1..1, as many as it is told; false stops. Answers false when it was stopped or there was no audio.
     */
    suspend fun decode(context: Context, uri: Uri, begin: (Int, Int) -> ((FloatArray, Int) -> Boolean)?): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            var take: ((FloatArray, Int) -> Boolean)? = null
            var floatPcm = false
            var pcm = FloatArray(0)
            var whole = ShortArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o < 0) continue
                if (take == null) {
                    val out = codec.outputFormat
                    floatPcm = out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    take = begin(out.getInteger(MediaFormat.KEY_SAMPLE_RATE), out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)) ?: return false
                }
                val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val n: Int
                if (floatPcm) {
                    val from = buf.asFloatBuffer()
                    n = from.remaining()
                    if (pcm.size < n) pcm = FloatArray(n)
                    from.get(pcm, 0, n)
                } else {
                    val from = buf.asShortBuffer()
                    n = from.remaining()
                    if (pcm.size < n) pcm = FloatArray(n)
                    // All at once: one by one through the buffer took longer than decoding them.
                    if (whole.size < n) whole = ShortArray(n)
                    from.get(whole, 0, n)
                    for (s in 0 until n) pcm[s] = whole[s] / 32_768f
                }
                codec.releaseOutputBuffer(o, false)
                if (n > 0 && !take(pcm, n)) return false
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}
