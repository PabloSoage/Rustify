package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Keeps nothing: what is tried is what is in memory. */
private object Nowhere : KeyValueStore {
    override fun getString(key: String): String? = null
    override fun putString(key: String, value: String?) = Unit
    override fun getBoolean(key: String, default: Boolean) = default
    override fun putBoolean(key: String, value: Boolean) = Unit
    override fun getLong(key: String, default: Long) = default
    override fun putLong(key: String, value: Long) = Unit
    override fun remove(key: String) = Unit
    override fun contains(key: String) = false
}

class ListEditsTest {
    private fun song(name: String, artist: String = "", ms: Int = 0, added: String? = null, uid: String? = null, bpm: Float? = null, key: Int? = null) = FullTrack(
        id = name, name = name, externalUri = "", explicit = false, durationMs = ms, isrc = "",
        artists = listOf(SimpleArtist(artist, artist, "")), album = null, addedAt = added, inList = InList(uid, null, bpm, key),
    )

    /** As the service does it: the entries go out, and in again right before that one. */
    private fun done(now: List<String>, moves: List<ListMove>): List<String> = moves.fold(now) { list, move ->
        val rest = list - move.uids.toSet()
        val at = move.before?.let(rest::indexOf) ?: rest.size
        rest.take(at) + move.uids + rest.drop(at)
    }

    @Test
    fun anyOrderIsReachedAndOneSongMovedIsOneMove() {
        val dice = Random(4)
        repeat(300) {
            val now = List(dice.nextInt(0, 30)) { "e$it" }
            val target = now.shuffled(dice)
            assertEquals(target, done(now, ListEdits.moves(now, target)))
        }
        val now = List(100) { "e$it" }
        assertEquals(listOf(ListMove(listOf("e70"), "e3")), ListEdits.moves(now, now.take(3) + "e70" + (now.drop(3) - "e70")))
        assertEquals(listOf(ListMove(listOf("e0", "e1"), null)), ListEdits.moves(now, now.drop(2) + now.take(2)))
        assertTrue(ListEdits.moves(now, now).isEmpty())
    }

    @Test
    fun aSongThatIsThereTwiceIsTwoEntries() {
        val now = listOf(song("a", uid = "1"), song("b", uid = "2"), song("a", uid = "3"))
        assertEquals(listOf("2", "1", "3") to listOf("c", "a"), ListEdits.matched(now, listOf("b", "a", "a", "c", "a")))
    }

    @Test
    fun whatIsNotKnownGoesLastBothWays() {
        val songs = listOf(song("Ñu", "Zoo", 3, null), song("élan", "abba", 1, "2024"), song("Zed", "", 2, "2023"))
        assertEquals(listOf(1, 0, 2), ListEdits.sorted(songs, ListSort.TITLE, false))
        assertEquals(listOf(2, 1, 0), ListEdits.sorted(songs, ListSort.ADDED, false))
        assertEquals(listOf(1, 2, 0), ListEdits.sorted(songs, ListSort.ADDED, true))
        assertEquals(listOf(1, 0, 2), ListEdits.sorted(songs, ListSort.ARTIST, false))
        assertEquals(listOf(2, 1, 0), ListEdits.sorted(songs, ListSort.OWN, true))
    }

    @Test
    fun keysAreCountedRoundTheCircle() {
        // C major to G major, to A minor, to F sharp major, and 12B to 1B.
        assertEquals(listOf(1, 1, 6), listOf(7, 21, 6).map { Fit.apart(0, it) })
        assertEquals(1, Fit.apart(4, 11))
        for (a in 0 until 24) for (b in 0 until 24) assertEquals(Fit.apart(a, b), Fit.apart(b, a))
        assertTrue(Fit(1, 5).of(Sounding(120f, 0), Sounding(62f, 7))!!)
        assertFalse(Fit(0, 5).of(Sounding(120f, 0), Sounding(120f, 7))!!)
        assertNull(Fit().of(Sounding(120f, null), Sounding(120f, 7)))
        val sounds = listOf(Sounding(120f, 0), Sounding(90f, 6), Sounding(125f, 7), null, Sounding(120f, 0))
        assertEquals(listOf(4, 2), ListEdits.wouldFollow(0, sounds, Fit()))
    }

    @Test
    fun changesMadeTogetherAreOneVersionAndTheFirstStays() {
        val first = ListPast().with(listOf("a", "b", "c"), mapOf("a" to "A", "b" to "B", "c" to "C"), emptyList(), 0)!!
        assertNull(first.with(listOf("a", "b", "c"), emptyMap(), emptyList(), 5))
        val second = first.with(listOf("a", "c"), emptyMap(), emptyList(), 1_000)!!.with(listOf("d", "a", "c"), mapOf("d" to "D"), listOf("Ana"), 2_000)!!
        assertEquals(listOf(1, 2), second.versions.map { it.changes })
        assertEquals(ListChange(listOf("D"), listOf("B"), false), second.change(1))
        val third = second.with(listOf("c", "d", "a"), emptyMap(), emptyList(), 9_000_000)!!
        assertEquals(ListChange(emptyList(), emptyList(), true), third.change(2))
        assertEquals("B", third.name("b"))
    }

    @Test
    fun whatIsSprinkledComesEveryFewSongs() {
        assertEquals(listOf(1, 2, 9, 3, 4, 8, 5), ListEdits.sprinkled(listOf(1, 2, 3, 4, 5), listOf(9, 8, 7), 2))
        assertEquals(listOf(1), ListEdits.sprinkled(listOf(1), listOf(9), 4))
    }

    @Test
    fun aFolderNeverGoesIntoItself() {
        ListWays.load(Nowhere)
        val a = ListWays.newFolder("a")
        val b = ListWays.newFolder("b", a.id)
        ListWays.put("one", a.id)
        ListWays.put("two", b.id)
        ListWays.putFolder(a.id, b.id)
        assertEquals(listOf("one", "two"), ListWays.listsIn(a.id))
        ListWays.put("one", b.id)
        ListWays.removeFolder(b.id)
        assertEquals(listOf("two", "one"), ListWays.folders.single().lists)
        ListWays.change("one") { it.copy(mixed = true) }
        ListWays.forget("one")
        assertEquals(listOf("two") to emptyMap(), ListWays.folders.single().lists to ListWays.all)
    }

    @Test
    fun whatOneMovesOutOfAFolderOfSpotifysStaysOut() {
        ListWays.load(Nowhere)
        ListWays.folders.toList().forEach { ListWays.removeFolder(it.id) }
        val own = ListWays.newFolder("own")
        fun list(id: String) = SimplePlaylist(id = id, name = id, images = emptyList(), externalUri = "")
        val there = listOf(SavedFolder("s1", "Trips", playlists = listOf(list("a"), list("b"), list("c"))), SavedFolder("s2", "Sea", "s1"))
        fun of(id: String) = ListWays.folders.first { it.id == id }.lists
        ListWays.fromSpotify(there)
        assertEquals(listOf("a", "b", "c"), ListWays.listsIn("s1"))
        ListWays.put("a", own.id)
        ListWays.put("b", null)
        ListWays.put("c", "s2")
        repeat(2) { ListWays.fromSpotify(there) }
        assertEquals(listOf(listOf("a"), emptyList(), listOf("c")), listOf(of(own.id), of("s1"), of("s2")))
        ListWays.put("b", "s1")
        ListWays.fromSpotify(there)
        assertEquals(listOf("b"), of("s1"))
        ListWays.fromSpotify(emptyList())
        assertEquals(listOf(own.id), ListWays.folders.map { it.id })
        ListWays.removeFolder(own.id)
    }
}
