package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.fromJson
import com.varuna.rustify.bridge.listFromJsonArray
import com.varuna.rustify.bridge.toJson
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * `playback_state.json`: the queue as it was left, for the next start. Disk and parsing only, off the main thread
 * (`docs/13-playback-state-persistence.md`).
 *
 * Kept however old it is. Until 6.0 it was thrown away after a day, because of addresses it no longer holds, and somebody back
 * from a weekend found an empty player; the desktop never did that.
 */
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

    /** [context] goes with the queue: without it the songs come from nowhere, and nothing marks them as heard. */
    @Synchronized
    fun write(st: AudioPlayerState, userQueue: List<FullTrack>, context: PlaybackContext?) {
        try {
            val json = JSONObject().apply {
                st.currentTrack?.let { put("currentTrack", it.toJson()) }
                put("queue", array(st.queue))
                put("originalQueue", array(st.originalQueue))
                put("userQueue", array(userQueue))
                context?.let { put("context", it.toJson()) }
                put("positionMs", st.positionMs)
                put("durationMs", st.durationMs)
                put("isShuffle", st.isShuffle)
                put("isRepeat", st.isRepeat)
                put("wasPlaying", st.isPlaying)
                put("schemaVersion", 2)
                put("lastSavedTimestamp", System.currentTimeMillis())
            }
            File(dir, FILE).writeTextAtomically(json.toString())
        } catch (e: Exception) {
            android.util.Log.e("PlaybackStateFile", "the queue could not be kept", e)
        }
    }

    fun read(): Saved? = try {
        File(dir, FILE).readTextOrNull()?.let { text ->
            val json = JSONObject(text)
            Saved(
                track = json.optJSONObject("currentTrack")?.let { FullTrack.fromJson(it) },
                queue = FullTrack.listFromJsonArray(json.optJSONArray("queue")),
                originalQueue = FullTrack.listFromJsonArray(json.optJSONArray("originalQueue")),
                userQueue = FullTrack.listFromJsonArray(json.optJSONArray("userQueue")),
                context = PlaybackContext.fromJson(json.optJSONObject("context")),
                positionMs = json.optLong("positionMs", 0L),
                durationMs = json.optLong("durationMs", 0L),
                isShuffle = json.optBoolean("isShuffle", false),
                isRepeat = json.optBoolean("isRepeat", false),
            )
        }
    } catch (e: Exception) {
        android.util.Log.e("PlaybackStateFile", "the kept queue could not be read", e)
        null
    }

    private fun array(tracks: List<FullTrack>) = JSONArray().apply { tracks.forEach { put(it.toJson()) } }

    private companion object {
        const val FILE = "playback_state.json"
    }
}
