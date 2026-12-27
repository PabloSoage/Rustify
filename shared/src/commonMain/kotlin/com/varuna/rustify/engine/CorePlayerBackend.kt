// shared/src/commonMain/kotlin/com/varuna/rustify/engine/CorePlayerBackend.kt
package com.varuna.rustify.engine

import com.varuna.rustify.bridge.CoreCall
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * [PlayerBackend] where the core's own engine plays: the desktop and iOS. The core is built with
 * `desktop-audio`, whose cpal output is WASAPI, ALSA or CoreAudio.
 */
object CorePlayerBackend : PlayerBackend {
    /** The name of the output the engine plays through; null when the system has none. */
    suspend fun outputDevice(): String? =
        (Json.parseToJsonElement(CoreCall.call("engineOutputDevice")) as? JsonPrimitive)?.takeIf { it.isString }?.content

    override suspend fun startEngine(): String = CoreCall.call("engineStart")

    override fun send(command: EngineCommand) {
        // Queues and returns: memory only, fine on the main thread.
        CoreCall.callBlocking(
            "engineSend",
            buildJsonObject { put("command", Json.parseToJsonElement(command.toJson())) },
        )
    }

    /**
     * Every event, for as long as the collector is active. One collector at a time: the engine has a
     * single event queue and two readers would split it between them.
     */
    override fun events(): Flow<EngineEvent> = flow {
        while (currentCoroutineContext().isActive) {
            val raw = CoreCall.callBlocking("enginePoll", buildJsonObject { put("timeoutMs", 1_000) })
            EngineEvent.parse(raw)?.let { emit(it) }
        }
    }.flowOn(Dispatchers.IO)

    override fun reduce(stateJson: String, actionJson: String): String =
        NativeEngine.playerReduceNative(stateJson, actionJson)

    override fun registerTrackMetadata(track: FullTrack) {
        val id = track.id ?: return
        val artists = JsonArray(track.artists.map { JsonPrimitive(it.name) }).toString()
        NativeEngine.registerTrackMetadataNative(id, track.name, artists, track.durationMs, track.isrc)
    }

    override suspend fun resolveYouTubeId(spotifyId: String): String = NativeEngine.resolveYouTubeId(spotifyId, "")

    override suspend fun recordPlay(eventJson: String): String = NativeEngine.recordPlay(eventJson)

    override suspend fun resolveAudio(videoId: String, prefsJson: String): String =
        NativeEngine.resolveInnertubeAudio(videoId, prefsJson)

    override suspend fun trackPlace(trackId: String): Long = NativeEngine.trackPlace(trackId)

    override suspend fun recordTrackPlace(trackId: String, positionMs: Long, durationMs: Long): String =
        NativeEngine.recordTrackPlace(trackId, positionMs, durationMs)

    override suspend fun forgetTrackPlace(trackId: String): String = NativeEngine.forgetTrackPlace(trackId)
}
