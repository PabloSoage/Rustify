// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/HomeAssistant.kt
package com.varuna.rustify.ui

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.mcp.McpToolError
import com.varuna.rustify.mcp.Orders
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlayerController
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * This player as a device in Home Assistant, over the house's own MQTT broker (`core_engine/src/home.rs`): what plays, its
 * cover, and buttons that are [Orders].
 */
object HomeAssistant {
    @Serializable
    data class Broker(
        val host: String, val port: Int, val tls: Boolean = false, val user: String = "", val password: String = "",
        val id: String = "", val name: String = "", val volume: Boolean = false,
    ) {
        val address get() = "${if (tls) "mqtts" else "mqtt"}://$host:$port"
    }

    @Serializable
    data class Order(val `do`: String, val value: String? = null)

    @Serializable
    data class News(val connected: Boolean = false, val problem: String? = null, val orders: List<Order> = emptyList())

    /** Whether it is connected, and why not; null while it is off. */
    val now = MutableStateFlow<News?>(null)

    private const val ADDRESS = "home_broker"
    private const val USER = "home_user"
    /** Among `SETTINGS_SECRETS`. */
    const val PASSWORD = "home_password"
    private const val ID = "home_id"

    private val chosen = MutableStateFlow<Broker?>(null)
    private var following: Job? = null

    /** `192.168.1.4`, `ha.local:1884` or `mqtts://broker:8883`; null for anything else. */
    fun address(typed: String): Broker? {
        val text = typed.trim().trimEnd('/')
        val scheme = text.substringBefore("://", "mqtt").lowercase()
        val tls = when (scheme) { "mqtt", "tcp" -> false; "mqtts", "ssl" -> true; else -> return null }
        val rest = text.substringAfter("://")
        val inside = rest.substringBefore(']', "")
        val host = if (rest.startsWith("[")) inside.drop(1) else rest.substringBefore(':')
        val after = if (rest.startsWith("[")) rest.substringAfter(']') else rest.removePrefix(host)
        val port = if (after.isEmpty()) (if (tls) 8883 else 1883) else after.removePrefix(":").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return Broker(host, port, tls).takeIf { host.isNotEmpty() && host.none { it.isWhitespace() || it in "/@?#" } }
    }

    fun kept(prefs: KeyValueStore): Broker? =
        address(prefs.getString(ADDRESS).orEmpty())?.copy(user = prefs.getString(USER).orEmpty(), password = prefs.getString(PASSWORD).orEmpty())

    fun choose(prefs: KeyValueStore, broker: Broker?) {
        prefs.putString(ADDRESS, broker?.address)
        prefs.putString(USER, broker?.user)
        prefs.putString(PASSWORD, broker?.password)
        chosen.value = broker
    }

    /** From when the app is up, for as long as it lives. */
    fun follow(player: PlayerController, platform: AppPlatform, name: String, scope: CoroutineScope) {
        if (following != null) return
        val prefs = platform.prefs()
        chosen.value = kept(prefs)
        following = scope.launch {
            var before = false
            chosen.collectLatest { broker ->
                if (broker == null) {
                    now.value = null
                    // Only when it was on: the device goes from the house with it.
                    if (before) quietly { CoreRequests.homeLeave(forget = true) }
                    before = false
                    return@collectLatest
                }
                before = true
                now.value = News()
                val id = prefs.getString(ID) ?: Random.nextBytes(6).toHexString().also { prefs.putString(ID, it) }
                quietly { 
                    val whole = broker.copy(id = id, name = name, volume = Orders.host?.volume != null)
                    CoreRequests.homeJoin(RustifyJson.encodeToJsonElement(Broker.serializer(), whole) as JsonObject)
                } ?: return@collectLatest
                launch { tell(player) }
                while (true) {
                    val news = quietly { RustifyJson.decodeFromJsonElement(News.serializer(), CoreRequests.homePoll(30_000)) }
                    if (news == null) delay(5_000) else {
                        now.value = news.copy(orders = emptyList())
                        news.orders.forEach { obey(it) }
                    }
                }
            }
        }
    }

    private suspend fun obey(order: Order) {
        try {
            Orders.run(listOfNotNull(order.`do`, order.value))
        } catch (e: McpToolError) {
            Log.w("HomeAssistant", "an order could not be done: ${e.message}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("HomeAssistant", "an order could not be done", e)
        }
    }

    private suspend fun tell(player: PlayerController) {
        // The position is told with each change, not as it moves: the house knows since when.
        player.state.distinctUntilChangedBy { listOf(it.currentTrack?.id, it.isPlaying, it.currentTrack?.name) }.collectLatest { st ->
            // A song changing goes through several states at once.
            delay(300)
            quietly { CoreRequests.homeState(state(st, Orders.host?.volume)) }
        }
    }

    internal fun state(st: AudioPlayerState, volume: Float?): JsonObject = buildJsonObject {
        val track = st.currentTrack
        put("title", track?.name.orEmpty())
        put("artist", track?.artists.orEmpty().joinToString(", ") { it.name })
        put("album", track?.album?.name.orEmpty())
        // A file of this device means nothing to the house.
        put("cover", track?.effectiveCoverUrl()?.takeIf { it.startsWith("https://") }.orEmpty())
        put("playing", st.isPlaying)
        put("position", st.positionMs / 1000)
        put("duration", st.durationMs / 1000)
        volume?.let { put("volume", (it * 100).toInt()) }
    }

    private suspend fun <T> quietly(what: suspend () -> T): T? = try {
        what()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("HomeAssistant", "not told", e)
        null
    }
}
