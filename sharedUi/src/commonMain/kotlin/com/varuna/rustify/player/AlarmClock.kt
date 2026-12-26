package com.varuna.rustify.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FeedItem
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The music alarm: what is set, and what ringing does. Waking the device is the platform's ([AppServices.setAlarm]). */
object AlarmClock {
    @Serializable
    data class Alarm(
        val on: Boolean = false,
        /** Minutes since midnight. */
        val at: Int = 8 * 60,
        /** Bits from Monday; none is once, at the next one. */
        val days: Int = 0,
        /** The station it wakes with; null for what was playing last. */
        val station: FeedItem? = null,
        /** Where the volume ends, percent; it starts low. */
        val volume: Int = 60,
    )

    private const val KEY = "alarm"
    private val json = Json { ignoreUnknownKeys = true }

    var alarm by mutableStateOf(Alarm())
        private set
    /** When it rings next, ms since the epoch; null when it does not. */
    var next by mutableStateOf<Long?>(null)
        private set

    fun load(prefs: KeyValueStore): Alarm =
        (prefs.getString(KEY)?.let { runCatching { json.decodeFromString<Alarm>(it) }.getOrNull() } ?: Alarm()).also { alarm = it }

    /** Keeps [chosen] and has the device wake for it. Call again at start-up, and when the clock changes. */
    suspend fun set(prefs: KeyValueStore, services: AppServices, chosen: Alarm) {
        prefs.putString(KEY, json.encodeToString(Alarm.serializer(), chosen))
        alarm = chosen
        next = if (chosen.on) CoreRequests.alarmNext(deviceZoneOffsetsJson(), chosen.at, chosen.days) else null
        services.setAlarm(next)
    }

    /** After it rang: the next one, or off if it was for once. */
    suspend fun again(prefs: KeyValueStore, services: AppServices) {
        val now = load(prefs)
        set(prefs, services, if (now.days == 0) now.copy(on = false) else now)
    }

    /** Starts the music; false when there is nothing to start. Main thread. */
    suspend fun ring(player: PlayerController, what: Alarm): Boolean {
        if (what.station != null) {
            player.loadPlaylist(listOf(what.station.toFullTrack()), 0)
            return true
        }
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
