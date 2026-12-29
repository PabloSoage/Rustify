package com.varuna.rustify.player

import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SessionAsk
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.pageOrigin
import com.varuna.rustify.studio.AbxPair
import com.varuna.rustify.studio.Taken
import com.varuna.rustify.ui.appFileOfUri
import com.varuna.rustify.ui.fullPath
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The server listens (`server/src/hear.rs`): the page only says to what. */
object WebEars : Ears {
    // Not httpClient(), whose requests leave for other sites: this one is for the server itself.
    private val client by lazy { HttpClient(Js) }

    private suspend fun ask(what: String, trackId: String, url: String, parts: Boolean = false, atMs: Long = 0, take: Taken? = null): HttpResponse =
        client.post(pageOrigin() + "api/hear") {
            setBody(buildJsonObject { put("what", what); put("trackId", trackId); put("uri", url); put("parts", parts); put("atMs", atMs); take?.let { put("take", RustifyJson.encodeToJsonElement(Taken.serializer(), it)) } }.toString())
        }.also { check(it.status.isSuccess()) { "the server answered ${it.status.value}" } }

    override suspend fun listen(trackId: String, url: String): SongInsight? =
        RustifyJson.decodeFromString(SongInsight.serializer().nullable, ask("insight", trackId, url).bodyAsText())

    override suspend fun takeVoice(dir: String, trackId: String, url: String, parts: Boolean) {
        ask("voice", trackId, url, parts)
    }

    // The server's core reads the music it offers by its path there.
    override suspend fun <T> readable(trackId: String, url: String, block: suspend (String) -> T): T =
        block(TrackRef.localUriOf(trackId)?.let { appFileOfUri(it) }?.fullPath ?: url)

    // Only to recognise it: the page has no folder to cut it into (`AppServices.writeFolder`).
    override suspend fun session(ask: SessionAsk, url: String) {
        ask("session", ask.trackId, url)
    }

    override suspend fun abx(dir: String, url: String, atMs: Long, take: Taken): AbxPair =
        RustifyJson.decodeFromString(ask("abx", "abx", url, atMs = atMs, take = take).bodyAsText())
}
