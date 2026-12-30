package com.varuna.rustify.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.ListEdited
import com.varuna.rustify.bridge.toFullTrack
import kotlin.random.Random

/** A list one shapes by saying things of it. Each thing said leaves a version, to go back to. */
class SaidList(start: List<FullTrack> = emptyList()) {
    /** [said] is all that was said up to it; [last], what the last of it did. */
    class Version(val songs: List<FullTrack>, val said: List<String>, val last: ListEdited?)

    private var versions by mutableStateOf(listOf(Version(start, emptyList(), null)))
    private var at by mutableIntStateOf(0)

    val now: Version get() = versions[at]
    val canUndo: Boolean get() = at > 0
    val canRedo: Boolean get() = at < versions.lastIndex

    fun undo() { if (canUndo) at-- }
    fun redo() { if (canRedo) at++ }

    /** Answers what was understood; there is a new version only when it changed something. */
    suspend fun say(text: String): ListEdited {
        val before = now
        val done = change(text, before.songs)
        val songs = songsOf(before.songs, done)
        if (done.did.isNotEmpty() && songs.map { it.id } != before.songs.map { it.id }) {
            versions = versions.take(at + 1) + Version(songs, before.said + text.trim(), done)
            at++
        }
        return done
    }

    /** All that was said, said again from the start: other songs of the same. */
    suspend fun again() {
        val said = now.said
        val made = SaidList(versions.first().songs)
        for (one in said) made.say(one)
        if (made.now.last == null) return
        versions = versions.take(at + 1) + Version(made.now.songs, said, made.now.last)
        at++
    }

    companion object {
        const val SONGS = 40

        /** Has what is said of [songs] at hand; what cannot be had now is done without. */
        suspend fun describe(songs: List<FullTrack>, most: Int = 1_000): Int? = SongInsights.asked("songsDescribe") {
            CoreRequests.songsDescribe(songs.mapNotNull { it.id }, androidx.compose.ui.text.intl.Locale.current.language, most)
        }

        suspend fun change(text: String, songs: List<FullTrack>, most: Int = SONGS): ListEdited = SongInsights.asked("soundsEdit") {
            describe(songs + LibraryEar.likes(), most = 300)
            CoreRequests.soundsEdit(text, songs.mapNotNull { it.toSong() }, LibraryEar.likedSongs(), most, Random.nextInt(Int.MAX_VALUE).toLong())
        } ?: ListEdited()

        /** The songs [done] leaves, as they were in [before] where they were there; what is nobody's song stays at its place. */
        internal fun songsOf(before: List<FullTrack>, done: ListEdited): List<FullTrack> {
            val there = before.filter { it.id != null }.groupBy { it.id }.mapValues { ArrayDeque(it.value) }
            val songs = done.songs.mapTo(ArrayList()) { song -> there[song.trackId]?.removeFirstOrNull() ?: song.toFullTrack() }
            before.withIndex().filter { it.value.id == null }.forEach { (i, song) -> songs.add(i.coerceAtMost(songs.size), song) }
            return songs
        }
    }
}
