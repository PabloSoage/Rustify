package com.varuna.rustify.player

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.VoiceProgress
import com.varuna.rustify.bridge.timedBy
import com.varuna.rustify.engine.EffectsConfig
import com.varuna.rustify.engine.SongSource
import com.varuna.rustify.platform.KeyValueStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Singing along: the voice is taken out of the songs on this device (`voice` in the core), and as much of it as one
 * wants is put back. The song plays as it is until its other copy is ready, and goes on in that one from the same
 * moment; the next song's is made while this one is sung. The copies are kept, up to a size, for the next time.
 */
object Karaoke {
    const val KEY_SPACE = "karaoke_space_mb"
    const val DEFAULT_SPACE_MB = 1_000
    /** What a minute of a song takes, for the setting to say how many fit. */
    const val MB_A_MINUTE = 13.5f

    /** Past this it would take longer than it is worth, and hundreds of megabytes. */
    private const val LONGEST_MS = 12 * 60_000
    private const val LOOK_EVERY_MS = 700L
    private const val BEGINS_WITHIN_MS = 30_000L

    sealed interface State {
        data object Off : State
        /** The network that does it is on its way: once, 13 MB. */
        data object FetchingModel : State
        /** [part] of the song done, 0 to 1. */
        data class Working(val part: Float) : State
        data object Ready : State
        /** Not a song: a radio, a podcast, a whole set. */
        data object NotThis : State
        /** This processor cannot. */
        data object Impossible : State
        data class Failed(val why: String) : State
    }

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _state = MutableStateFlow<State>(State.Off)

    /** How it goes with the song that sounds. */
    val state: StateFlow<State> = _state.asStateFlow()

    fun turn(on: Boolean) {
        _on.value = on
    }

    private val _level = MutableStateFlow(0f)

    /** How much of the voice is heard, 0 to 1. */
    val level: StateFlow<Float> = _level.asStateFlow()

    fun voice(prefs: KeyValueStore): Int = prefs.getInt(EffectsConfig.KEY_VOICE, 0)
    fun setVoice(prefs: KeyValueStore, percent: Int) {
        val to = percent.coerceIn(0, 100)
        _level.value = to / 100f
        prefs.putInt(EffectsConfig.KEY_VOICE, to)
    }
    fun spaceMb(prefs: KeyValueStore): Int = prefs.getInt(KEY_SPACE, DEFAULT_SPACE_MB)
    fun setSpaceMb(prefs: KeyValueStore, mb: Int) = prefs.putInt(KEY_SPACE, mb)

    /** The player, as far as this needs it. */
    interface Stage {
        val sounding: Flow<SongSource?>
        val following: Flow<SongSource?>
        /** Asks again where the song playing comes from ([copyOf] among the answers), and goes on from where it was. */
        fun changeSource()
        fun prepareNextAgain()
    }

    /** The song's copy without its voice, while one is singing and when it is there. */
    suspend fun copyOf(dir: String, track: FullTrack): String? {
        val id = track.id?.takeIf { _on.value && worthIt(track) } ?: return null
        return SongInsights.asked("voiceState") { CoreRequests.voiceState(dir, id) }?.song?.path
    }

    fun worthIt(track: FullTrack): Boolean = track.durationMs <= LONGEST_MS && when (track.id?.let(TrackRef::parse)) {
        null, is TrackRef.Radio, is TrackRef.Episode -> false
        is TrackRef.Local, is TrackRef.Spotify, is TrackRef.SpotifyLocal, is TrackRef.Ytm -> true
    }

    /** Another recording is played as [trackId] now: the copy of the last one goes. */
    suspend fun forget(dir: String, trackId: String) {
        SongInsights.asked("voiceForget") { CoreRequests.voiceForget(dir, trackId) }
    }

    /** The lyrics with each word timed by when it was sung, once the voice was taken out of the song. */
    suspend fun timed(trackId: String, lyrics: LyricsResult): LyricsResult =
        SongInsights.asked("voiceLevels") { CoreRequests.voiceLevels(trackId) }?.let(lyrics::timedBy) ?: lyrics

    /** What takes the voice out of what [stage] plays, for as long as it is collected. */
    suspend fun follow(stage: Stage, dir: String, prefs: KeyValueStore) {
        _level.value = voice(prefs) / 100f
        combine(on, stage.sounding) { on, now -> on to now }.distinctUntilChanged().collectLatest { (on, now) ->
            when {
                !on -> {
                    leaveAll()
                    _state.value = State.Off
                    if (now?.sung == true) stage.changeSource()
                }
                now == null -> Unit
                !worthIt(now.track) -> _state.value = State.NotThis
                // It plays the copy now, so the next one's turn.
                now.sung -> {
                    _state.value = State.Ready
                    stage.following.collectLatest { next ->
                        if (next != null && !next.sung && worthIt(next.track) && take(next, dir, prefs) {}) stage.prepareNextAgain()
                    }
                }
                take(now, dir, prefs) { _state.value = it } -> {
                    // Said here too: with the queue ended there is nothing to change, and nobody else would say it.
                    _state.value = State.Ready
                    stage.changeSource()
                }
            }
        }
    }

    /** The song being worked on. */
    private var working: String? = null

    private suspend fun leaveAll() {
        working?.let { SongInsights.asked("voiceStop") { CoreRequests.voiceStop(it) } }
        working = null
    }

    /** Has the copy of [song] made, telling how it goes; true when it is there. */
    private suspend fun take(song: SongSource, dir: String, prefs: KeyValueStore, tell: (State) -> Unit): Boolean {
        val id = song.track.id ?: return false
        // Another was being made, for a song that was skipped.
        if (working != null && working != id) leaveAll()
        working = id
        var started = 0
        while (true) {
            val now = SongInsights.asked("voiceState") { CoreRequests.voiceState(dir, id) }
            when {
                now == null -> return false.also { tell(State.Failed("")) }
                !now.possible || !SongInsights.ears.strongEnough -> return false.also { tell(State.Impossible) }
                now.song.state == VoiceProgress.READY -> {
                    working = null
                    SongInsights.asked("voiceTrim") { CoreRequests.voiceTrim(dir, spaceMb(prefs) * 1_000_000L) }
                    return true
                }
                !now.model -> {
                    tell(State.FetchingModel)
                    try {
                        CoreRequests.voiceModel(dir)
                    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return false.also { tell(State.Failed(e.message.orEmpty())) }
                    }
                }
                now.song.state == VoiceProgress.WORKING -> {
                    tell(State.Working((now.song.doneMs.toFloat() / song.track.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)))
                    delay(LOOK_EVERY_MS)
                }
                // It failed the last time one asked, or it was stopped a moment ago: again, once or twice.
                started >= 3 -> return false.also { tell(State.Failed(now.song.error.orEmpty())) }
                else -> {
                    if (now.song.state == VoiceProgress.FAILED) {
                        if (started > 0) return false.also { tell(State.Failed(now.song.error.orEmpty())) }
                        SongInsights.asked("voiceStop") { CoreRequests.voiceStop(id) }
                    }
                    started++
                    tell(State.Working(0f))
                    SongInsights.asked("voiceStart") { SongInsights.ears.takeVoice(dir, id, song.url) }
                    // Until it has begun: the song has to be opened, and the one skipped lets go of the network
                    // only at the end of its ten seconds.
                    withTimeoutOrNull(BEGINS_WITHIN_MS) {
                        do delay(LOOK_EVERY_MS)
                        while (SongInsights.asked("voiceState") { CoreRequests.voiceState(dir, id) }?.song?.state == VoiceProgress.NONE)
                    }
                }
            }
        }
    }
}
