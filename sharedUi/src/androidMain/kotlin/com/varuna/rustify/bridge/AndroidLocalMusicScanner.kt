// sharedUi/src/androidMain/kotlin/com/varuna/rustify/bridge/AndroidLocalMusicScanner.kt
package com.varuna.rustify.bridge

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * The phone's local scan: folders are tree URIs granted through the Storage Access Framework, tags
 * come from `MediaMetadataRetriever`, and the embedded cover is written once per album.
 *
 * A folder is read with **one** query for everything a scan asks of its files. It used `DocumentFile`,
 * whose every `name`, `type`, `isDirectory` and `lastModified()` is a query of its own to another
 * process: five per song, on each scan, whether or not the song had changed.
 */
class AndroidLocalMusicScanner(context: Context) : LocalMusicScanner {
    private val appCtx = context.applicationContext

    override suspend fun scan(request: LocalScanRequest): List<FullTrack> {
        val coversDir = request.coversDir
        val coversFullRes = request.coversFullRes
        val separators = request.separators

        // Extract metadata + optional cover for a single file
        fun extractTrack(file: AudioFile, existingTrack: FullTrack?): FullTrack? {
            val trackId = "local:${file.uri}"
            val lastModifiedStr = file.lastModified.toString()

            // Fast path: unchanged existing track with valid cover
            if (existingTrack != null && existingTrack.addedAt == lastModifiedStr && !request.resplit) {
                val existingCoverPath = existingTrack.externalUri.removePrefix("file://")
                if (existingCoverPath.isBlank() || java.io.File(existingCoverPath).exists()) {
                    return existingTrack
                }
            }

            val retriever = android.media.MediaMetadataRetriever()
            return try {
                retriever.setDataSource(appCtx, file.uri)
                val title = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE) ?: LocalAlbums.titleOf(file.name)
                val artist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Unknown Artist"
                val album = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: LocalAlbums.UNKNOWN
                fun number(key: Int) = LocalAlbums.number(retriever.extractMetadata(key))
                val albumArtist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() }
                // Newer ID3 tags come as the date; a video container says 1904 when it says nothing.
                val year = (number(android.media.MediaMetadataRetriever.METADATA_KEY_YEAR)
                    ?: LocalAlbums.number(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DATE)?.take(4))
                    ?: appCtx.contentResolver.openInputStream(file.uri)?.use { it.buffered().readHead(LocalAlbums.ID3_HEAD) }?.let(LocalAlbums::yearInId3))
                    ?.takeIf { it in 1905..2100 }?.toString()
                val durationStr = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                val durationMs = durationStr?.toLongOrNull() ?: 0L

                // Cover art: ONE file per ALBUM (deduplicated) + downscaled/recompressed, so a
                // large local library doesn't bloat User Data. Key by album+artist so all tracks
                // of an album share a single ~512px JPEG instead of each storing full-res art.
                val coverKey = "$album|${albumArtist ?: artist}".lowercase().hashCode()
                val coverFile = java.io.File(coversDir, "$coverKey.jpg")
                var coverUri = if (coverFile.exists()) "file://${coverFile.absolutePath}" else ""
                if (coverUri.isBlank()) {
                    try {
                        val coverBytes = retriever.embeddedPicture
                        if (coverBytes != null && coverBytes.isNotEmpty()) {
                            if (coversFullRes) {
                                // Full resolution (default): keep the original embedded art — sharpest.
                                // Dedup-by-album already keeps this from bloating User Data.
                                coverFile.writeBytes(coverBytes)
                                coverUri = "file://${coverFile.absolutePath}"
                            } else {
                                val bmp = android.graphics.BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.size)
                                if (bmp != null) {
                                    val maxPx = 512
                                    val scale = minOf(1f, maxPx.toFloat() / maxOf(bmp.width, bmp.height))
                                    val out = if (scale < 1f)
                                        android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                                    else bmp
                                    java.io.FileOutputStream(coverFile).use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
                                    if (out !== bmp) out.recycle()
                                    bmp.recycle()
                                    coverUri = "file://${coverFile.absolutePath}"
                                } else {
                                    coverFile.writeBytes(coverBytes)
                                    coverUri = "file://${coverFile.absolutePath}"
                                }
                            }
                        }
                    } catch (_: Exception) { }
                }

                FullTrack(
                    id = trackId,
                    name = title,
                    artists = ArtistSeparators.split(artist, separators).ifEmpty { listOf(artist) }
                        .map { SimpleArtist("local_artist:$it", it, "", emptyList()) },
                    album = SimpleAlbum(
                        "local_album:$album", album, "", year, year?.let { "year" },
                        if (coverUri.isNotBlank()) listOf(SpotifyImage(coverUri, null, null)) else emptyList(),
                        listOfNotNull(albumArtist?.let { SimpleArtist("local_artist:$it", it, "", emptyList()) }), null
                    ),
                    durationMs = durationMs.toInt(),
                    explicit = false,
                    isrc = "",
                    addedAt = lastModifiedStr,
                    externalUri = coverUri,
                    albumPlace = LocalAlbums.placeOf(number(android.media.MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER), number(android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)),
                )
            } catch (e: Exception) {
                null
            } finally {
                try { retriever.release() } catch (_: Exception) {}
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
        /** Files read at once, as the desktop's scan: each read waits on the media service and the disk. */
        const val PARALLEL_READS = 8
    }
}

/** Up to [count] bytes: one `read` may bring fewer than there are. */
private fun java.io.InputStream.readHead(count: Int): ByteArray {
    val head = ByteArray(count)
    var filled = 0
    while (filled < count) { val n = read(head, filled, count - filled); if (n < 0) break; filled += n }
    return head.copyOf(filled)
}
