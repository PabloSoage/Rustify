package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File

/**
 * The queue as it was left, for the next start. Disk and parsing only, off the main thread
 * (`docs/13-playback-state-persistence.md`).
 *
 * Two files: `playback_state.json` has the songs, megabytes of them for a long list, and is written when they change;
 * `playback_place.json` says which one and where, a line, and is written every few seconds. Until 6.2 it was one, and
 * with a list of three thousand songs keeping it took half the processor a song needs to play.
 *
 * Kept however old it is. Until 6.0 it was thrown away after a day, because of addresses it no longer holds, and somebody back
 * from a weekend found an empty player; the desktop never did that.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class PlaybackStateFile(private val dir: File) {
    class Saved(
        val track: FullTrack?,
        val queue: List<FullTrack>,
        val originalQueue: List<FullTrack>,
        val userQueue: List<FullTrack>,
        val context: PlaybackContext?,
        val positionMs: Long,
        val durationMs: Long,
        val isShuffle: Boolean,
        val isRepeat: Boolean,
    )

    /** [originalQueue] only when it is not the [queue]; the last four are read from files older than [Place]. */
    @Serializable
    private class Songs(
        val currentTrack: FullTrack? = null,
        val queue: List<FullTrack> = emptyList(),
        val originalQueue: List<FullTrack>? = null,
        val userQueue: List<FullTrack> = emptyList(),
        val context: From? = null,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val isShuffle: Boolean = false,
        val isRepeat: Boolean = false,
    )

    /** Where the queue came from: without it the songs come from nowhere, and nothing marks them as heard. */
    @Serializable
    private class From(val id: String = "", val label: String = "", val subtitle: String = "", val imageUrl: String = "")

    @Serializable
    private class Place(val trackId: String? = null, val positionMs: Long = 0, val durationMs: Long = 0, val isShuffle: Boolean = false, val isRepeat: Boolean = false)

    /** What the songs' file holds. */
    private class Written(val queue: List<FullTrack>, val originalQueue: List<FullTrack>, val userQueue: List<FullTrack>, val context: PlaybackContext?, val loose: FullTrack?)

    private var written: Written? = null

    @Synchronized
    fun write(st: AudioPlayerState, userQueue: List<FullTrack>, context: PlaybackContext?) {
        try {
            val current = st.currentTrack
            // A song that is in no queue goes with the songs; one that is, only by its name.
            val loose = current?.takeIf { it.id == null || st.queue.none { q -> q.id == it.id } }
            val last = written
            // The queues are never changed in place: another list is another queue.
            if (last == null || last.queue !== st.queue || last.originalQueue !== st.originalQueue || last.userQueue != userQueue || last.context != context || last.loose != loose) {
                writeSongs(
                    Songs(
                        current,
                        st.queue,
                        st.originalQueue.takeIf { it != st.queue },
                        userQueue,
                        context?.let { From(it.id, it.label, it.subtitle, it.imageUrl) },
                        st.positionMs,
                        st.durationMs,
                        st.isShuffle,
                        st.isRepeat,
                    ),
                )
                written = Written(st.queue, st.originalQueue, userQueue, context, loose)
            }
            val place = Place(current?.id, st.positionMs, st.durationMs, st.isShuffle, st.isRepeat)
            File(dir, PLACE).writeTextAtomically(RustifyJson.encodeToString(Place.serializer(), place))
        } catch (e: Exception) {
            android.util.Log.e("PlaybackStateFile", "the queue could not be kept", e)
        }
    }

    private fun writeSongs(songs: Songs) {
        val (file, half) = File(dir, SONGS) to File(dir, "$SONGS.tmp")
        half.outputStream().buffered(1 shl 16).use { RustifyJson.encodeToStream(Songs.serializer(), songs, it) }
        // Android puts it in the old one's place in one go; where that is refused, in two.
        check(half.renameTo(file) || file.delete() && half.renameTo(file)) { "could not replace $SONGS" }
    }

    fun read(): Saved? = try {
        File(dir, SONGS).takeIf { it.exists() }?.let { file ->
            val songs = file.inputStream().buffered(1 shl 16).use { RustifyJson.decodeFromStream(Songs.serializer(), it) }
            // One of another song was left by something older or newer than these songs.
            val place = File(dir, PLACE).readTextOrNull()?.let { runCatching { RustifyJson.decodeFromString(Place.serializer(), it) }.getOrNull() }
            val placed = place?.trackId?.let { id -> songs.currentTrack?.takeIf { it.id == id } ?: songs.queue.find { it.id == id } }
            // The same songs in another order: one of each is enough in memory.
            val known = songs.queue.associateBy { it }
            Saved(
                track = placed ?: songs.currentTrack,
                queue = songs.queue,
                // Before 6.2 an empty one was written as such.
                originalQueue = songs.originalQueue?.map { known[it] ?: it } ?: songs.queue,
                userQueue = songs.userQueue.map { known[it] ?: it },
                context = songs.context?.takeIf { it.id.isNotBlank() }?.let { PlaybackContext(it.id, it.label, it.subtitle, it.imageUrl) },
                positionMs = if (placed != null) place.positionMs else songs.positionMs,
                durationMs = if (placed != null) place.durationMs else songs.durationMs,
                isShuffle = if (placed != null) place.isShuffle else songs.isShuffle,
                isRepeat = if (placed != null) place.isRepeat else songs.isRepeat,
            )
        }
    } catch (e: Exception) {
        android.util.Log.e("PlaybackStateFile", "the kept queue could not be read", e)
        null
    }

    private companion object {
        const val SONGS = "playback_state.json"
        const val PLACE = "playback_place.json"
    }
}
