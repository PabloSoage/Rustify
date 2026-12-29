package com.varuna.rustify.sync

import com.varuna.rustify.platform.pageOrigin
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType

/** [MyServer.Door] to the server the page is from: the browser puts the session. */
object WebDoor : MyServer.Door {
    // Not httpClient(), whose requests leave for other sites.
    private val client by lazy { HttpClient(Js) }

    override suspend fun ask(method: String, path: String, body: String?, from: String?): MyServer.Answer {
        val answer = client.request(pageOrigin().trimEnd('/') + path) {
            this.method = HttpMethod.parse(method)
            from?.let { header(HttpHeaders.IfMatch, it) }
            body?.let { contentType(ContentType.Application.Json); setBody(it) }
        }
        return MyServer.Answer(answer.status.value, answer.bodyAsText(), answer.headers[HttpHeaders.ETag])
    }
}
