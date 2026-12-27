package com.varuna.rustify.bridge

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.varuna.rustify.R
import com.varuna.rustify.audio.AudioSourceChainException
import com.varuna.rustify.audio.AudioSourceRegistry
import com.varuna.rustify.audio.DownloadFormat
import com.varuna.rustify.ui.AndroidAppPlatform
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.toast
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.track_menu_downloaded_toast
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException

/**
 * The phone's downloads: the [DownloadQueue] of every platform over the chain of sources and the folder the user picked, with
 * [DownloadWorker] holding the app awake until they are done.
 */
object DownloadManager {
    /** yt-dlp has unpacked and updated itself, or given up. */
    val initDeferred = CompletableDeferred<Unit>()

    @Volatile
    private var queue: DownloadQueue? = null

    private fun queue(context: Context): DownloadQueue = queue ?: synchronized(this) {
        val app = context.applicationContext
        queue ?: DownloadQueue(AndroidAppPlatform(app).filesDir.child("downloads_pending.json"), { messageOf(app, it) }) { order, progress ->
            fetch(app, order, progress)
        }.also { queue = it }
    }

    fun downloads(context: Context): StateFlow<List<DownloadTask>> = queue(context).tasks
    fun active(context: Context): StateFlow<Int> = queue(context).active

    fun enqueue(context: Context, order: DownloadOrder) {
        queue(context).add(order)
        DownloadWorker.start(context)
    }

    fun cancel(context: Context, trackId: String) {
        queue(context).cancel(trackId)
        // A blocking process does not hear a cancelled coroutine.
        runCatching { YoutubeDL.getInstance().destroyProcessById(trackId) }
    }

    fun clearEnded(context: Context) = queue(context).clearEnded()

    /** Starts again what the closing of the app cut short. */
    fun resume(context: Context) {
        if (queue(context).resume()) DownloadWorker.start(context)
    }

    suspend fun untilDone(context: Context) = queue(context).untilDone()

    private suspend fun fetch(context: Context, order: DownloadOrder, progress: (Int) -> Unit) {
        initDeferred.await()
        val track = order.song()
        val dir = File(context.cacheDir, "downloads").apply { mkdirs() }
        // Named by what it is, not by its title: yt-dlp reads a `%` in the name as a field of its own, and two songs called
        // the same would have written into one file. No extension yet: it is read from the bytes.
        val name = order.id.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("")
        var file: File? = null
        try {
            progress(0)
            file = AudioSourceRegistry.downloadChain().downloadTo(track, File(dir, "$name.download"), progress).getOrThrow().second
            currentCoroutineContext().ensureActive()
            if (!file.exists() || file.length() == 0L) throw IOException("the download came out empty")
            // The bytes decide, not the provider: until 4.9 a Deezer FLAC or an Invidious webm was saved as `.mp3`. The
            // extension yt-dlp chose is the fallback.
            val sniffed = DownloadFormat.sniff(file)
            val ext = sniffed?.extension ?: file.extension.takeIf { it.isNotBlank() && it != "download" } ?: "mp3"
            if (file.extension != ext) {
                val named = File(dir, "$name.$ext")
                named.delete()
                if (file.renameTo(named)) file = named
            }
            // The song's own, over what the video said of itself.
            DownloadFinish.writeTags(AppFile(file.path), track)
            intoFolder(context, order, file, ext, sniffed?.mime)
        } finally {
            file?.delete()
        }
        runCatching {
            val platform = AndroidAppPlatform(context)
            platform.toast(Res.string.track_menu_downloaded_toast, order.title)
            DownloadFinish.intoLocalMusic(platform.prefs(), order.folder)
        }
    }

    private fun intoFolder(context: Context, order: DownloadOrder, file: File, ext: String, type: String?) {
        // SAF appends an extension when the name's does not match the MIME type, so the type is the one Android itself pairs
        // with that extension — or `x.opus` would be saved as `x.opus.ogg`.
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: type ?: "audio/mpeg"
        val name = "${order.artist.replace("/", "_")} - ${order.title.replace("/", "_")}.$ext"
        val out = DocumentFile.fromTreeUri(context, order.folder.toUri())?.createFile(mime, name)
            ?: throw IOException("could not create a file in the chosen folder")
        try {
            val stream = context.contentResolver.openOutputStream(out.uri) ?: throw IOException("could not write into the chosen folder")
            stream.use { to -> file.inputStream().use { it.copyTo(to) } }
        } catch (e: Exception) {
            // Half a song is not left there looking like one.
            runCatching { out.delete() }
            throw e
        }
    }

    /** What the sources say when they do not have the song, which is not a failure of theirs. */
    private val NOWHERE = listOf("resolver returned empty", "not on ")

    private fun messageOf(context: Context, e: Exception): String = when {
        e is AudioSourceChainException && e.errors.all { said -> NOWHERE.any { said.message.orEmpty().contains(it) } } ->
            context.getString(R.string.track_menu_url_not_found)
        e is AudioSourceChainException -> e.errors.firstOrNull()?.localizedMessage
        else -> e.localizedMessage
    } ?: context.getString(R.string.track_menu_download_error)
}
