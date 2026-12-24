package com.varuna.rustify.jam

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.engine.EngineCommand
import com.varuna.rustify.engine.EngineEvent
import com.varuna.rustify.engine.PlayerBackend
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.platform.MemoryStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals

class JamSessionTest {
    private class SilentBackend : PlayerBackend {
        override suspend fun startEngine() = """{"success":true}"""
        override fun send(command: EngineCommand) = Unit
        override fun events(): Flow<EngineEvent> = emptyFlow()
        override fun reduce(stateJson: String, actionJson: String) = """{"state":$stateJson,"effects":[]}"""
        override suspend fun resolveAudio(videoId: String, prefsJson: String) = """{"success":false}"""
        override fun registerTrackMetadata(track: FullTrack) = Unit
        override suspend fun resolveYouTubeId(spotifyId: String) = ""
        override suspend fun recordPlay(eventJson: String) = """{"success":true}"""
        override suspend fun trackPlace(trackId: String) = -1L
        override suspend fun recordTrackPlace(trackId: String, positionMs: Long, durationMs: Long) = """{"success":true}"""
        override suspend fun forgetTrackPlace(trackId: String) = """{"success":true}"""
    }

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
        val jam = JamSession(scope, core, QueuePlayer(scope, SilentBackend()), MemoryStore(), "test")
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
}
