// sharedUi/src/androidMain/kotlin/com/varuna/rustify/bridge/AndroidLocalMusicScanner.kt
package com.varuna.rustify.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.io.encoding.Base64

/**
 * The phone's local scan: folders are tree URIs granted through the Storage Access Framework, tags
 * come from the core, as on the desktop, and the embedded cover is written once per album.
 *
 * A folder is read with **one** query for everything a scan asks of its files. It used `DocumentFile`,
 * whose every `name`, `type`, `isDirectory` and `lastModified()` is a query of its own to another
 * process: five per song, on each scan, whether or not the song had changed.
 */
class AndroidLocalMusicScanner(context: Context) : LocalMusicScanner {
    private val appCtx = context.applicationContext

    override suspend fun scan(request: LocalScanRequest): List<FullTrack> {
        val covers = Covers(request)

        suspend fun extractTrack(file: AudioFile, existingTrack: FullTrack?): FullTrack? {
            val lastModifiedStr = file.lastModified.toString()
            // Fast path: unchanged existing track with valid cover
            if (existingTrack != null && existingTrack.addedAt == lastModifiedStr && !request.resplit) {
                val existingCoverPath = existingTrack.externalUri.removePrefix("file://")
                if (existingCoverPath.isBlank() || java.io.File(existingCoverPath).exists()) return existingTrack
            }
            return try {
                val (tags, cover) = read(file, covers)
                LocalAlbums.track("local:${file.uri}", file.name, tags, lastModifiedStr, cover, request.separators)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "a song could not be read", e)
                null
            }
        }

        // The files of every folder are read side by side: with one coroutine per folder, a library
        // that is a single folder was read one song at a time.
        val reading = Dispatchers.IO.limitedParallelism(PARALLEL_READS)
        return coroutineScope {
            filesUnder(request.dirs, request.excludedFolders)
                .map { file -> async(reading) { extractTrack(file, request.existing["local:${file.uri}"]) } }
                .awaitAll()
                .filterNotNull()
        }
    }

    /** The song's tags and its album's cover (a URI, or ""). The core reads them; Android, what the core does not (WebM). */
    private suspend fun read(file: AudioFile, covers: Covers): Pair<LocalTags, String> {
        val own = appCtx.contentResolver.openFileDescriptor(file.uri, "r")?.use { open ->
            val path = "/proc/self/fd/${open.fd}"
            val tags = try {
                decodeCheckedWire<LocalTags>(NativeEngine.readTags(path))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@use null
            }
            tags to covers.of(tags) { if (tags.hasCover) decodeCheckedWire<LocalCover?>(NativeEngine.readCover(path))?.let { Base64.decode(it.data) } else null }
        }
        if (own != null) return own
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(appCtx, file.uri)
            fun text(key: Int) = retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }
            fun number(key: Int) = LocalAlbums.number(text(key))
            val tags = LocalTags(
                title = text(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artists = listOfNotNull(text(MediaMetadataRetriever.METADATA_KEY_ARTIST)),
                album = text(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                albumArtist = text(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                trackNumber = number(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                discNumber = number(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
                durationMs = text(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                // A video container says 1904 when it says nothing.
                year = (number(MediaMetadataRetriever.METADATA_KEY_YEAR) ?: LocalAlbums.number(text(MediaMetadataRetriever.METADATA_KEY_DATE)?.take(4)))
                    ?.takeIf { it in 1905..2100 },
            )
            return tags to covers.of(tags) { retriever.embeddedPicture }
        } finally {
            retriever.release()
        }
    }

    /** One file per album, so that a large library does not fill the app's storage with the same picture. */
    private class Covers(private val request: LocalScanRequest) {
        private val writing = List(16) { Mutex() }

        suspend fun of(tags: LocalTags, picture: suspend () -> ByteArray?): String {
            val key = LocalAlbums.coverKey(tags)
            val file = java.io.File(request.coversDir, "$key.jpg")
            return writing[key.hashCode().mod(writing.size)].withLock {
                if (!file.exists()) try {
                    picture()?.takeIf { it.isNotEmpty() }?.let { write(file, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "a cover could not be written", e)
                }
                if (file.exists()) "file://${file.absolutePath}" else ""
            }
        }

        private fun write(file: java.io.File, picture: ByteArray) {
            val bmp = if (request.coversFullRes) null else BitmapFactory.decodeByteArray(picture, 0, picture.size)
            if (bmp == null) {
                file.writeBytes(picture)
                return
            }
            val scale = minOf(1f, FileTreeMusicScanner.COVER_MAX_PX.toFloat() / maxOf(bmp.width, bmp.height))
            val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
            file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (out !== bmp) out.recycle()
            bmp.recycle()
        }
    }

    private class AudioFile(val uri: Uri, val name: String, val lastModified: Long)

    /** The audio files in [dirs] and below, each folder's subfolders listed side by side. */
    private suspend fun filesUnder(dirs: Set<String>, excluded: Set<String>): List<AudioFile> {
        val listing = Dispatchers.IO.limitedParallelism(PARALLEL_READS)

        suspend fun walk(tree: Uri, folderId: String): List<AudioFile> {
            val files = mutableListOf<AudioFile>()
            val folders = mutableListOf<String>()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
            // A folder that cannot be read is left out, not the whole scan.
            runCatching {
                appCtx.contentResolver.query(children, COLUMNS, null, null, null)?.use { row ->
                    while (row.moveToNext()) {
                        val id = row.getString(0) ?: continue
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        val mime = row.getString(2).orEmpty()
                        if (mime == Document.MIME_TYPE_DIR) {
                            val path = M3u.pathOf("local:$uri")
                            if (path == null || excluded.none { LocalFolders.isUnder(path, it) }) folders.add(id)
                            continue
                        }
                        val name = row.getString(1) ?: continue
                        if (mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in EXTENSIONS) {
                            files.add(AudioFile(uri, name, row.getLong(3)))
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "a folder could not be read", it) }
            return files + coroutineScope { folders.map { async(listing) { walk(tree, it) } }.awaitAll() }.flatten()
        }

        return coroutineScope {
            dirs.map { dir ->
                async(listing) {
                    runCatching {
                        val tree = Uri.parse(dir)
                        val root = if (DocumentsContract.isDocumentUri(appCtx, tree)) {
                            DocumentsContract.getDocumentId(tree)
                        } else {
                            DocumentsContract.getTreeDocumentId(tree)
                        }
                        walk(tree, root)
                    }.getOrElse { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "a music folder could not be opened", e)
                        emptyList()
                    }
                }
            }.awaitAll().flatten().distinctBy { it.uri }
        }
    }

    private companion object {
        const val TAG = "LocalMusic"
        val EXTENSIONS = setOf("mp3", "m4a", "m4b", "flac", "wav", "ogg", "opus", "webm", "aac")
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED,
        )
        /** Files read at once, as the desktop's scan: each read waits on the disk. */
        const val PARALLEL_READS = 8
    }
}
