// sharedUi/src/wasmJsMain/kotlin/com/varuna/rustify/ui/WebMcp.kt
@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)

package com.varuna.rustify.ui

import com.varuna.rustify.ui.screens.SettingsCard
import com.varuna.rustify.ui.screens.SettingsTitle
import com.varuna.rustify.ui.screens.Hint
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.mcp.McpHost
import com.varuna.rustify.mcp.rustifyMcpServer
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.desktop_mcp_copied
import com.varuna.rustify.ui.resources.desktop_mcp_copy_config
import com.varuna.rustify.ui.resources.desktop_mcp_enable
import com.varuna.rustify.ui.resources.desktop_mcp_listening
import com.varuna.rustify.ui.resources.desktop_mcp_section
import com.varuna.rustify.ui.resources.web_mcp_enable_desc
import com.varuna.rustify.ui.resources.web_mcp_failed
import com.varuna.rustify.ui.screens.SettingSwitchRow
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.optString
import com.varuna.rustify.util.parseObject
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.compose.resources.stringResource

/** The answer as `status` and body in one string: `200 {…}`; `0 ` when the server did not answer. */
private fun request(method: String, path: String, body: String?): Promise<JsString> = js(
    """fetch(path, { method: method, body: body === null ? undefined : body, headers: body === null ? {} : { 'Content-Type': 'application/json' } })
        .then(function(r) { return r.text().then(function(t) { return r.status + ' ' + t; }); }, function() { return '0 '; })"""
)

internal suspend fun askServer(method: String, path: String, body: String? = null): Pair<Int, String> {
    val answer = request(method, path, body).await<JsString>().toString()
    return (answer.substringBefore(' ').toIntOrNull() ?: 0) to answer.substringAfter(' ')
}

/** What the agents' tools act on here: this page's player (docs serie-4.x/34). */
class WebMcpHost(
    override val player: PlayerController,
    private val queue: QueuePlayer,
    override val filesDir: AppFile,
    private val openToken: (String) -> Unit,
) : McpHost {
    override fun repository(): SpotifyRepository? = SpotifyRepository.instance

    override fun openLink(url: String): Boolean {
        val token = runCatching { LinkTarget.tokenOf(url.trim(), com.varuna.rustify.util.AppLinksHosts.verifiedHosts) }.getOrNull() ?: return false
        openToken(token)
        return true
    }

    override val volume: Float get() = queue.ui.value.volume
    override fun setVolume(level: Float): Boolean {
        queue.setVolume(level)
        return true
    }
}

/**
 * This page as the one that answers the agents the server lets in (`server/src/mcp.rs`): it asks for
 * messages in a long request, runs each through the same server the desktop has, and posts the
 * answer. With it off, the server says so and the page asks again every [OFF_MS], or as soon as
 * Settings turns it on.
 */
object WebMcp {
    private const val OFF_MS = 60_000L
    private const val RETRY_MS = 5_000L
    private val turnedOn = Channel<Unit>(Channel.CONFLATED)
    private val page = kotlin.uuid.Uuid.random().toString()

    data class State(val enabled: Boolean, val token: String?)

    private fun read(answer: Pair<Int, String>): State? {
        if (answer.first != 200) return null
        val o = runCatching { parseObject(answer.second) }.getOrNull() ?: return null
        return State((o["enabled"] as? JsonPrimitive)?.booleanOrNull == true, (o["token"] as? JsonPrimitive)?.contentOrNull)
    }

    /** Null when the server did not answer. */
    suspend fun state(): State? = read(askServer("GET", "api/mcp"))

    suspend fun set(enabled: Boolean): State? =
        read(askServer("POST", "api/mcp", buildJsonObject { put("enabled", enabled) }.toString()))
            .also { if (it?.enabled == true) turnedOn.trySend(Unit) }

    suspend fun serve(host: McpHost, version: String) {
        val server = rustifyMcpServer(host, version)
        while (true) {
            val (status, body) = askServer("GET", "api/mcp/next?page=$page&playing=${host.player.state.value.isPlaying}")
            when (status) {
                200 -> {
                    val message = runCatching { parseObject(body) }.getOrNull() ?: continue
                    val answer = try {
                        withTimeoutOrNull(CALL_MS) { server.handle(message["message"].optString()) }.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("WebMcp", "an MCP call failed", e)
                        ""
                    }
                    askServer("POST", "api/mcp/answer/${message["id"].optString()}", answer)
                }
                204 -> Unit
                410 -> withTimeoutOrNull(OFF_MS) { turnedOn.receive() }
                else -> delay(RETRY_MS)
            }
        }
    }

    private const val CALL_MS = 55_000L

    /** The entry an agent that speaks HTTP reads, with this server's address and the token. */
    fun clientConfig(url: String, token: String): String = CONFIG.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            putJsonObject("mcpServers") {
                putJsonObject("rustify") {
                    put("type", "http")
                    put("url", url)
                    putJsonObject("headers") { put("Authorization", "Bearer $token") }
                }
            }
        },
    )

    private val CONFIG = kotlinx.serialization.json.Json { prettyPrint = true }
}

/** Settings, Integrations: AI agents over the server's `/mcp`, answered by the page that is open. */
@Composable
internal fun WebMcpSection() {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<WebMcp.State?>(null) }
    val failed = stringResource(Res.string.web_mcp_failed)
    val copied = stringResource(Res.string.desktop_mcp_copied)
    LaunchedEffect(Unit) { state = WebMcp.state() }
    val url = "${pageOrigin()}/mcp"
    SettingsTitle(stringResource(Res.string.desktop_mcp_section))
    SettingsCard {
        SettingSwitchRow(
            title = stringResource(Res.string.desktop_mcp_enable),
            desc = stringResource(Res.string.web_mcp_enable_desc),
            checked = state?.enabled == true,
            onChange = { on ->
                scope.launch {
                    val now = WebMcp.set(on)
                    if (now != null) state = now else platform.toast(failed)
                }
            },
        )
        state?.token?.let { token ->
            Spacer(Modifier.height(8.dp))
            Hint(stringResource(Res.string.desktop_mcp_listening, url))
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    platform.copyToClipboard("Rustify MCP", WebMcp.clientConfig(url, token))
                    platform.toast(copied)
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentColor),
            ) { Text(stringResource(Res.string.desktop_mcp_copy_config), color = Color.Black) }
        }
    }
}
