// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/Pacer.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.PacedSong
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.studio.StepCounter
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/** Music at one's own step: songs that meet it, each brought the little that is missing. */
object Pacer {
    private const val SONGS = 60

    /** Changed for longer than this, the step is another one and not a traffic light. */
    private const val SETTLED_MS = 12_000L

    private val given = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** The speed each song is played at, by its id ([SongWays] sets it and takes it back). */
    val speeds: StateFlow<Map<String, Float>> = given
    /** The steps a minute somebody takes now; null while they are not told. */
    val steps = MutableStateFlow<Float?>(null)
    val following = MutableStateFlow(false)
    private var job: Job? = null

    /** What plays for [pace] steps a minute; false when nothing listened to so far meets it. */
    suspend fun play(player: PlayerController, pace: Float, after: Boolean = false): Boolean {
        val songs = CoreRequests.songsForSteps(pace, SONGS)
        if (songs.isEmpty()) return false
        // The first are the closest: which of them starts changes from one run to the next.
        val order = songs.take(10).shuffled() + songs.drop(10)
        val speeds = if (player.can(PlayerFeature.SPEED)) speedsOf(order) else emptyMap()
        val tracks = order.map { it.song.toFullTrack() }
        if (after && player.state.value.currentTrack != null) {
            val now = player.state.value.currentTrack?.id
            given.value = speeds + listOfNotNull(now?.let { id -> given.value[id]?.let { id to it } })
            player.replaceAutoQueueAfterCurrent(tracks.filter { it.id != now })
        } else {
            given.value = speeds
            player.loadPlaylist(tracks)
        }
        return true
    }

    internal fun speedsOf(songs: List<PacedSong>): Map<String, Float> =
        songs.associate { it.song.trackId to PlaybackSpeed.snap(it.speed) }.filterValues { it != 1f }

    /** Follows [motion], here or with the screen off, until [stop]. */
    fun follow(motion: Flow<Float>, player: PlayerController) {
        if (job?.isActive == true) return
        following.value = true
        job = CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            val counter = StepCounter()
            val change = PaceChange()
            motion.mapNotNull { counter.add(it, currentTimeMillis()) }.flowOn(Dispatchers.Default).collect { now ->
                steps.value = now
                change.of(now, currentTimeMillis())?.let { play(player, it, after = change.times > 1) }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        following.value = false
        steps.value = null
        given.value = emptyMap()
    }

    /** Tells a new pace from somebody waiting at a crossing. */
    internal class PaceChange {
        private var pace = 0f
        private var since = 0L
        private var wanted = 0f
        var times = 0
            private set

        fun of(steps: Float, atMs: Long): Float? {
            if (abs(steps - pace) <= pace * 0.05f) { wanted = 0f; return null }
            if (wanted == 0f || abs(steps - wanted) > wanted * 0.05f) { wanted = steps; since = atMs }
            // The first one only has to be sure of itself.
            if (atMs - since < if (times == 0) 3_000 else SETTLED_MS) return null
            pace = steps
            wanted = 0f
            times++
            return steps
        }
    }
}
