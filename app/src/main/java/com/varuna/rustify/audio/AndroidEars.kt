package com.varuna.rustify.audio

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.JniCore
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SessionAsk
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.player.Ears
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.studio.AbxPair
import com.varuna.rustify.studio.Taken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** [Ears] with the phone's decoders. */
class AndroidEars(context: Context) : Ears {
    private val app = context.applicationContext

    // One voice at a time: two would take the memory of two. Not in the background: somebody waits to sing.
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voice") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)

    override val strongEnough: Boolean
        get() = app.getSystemService(ActivityManager::class.java)?.let { system ->
            // It takes 630 MB while it works, on top of what plays.
            !system.isLowRamDevice && ActivityManager.MemoryInfo().also(system::getMemoryInfo).totalMem > 2_600_000_000L
        } ?: true

    // The core opens no documents: it is lent the file while it reads it.
    override suspend fun <T> readable(trackId: String, url: String, block: suspend (String) -> T): T = withContext(Dispatchers.IO) {
        val uri = StreamRouting.keptFile(app, trackId, if (url.startsWith("http")) KEPT_SOON_MS else 0) ?: Uri.parse(url)
        when (uri.scheme) {
            "content" -> (app.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.IOException("cannot open the song"))
                .use { block("/proc/self/fd/${it.fd}") }
            "file" -> block(uri.path.orEmpty())
            else -> block(uri.toString())
        }
    }

    override suspend fun listen(trackId: String, url: String): SongInsight? = withContext(Dispatchers.IO) {
        if (LocalLoudness.listen(app, trackId, Uri.parse(url)) == null) null else SongInsights.of(trackId)
    }

    override suspend fun takeVoice(dir: String, trackId: String, url: String, parts: Boolean) {
        // Its copy in the stream cache, when there is to be one: nothing is fetched twice.
        val kept = StreamRouting.keptFile(app, trackId, if (url.startsWith("http")) KEPT_SOON_MS else 0)
        scope.launch { separate(dir, trackId, kept ?: Uri.parse(url), parts) }
    }

    private suspend fun separate(dir: String, trackId: String, uri: Uri, parts: Boolean) {
        var work: JniCore.Separating? = null
        var why: String? = null
        var whole = false
        try {
            whole = AudioDecode.decode(app, uri) { rate, channels ->
                JniCore.Separating(dir, trackId, rate, channels, parts).takeIf { it.started }?.let {
                    work = it
                    it::push
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AndroidEars", "could not take the voice out", e)
            why = e.message ?: e.javaClass.simpleName
        } finally {
            if (whole) work?.end()
            // Nothing was opened: started and given up, so that there is somebody to say why.
            else (work ?: why?.let { JniCore.Separating(dir, trackId, 44_100, 2, parts).takeIf { w -> w.started } })?.giveUp(why)
        }
    }

    override suspend fun session(ask: SessionAsk, url: String) {
        val kept = StreamRouting.keptFile(app, ask.trackId, if (url.startsWith("http")) KEPT_SOON_MS else 0)
        scope.launch(Dispatchers.IO) { goThrough(RustifyJson.encodeToString(ask), kept ?: Uri.parse(url)) }
    }

    private suspend fun goThrough(ask: String, uri: Uri) {
        var started = false
        var why: String? = null
        var whole = false
        try {
            whole = AudioDecode.decode(app, uri) { rate, channels ->
                started = JniCore.sessionStartNative(ask, rate, channels)
                if (started) JniCore::sessionPushNative else null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AndroidEars", "could not go through the recording", e)
            why = e.message?.ifEmpty { null } ?: e.javaClass.simpleName
            // Nothing was opened: started and given up, so that there is somebody to say why.
            if (!started) started = JniCore.sessionStartNative(ask, 44_100, 2)
        } finally {
            if (started) JniCore.sessionEndNative(if (whole) "" else why)
        }
    }

    // The core has no decoder on a phone: it is left the sound in a file.
    override suspend fun abx(dir: String, url: String, atMs: Long, take: Taken): AbxPair = withContext(Dispatchers.IO) {
        val from = java.io.File(app.cacheDir, "abx.wav")
        var rate = 0
        var channels = 0
        var sound = java.nio.ByteBuffer.allocate(0)
        AudioDecode.decode(app, Uri.parse(url)) { r, c ->
            rate = r
            channels = c
            var skip = r * c * (atMs / 1_000)
            sound = java.nio.ByteBuffer.allocate(r * c * 2 * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val into = sound.asShortBuffer();
            { samples, n ->
                val first = minOf(skip, n.toLong()).toInt()
                skip -= first
                for (i in first until minOf(n, first + into.remaining())) into.put((samples[i] * 32_767f).toInt().coerceIn(-32_768, 32_767).toShort())
                sound.position(into.position() * 2)
                into.hasRemaining()
            }
        }
        val size = sound.position()
        val head = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        head.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            .putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(size)
        from.outputStream().use { it.write(head.array()); it.write(sound.array(), 0, size) }
        try {
            CoreRequests.abxMake(dir, from.path, 0, take)
        } finally {
            from.delete()
        }
    }

    private companion object {
        const val KEPT_SOON_MS = 6_000L
    }
}
