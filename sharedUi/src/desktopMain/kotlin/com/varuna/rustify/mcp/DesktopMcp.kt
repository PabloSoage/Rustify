// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/mcp/DesktopMcp.kt
package com.varuna.rustify.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.SingleInstance
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The desktop's MCP endpoint (docs `serie-4.x/34`): AI agents on this computer control the running
 * Rustify through [McpServer], over MCP's Streamable HTTP transport, at `http://127.0.0.1:<port>/mcp`.
 *
 * Off unless Settings turns it on ([ENABLED]). When on, four things hold, each on its own:
 * - the socket is bound to **127.0.0.1**, never another interface (the same loopback-only rule as
 *   the single-instance socket and the DJ's model server: this is not a second `server::lan`);
 * - every request carries `Authorization: Bearer <token>`, a random token written with the port to
 *   [ENDPOINT_FILE] readable only by this user ([SingleInstance.writePrivately]), new on every start;
 * - a request whose `Host` is not loopback, or that a browser sent from a page (`Origin` other than
 *   loopback), is refused before the token is looked at — DNS rebinding finds nothing to talk to;
 * - bodies are bounded and every call has a deadline, so a stuck agent cannot hold the player.
 *
 * Agents that only speak stdio run the app's own launcher with `--mcp` ([StdioBridge]), which reads
 * the same file and relays.
 */
object DesktopMcp {
    private const val TAG = "DesktopMcp"

    /** Settings' switch. */
    const val ENABLED = "desktop_mcp_enabled"

    /** The URL and the token, one per line, for the stdio bridge and for whoever configures an agent. */
    const val ENDPOINT_FILE = "mcp.endpoint"

    /** Tried first so an agent's configuration keeps working across restarts; any free port otherwise. */
    const val PREFERRED_PORT = 39_517

    private const val MAX_BODY = 1 shl 20
    private const val CALL_TIMEOUT_MS = 60_000L

    private var dataDir: File? = null
    private var serverFactory: (() -> McpServer)? = null
    private var http: HttpServer? = null
    private val _endpoint = MutableStateFlow<Endpoint?>(null)

    /** Where it listens now, or null when off. */
    val endpoint: StateFlow<Endpoint?> = _endpoint.asStateFlow()

    data class Endpoint(val url: String, val token: String)

    /** What the endpoint serves and where its file goes; called once, by the window, before [apply]. */
    @Synchronized
    fun install(dataDir: File, server: () -> McpServer) {
        this.dataDir = dataDir
        this.serverFactory = server
    }

    /** Opens or closes the endpoint to match Settings. */
    @Synchronized
    fun apply(enabled: Boolean) {
        if (enabled == (http != null)) return
        if (enabled) start() else stop()
    }

    @Synchronized
    fun stop() {
        http?.stop(0)
        http = null
        _endpoint.value = null
        dataDir?.let { runCatching { File(it, ENDPOINT_FILE).delete() } }
    }

    private fun start() {
        val dir = dataDir ?: return
        val server = serverFactory?.invoke() ?: return
        val token = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val socket = try {
            HttpServer.create(InetSocketAddress(SingleInstance.LOOPBACK, PREFERRED_PORT), 8)
        } catch (_: BindException) {
            HttpServer.create(InetSocketAddress(SingleInstance.LOOPBACK, 0), 8)
        } catch (e: IOException) {
            Log.w(TAG, "the MCP endpoint could not open: ${e.message}")
            return
        }
        val port = socket.address.port
        socket.executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "rustify-mcp").apply { isDaemon = true } }
        socket.createContext("/mcp") { exchange -> exchange.use { serve(it, server, token, port) } }
        socket.createContext("/") { exchange -> exchange.use { reply(it, 404, null) } }
        socket.start()
        http = socket
        val endpoint = Endpoint("http://127.0.0.1:$port/mcp", token)
        runCatching { SingleInstance.writePrivately(File(dir, ENDPOINT_FILE), "${endpoint.url}\n$token\n") }
            .onFailure { Log.w(TAG, "could not write $ENDPOINT_FILE: ${it.message}") }
        _endpoint.value = endpoint
        Log.i(TAG, "MCP endpoint open at ${endpoint.url}")
    }

    private fun serve(exchange: HttpExchange, server: McpServer, token: String, port: Int) {
        val headers = exchange.requestHeaders
        if (!loopbackHost(headers.getFirst("Host"), port) || !loopbackOrigin(headers.getFirst("Origin"))) {
            return reply(exchange, 403, null)
        }
        val offered = headers.getFirst("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
        if (!MessageDigest.isEqual(offered.toByteArray(), token.toByteArray())) {
            Log.w(TAG, "an MCP request with a wrong or missing token was refused")
            exchange.responseHeaders.add("WWW-Authenticate", "Bearer")
            return reply(exchange, 401, null)
        }
        when (exchange.requestMethod) {
            "POST" -> Unit
            // No server-initiated stream and no sessions to end: the transport allows saying so.
            "GET", "DELETE" -> {
                exchange.responseHeaders.add("Allow", "POST")
                return reply(exchange, 405, null)
            }
            else -> return reply(exchange, 405, null)
        }
        val body = exchange.requestBody.use { input ->
            val bytes = input.readNBytes(MAX_BODY + 1)
            if (bytes.size > MAX_BODY) return reply(exchange, 413, null)
            bytes.toString(Charsets.UTF_8)
        }
        // The player and the screens' state live on the window's thread: the tools run there, as a tap would.
        val answer = runCatching {
            runBlocking(Dispatchers.Main) { withTimeout(CALL_TIMEOUT_MS) { server.handle(body) } }
        }.getOrElse { e ->
            Log.w(TAG, "an MCP call failed", e)
            return reply(exchange, 500, null)
        }
        if (answer == null) reply(exchange, 202, null) else reply(exchange, 200, answer)
    }

    private fun reply(exchange: HttpExchange, status: Int, json: String?) {
        if (json == null) {
            exchange.sendResponseHeaders(status, -1)
            return
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    internal fun loopbackHost(host: String?, port: Int): Boolean {
        val h = host?.trim()?.lowercase() ?: return false
        return h == "127.0.0.1:$port" || h == "localhost:$port" || h == "127.0.0.1" || h == "localhost"
    }

    /** No `Origin` is a program, not a page; one from a loopback page is the user's own tool. */
    internal fun loopbackOrigin(origin: String?): Boolean {
        val o = origin?.trim()?.lowercase() ?: return true
        return Regex("""^https?://(127\.0\.0\.1|localhost)(:\d{1,5})?$""").matches(o)
    }
}
