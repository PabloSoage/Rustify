package com.varuna.rustify.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FeedItem
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.mcp.AppHost
import com.varuna.rustify.mcp.Orders
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a rule starts, or a tag. With nothing set, the music goes on where it was left. */
@Serializable
data class Something(
    /** A song, an album, an artist or a playlist. */
    val link: String? = null,
    val station: FeedItem? = null,
    val pause: Boolean = false,
    /** What it is called on screen; empty for going on and for stopping. */
    val name: String = "",
) {
    /** False when there was nothing to start. Main thread. */
    suspend fun play(player: PlayerController): Boolean {
        when {
            pause -> player.pause()
            station != null -> player.loadPlaylist(listOf(station.toFullTrack()), 0)
            link != null -> Orders.play(LinkTarget.parse(link) ?: return false)
            else -> {
                // The last queue is read from disk after the player is made.
                repeat(40) {
                    if (player.state.value.currentTrack != null) {
                        player.play()
                        return true
                    }
                    delay(200)
                }
                return false
            }
        }
        return true
    }
}

/**
 * Things to do by themselves: at an hour on some days, or when a loudspeaker or a car is connected.
 * Waking for them is the platform's ([AppServices.wakeForRules], [AppServices.ruleDevices]).
 */
object Rules {
    @Serializable
    data class Rule(
        val id: String,
        val on: Boolean = true,
        /** The output whose connection starts it, by its name; null for the hour. */
        val device: String? = null,
        /** Minutes since midnight. */
        val at: Int = 8 * 60,
        /** Bits from Monday; none is once, at the next one. */
        val days: Int = 0b11111,
        val what: Something = Something(),
        /** When it is due next, ms since the epoch. */
        val next: Long? = null,
        /** When it last started something. */
        val done: Long = 0,
    )

    private const val KEY = "rules"
    /** Later than this it is not the hour any more: a computer that slept. */
    private const val LATE_MS = 5 * 60_000L
    /** A car that starts drops the phone and takes it back: that is not getting in twice. */
    internal const val AGAIN_MS = 20 * 60_000L
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    var list by mutableStateOf<List<Rule>>(emptyList())
        private set

    fun load(prefs: KeyValueStore): List<Rule> =
        prefs.getString(KEY)?.let { runCatching { json.decodeFromString<List<Rule>>(it) }.getOrNull() }.orEmpty().also { list = it }

    /** Keeps [rules] and has the device wake for the first one due. Call again at start-up, and when the clock changes. */
    suspend fun set(prefs: KeyValueStore, services: AppServices, rules: List<Rule>) {
        val zone = deviceZoneOffsetsJson()
        list = rules.map { if (it.on && it.device == null) it.copy(next = CoreRequests.alarmNext(zone, it.at, it.days)) else it.copy(next = null) }
        prefs.putString(KEY, json.encodeToString(list))
        services.wakeForRules(list.mapNotNull { it.next }.minOrNull())
    }

    /** Does what is due by now, and waits for the next. */
    suspend fun wake(prefs: KeyValueStore, services: AppServices, player: PlayerController) {
        val now = currentTimeMillis()
        val rules = load(prefs)
        val due = due(rules, now)
        set(prefs, services, rules.map { if (it.next != null && it.next <= now) it.copy(on = it.days != 0, done = if (it in due) now else it.done) else it })
        // Two at the same minute: the one written last.
        due.lastOrNull()?.what?.play(player)
    }

    internal fun due(rules: List<Rule>, now: Long): List<Rule> = rules.filter { it.on && it.next != null && it.next <= now && now - it.next < LATE_MS }

    /** The output called [device] has just been connected. */
    suspend fun connected(prefs: KeyValueStore, player: PlayerController, device: String, start: suspend (Something) -> Unit = { it.play(player) }) {
        val now = currentTimeMillis()
        val rules = load(prefs)
        val rule = forDevice(rules, device, now, player.state.value.isPlaying) ?: return
        list = rules.map { if (it.id == rule.id) it.copy(done = now) else it }
        prefs.putString(KEY, json.encodeToString(list))
        start(rule.what)
    }

    /** What is playing already is somebody's choice, and wins. */
    internal fun forDevice(rules: List<Rule>, device: String, now: Long, playing: Boolean): Rule? =
        rules.lastOrNull { it.on && it.device == device && now - it.done >= AGAIN_MS }?.takeIf { !playing || it.what.pause }

    /** For a process with no window yet: orders need somebody to act on. */
    fun ready(player: PlayerController, platform: AppPlatform) {
        if (Orders.host == null) Orders.host = AppHost(player, platform)
    }
}
