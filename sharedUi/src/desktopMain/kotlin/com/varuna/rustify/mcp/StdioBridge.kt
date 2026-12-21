// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/mcp/StdioBridge.kt
package com.varuna.rustify.mcp

import java.io.BufferedReader
import java.io.File
import java.io.PrintStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `Rustify --mcp`: the MCP stdio transport for agents that launch their servers as a process. Each
 * line on stdin is one JSON-RPC message, relayed to the running app's loopback endpoint
 * ([DesktopMcp]) with the token from [DesktopMcp.ENDPOINT_FILE]; each answer goes out as one line.
 *
 * It holds no player of its own and loads no core: the music keeps playing in the app's window,
 * and closing the agent closes only this relay. When the app is not running, [launchApp] (if given)
 * starts it once; when it runs with the endpoint off, each request is answered with an error saying
 * where to turn it on, so the agent can tell the user rather than hang.
 */
class StdioBridge(
    private val dataDir: File,
    private val launchApp: (() -> Unit)? = null,
    private val waitForAppMs: Long = 30_000,
) {
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .version(HttpClient.Version.HTTP_1_1)
        .build()
    private var launched = false

    fun run(input: BufferedReader, output: PrintStream) {
        while (true) {
            val line = input.readLine() ?: return
            if (line.isBlank()) continue
            val answer = relay(line)
            if (answer != null) {
                output.println(answer)
                output.flush()
            }
        }
    }

    /** One message's answer, or null for a notification (or a request the app answered with nothing). */
    internal fun relay(message: String): String? {
        val endpoint = endpoint() ?: return refusal(message, NOT_ENABLED)
        val response = send(endpoint, message).getOrElse { failure ->
            // A file left behind by an app that crashed or was killed names a port nobody listens on:
            // that is "not running", and the app is started as if the file were not there.
            if (failure !is java.net.ConnectException) {
                return refusal(message, "Rustify did not answer (${failure.message ?: failure::class.simpleName}). Is it still running?")
            }
            val fresh = if (appRunning()) null else launchAndWait(stale = endpoint)
            fresh?.let { send(it, message).getOrNull() } ?: return refusal(message, NOT_ENABLED)
        }
        return when (response.statusCode()) {
            200 -> response.body().replace("\r", "").replace("\n", " ")
            202 -> null
            401 -> refusal(message, "Rustify refused the token in ${DesktopMcp.ENDPOINT_FILE}; restart the agent")
            else -> refusal(message, "Rustify answered HTTP ${response.statusCode()}")
        }
    }

    private fun send(endpoint: DesktopMcp.Endpoint, message: String): Result<HttpResponse<String>> = runCatching {
        val request = HttpRequest.newBuilder(URI.create(endpoint.url))
            .timeout(Duration.ofSeconds(75))
            .header("Authorization", "Bearer ${endpoint.token}")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(message))
            .build()
        http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    // Running with the endpoint off: say so at once, rather than start a second launch that hands over
    // to the first and then wait for a file that will not come.
    private fun endpoint(): DesktopMcp.Endpoint? = read() ?: if (appRunning()) null else launchAndWait(stale = null)

    private fun appRunning(): Boolean = com.varuna.rustify.ui.SingleInstance.isRunning(dataDir)

    /** Starts the app (once per bridge) and waits for an endpoint other than [stale]. */
    private fun launchAndWait(stale: DesktopMcp.Endpoint?): DesktopMcp.Endpoint? {
        val launch = launchApp ?: return null
        if (launched) return null
        launched = true
        runCatching { launch() }
        val deadline = System.currentTimeMillis() + waitForAppMs
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(250)
            read()?.takeIf { it != stale }?.let { return it }
        }
        return null
    }

    private fun read(): DesktopMcp.Endpoint? {
        val lines = runCatching { File(dataDir, DesktopMcp.ENDPOINT_FILE).takeIf { it.isFile }?.readLines() }.getOrNull() ?: return null
        val url = lines.getOrNull(0)?.trim()?.takeIf { it.startsWith("http://127.0.0.1:") } ?: return null
        val token = lines.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return DesktopMcp.Endpoint(url, token)
    }

    /** A JSON-RPC error for a request; nothing for a notification, which expects no answer. */
    private fun refusal(message: String, why: String): String? {
        val id = runCatching { (json.parseToJsonElement(message) as? JsonObject)?.get("id") }.getOrNull() ?: return null
        if (id is kotlinx.serialization.json.JsonNull) return null
        return json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("error", buildJsonObject {
                    put("code", SERVER_UNAVAILABLE)
                    put("message", JsonPrimitive(why))
                })
            },
        )
    }

    companion object {
        const val SERVER_UNAVAILABLE = -32000
        const val NOT_ENABLED = "Rustify is not running with AI agent control on. Open Rustify, go to " +
            "Settings → General → AI agents (MCP) and turn it on."
        private val json = Json
    }
}
