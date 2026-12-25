package com.varuna.rustify.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.PowerManager
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.RustifyJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.nullable
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

/**
 * The loudness of local files no tagger measured, so [LocalReplayGain] can level them too: decoded here
 * with MediaCodec, measured by the core (`audio::loudness`) and kept, so a song is decoded for this
 * once. The whole song has to be, a few seconds of one core: it is done for the song that plays and the
 * one after it, one at a time at background priority, not while saving battery, and only once a song has
 * been left to play: skipping through a list started a measure per song and finished none.
 */
object LocalLoudness {
    private const val TAG = "LocalLoudness"
    /** One JSON object per line, appended. */
    private const val FILE = "loudness.jsonl"
    private const val SETTLED_MS = 5_000L

    private val measured = ConcurrentHashMap<String, LocalReplayGain.Tags>()
    @Volatile private var loaded = false
    private var job: Job? = null

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "local-loudness")
    }.asCoroutineDispatcher()

    /** What was measured of [trackId]; no fields when it has no loudness, null when not measured yet. */
    fun cached(context: Context, trackId: String): LocalReplayGain.Tags? {
        ensureLoaded(context)
        return measured[trackId]
    }

    /** Measures those of [trackIds] (`local:` ones) that have neither tags nor a measure, in order. */
    fun prepare(context: Context, scope: CoroutineScope, trackIds: List<String>) {
        job?.cancel()
        job = scope.launch(worker) {
            delay(SETTLED_MS)
            for (id in trackIds) {
                if (context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return@launch
                if (cached(context, id) != null || LocalReplayGain.hasTags(context, id)) continue
                val started = android.os.SystemClock.elapsedRealtime()
                val tags = measure(context, Uri.parse(id.removePrefix("local:"))) ?: continue
                android.util.Log.i(TAG, "$tags in ${android.os.SystemClock.elapsedRealtime() - started} ms")
                put(context, id, tags)
            }
        }
    }

    /** Null when the file could not be read to its end: tried again another time. */
    private suspend fun measure(context: Context, uri: Uri): LocalReplayGain.Tags? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var meter: NativeEngine.LoudnessMeter? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            var floatPcm = false
            var pcm = FloatArray(0)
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
                val out = codec.outputFormat
                val to = meter ?: NativeEngine.LoudnessMeter(
                    out.getInteger(MediaFormat.KEY_SAMPLE_RATE), out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                ).also {
                    meter = it
                    floatPcm = out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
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
                    for (s in 0 until n) pcm[s] = from.get(s) / 32_768f
                }
                codec.releaseOutputBuffer(o, false)
                to.push(pcm, n)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            val json = meter?.end() ?: return null
            meter = null
            return RustifyJson.decodeFromString(LocalReplayGain.Tags.serializer().nullable, json) ?: LocalReplayGain.Tags()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "could not measure a file: ${e.message}")
            return null
        } finally {
            meter?.end()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun put(context: Context, trackId: String, tags: LocalReplayGain.Tags) {
        measured[trackId] = tags
        val line = JSONObject().put("id", trackId).put("gain", tags.trackGainDb).put("peak", tags.trackPeak)
        runCatching { File(context.filesDir, FILE).appendText("$line\n") }
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        runCatching {
            File(context.filesDir, FILE).takeIf { it.exists() }?.forEachLine { line ->
                runCatching {
                    val json = JSONObject(line)
                    fun number(key: String) = json.optDouble(key).takeIf { it.isFinite() }
                    measured[json.getString("id")] =
                        LocalReplayGain.Tags(trackGainDb = number("gain"), trackPeak = number("peak"))
                }
            }
        }
        loaded = true
    }
}
