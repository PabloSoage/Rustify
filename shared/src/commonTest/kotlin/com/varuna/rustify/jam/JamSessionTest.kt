package com.varuna.rustify.jam

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.platform.MemoryStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals

class JamSessionTest {
    /** Does what it is told, and writes down what it was told. */
    private class Deck : JamPlayer {
        val state = MutableStateFlow(JamPlayer.Now(emptyList(), 0, false, 0))
        val told = mutableListOf<String>()
        override val now get() = state.value
        override val changes: Flow<JamPlayer.Now> get() = state
        override var ask: ((String, Int?) -> Boolean)? = null
        private fun set(queue: List<FullTrack> = now.queue, index: Int = now.index, playing: Boolean = now.playing, at: Long = now.positionMs) {
            state.value = JamPlayer.Now(queue, index, playing, at)
        }
        override fun play() { told += "play"; set(playing = true) }
        override fun pause() { told += "pause"; set(playing = false) }
        override fun next() { if (ask?.invoke("next", null) != true) told += "next" }
        override fun previous() { told += "previous" }
        override fun jumpTo(index: Int) { if (ask?.invoke("jumpTo", index) != true) { told += "jumpTo $index"; set(index = index, at = 0) } }
        override fun seek(positionMs: Long) { told += "seek $positionMs"; set(at = positionMs) }
        override fun playAll(tracks: List<FullTrack>, index: Int, positionMs: Long) { told += "playAll ${tracks.size} $index"; set(tracks, index, true, positionMs) }
        override fun add(tracks: List<FullTrack>) { told += "add ${tracks.map { it.id }}" }
    }

    /** Hands over what the broker would have brought. */
    private class RoomCore : JamCore {
        val events = Channel<String>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()
        override fun newCode() = "\"h2bt7xc9p3xa\""
        override suspend fun join(configJson: String) = """{"success":true}"""
        override suspend fun poll(timeoutMs: Int): String = events.receive()
        override suspend fun publishState(stateJson: String) = """{"success":true}"""
        override suspend fun send(commandJson: String): String { sent += commandJson; return """{"success":true}""" }
        override suspend fun kick(id: String) = """{"success":true}"""
        override suspend fun leave() = """{"success":true}"""
    }

    private fun state(revision: Int, index: Int, playing: Boolean, atMs: Long, positionMs: Long) =
        """[{"type":"state","state":{"tracks":[{"id":"a"},{"id":"b"}],"index":$index,"playing":$playing,"positionMs":$positionMs,"atMs":$atMs,"revision":$revision}}]"""

    /** Its [leave] takes until [gate] opens, as over a slow connection. */
    private class SlowCore : JamCore {
        val calls = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        override fun newCode() = "\"h2bt7xc9p3xa\""
        override suspend fun join(configJson: String): String {
            calls += "join"
            return """{"success":true}"""
        }
        override suspend fun poll(timeoutMs: Int): String = awaitCancellation()
        override suspend fun publishState(stateJson: String) = """{"success":true}"""
        override suspend fun send(commandJson: String) = """{"success":true}"""
        override suspend fun kick(id: String) = """{"success":true}"""
        override suspend fun leave(): String {
            gate.await()
            calls += "leave"
            return """{"success":true}"""
        }
    }

    @Test
    fun aRoomLeftIsClosedBeforeTheNextOneOpens() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val core = SlowCore()
        val jam = JamSession(scope, core, Deck(), MemoryStore(), "test")
        scope.launch { jam.join("AAAA") }
        assertEquals(listOf("join"), core.calls)

        jam.leave()
        scope.launch { jam.join("BBBB") }
        assertEquals(listOf("join"), core.calls, "the second room waits")

        core.gate.complete(Unit)
        assertEquals(listOf("join", "leave", "join"), core.calls)
        assertEquals(JamSession.Role.GUEST, jam.ui.value.role)
        scope.cancel()
    }

    @Test
    fun aGuestPlaysWhatTheHostPlays() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val (core, deck) = RoomCore() to Deck()
        val jam = JamSession(scope, core, deck, MemoryStore(), "test")
        scope.launch { jam.join("AAAA") }
        core.events.trySend(state(1, 0, playing = true, atMs = 0, positionMs = 9_000))
        core.events.trySend(state(2, 1, playing = true, atMs = 0, positionMs = 1_000))
        // Older than what is known: a message that came late.
        core.events.trySend(state(1, 0, playing = true, atMs = 0, positionMs = 0))
        core.events.trySend(state(3, 1, playing = false, atMs = 0, positionMs = 60_000))
        assertEquals(listOf("playAll 2 0", "jumpTo 1", "seek 60000", "pause"), deck.told)
        scope.cancel()
    }

    @Test
    fun aGuestAsksTheHostToMove() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val (core, deck) = RoomCore() to Deck()
        val jam = JamSession(scope, core, deck, MemoryStore(), "test")
        scope.launch { jam.join("AAAA") }
        deck.next()
        deck.jumpTo(3)
        assertEquals(listOf("""{"type":"next"}""", """{"type":"jumpTo","index":3}"""), core.sent)
        assertEquals(emptyList(), deck.told, "nothing moves until the host does")
        jam.leave()
        deck.next()
        assertEquals(listOf("next"), deck.told)
        scope.cancel()
    }

    @Test
    fun aHostTakesTheSongsAGuestSuggests() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val (core, deck) = RoomCore() to Deck()
        scope.launch { JamSession(scope, core, deck, MemoryStore(), "test").host() }
        core.events.trySend("""[{"type":"command","command":{"command":{"type":"suggest","tracks":[{"id":"z"}]}}}]""")
        core.events.trySend("""[{"type":"command","command":{"command":{"type":"previous"}}}]""")
        assertEquals(listOf("add [z]", "previous"), deck.told)
        scope.cancel()
    }

    @Test
    fun aPlayingHostIsAheadByTheTimeInFlight() {
        val jam = JamSession(CoroutineScope(Dispatchers.Unconfined), RoomCore(), Deck(), MemoryStore(), "test")
        assertEquals(62_500L, jam.expectedPosition(60_000, atMs = 1_000, playing = true, nowMs = 3_500))
        assertEquals(60_000L, jam.expectedPosition(60_000, atMs = 1_000, playing = false, nowMs = 3_500), "paused")
        assertEquals(60_000L, jam.expectedPosition(60_000, atMs = 5_000, playing = true, nowMs = 3_500), "a clock ahead")
        assertEquals(60_000L, jam.expectedPosition(60_000, atMs = 0, playing = true, nowMs = 600_000), "a wild clock")
    }
}
