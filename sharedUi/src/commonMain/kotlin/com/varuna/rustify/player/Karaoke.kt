package com.varuna.rustify.player

import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.appFileAt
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
import kotlin.math.roundToInt

/**
 * Singing along, and practising: the voice, or every part, is taken apart from the songs on this device (`voice` in the
 * core), and as much of each as one wants is heard. The song plays as it is until its other copy is ready, and goes on in that one from the same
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

    /** What of the songs is taken apart. */
    enum class Apart { NOTHING, VOICE, PARTS }

    /** How much of each part is heard, 0 to 1. */
    data class Mix(val drums: Float = 1f, val bass: Float = 1f, val others: Float = 1f, val voice: Float = 0f) {
        /** In the order of the file's channels. */
        val levels: FloatArray = floatArrayOf(drums, bass, others, voice)
    }

    private val _apart = MutableStateFlow(Apart.NOTHING)
    val apart: StateFlow<Apart> = _apart.asStateFlow()

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _state = MutableStateFlow<State>(State.Off)

    /** How it goes with the song that sounds. */
    val state: StateFlow<State> = _state.asStateFlow()

    fun turn(on: Boolean) = turn(if (on) Apart.VOICE else Apart.NOTHING)

    /**
     * To sing, everything but the voice sounds, and of that as much as the last time; to practise, all of it does until
     * one says otherwise. How much of the voice one sings over is remembered meanwhile.
     */
    fun turn(apart: Apart) {
        val prefs = store ?: return
        if (apart == Apart.PARTS && !prefs.contains(KEY_SUNG_VOICE)) {
            prefs.putInt(KEY_SUNG_VOICE, prefs.getInt(EffectsConfig.KEY_VOICE, 0))
            prefs.putInt(EffectsConfig.KEY_VOICE, 100)
        } else if (apart != Apart.PARTS) {
            settle(prefs)
        }
        _mix.value = stored(prefs)
        _apart.value = apart
        _on.value = apart != Apart.NOTHING
    }

    /** Back to how singing leaves it: also when the app was closed while practising. */
    private fun settle(prefs: KeyValueStore) {
        if (!prefs.contains(KEY_SUNG_VOICE)) return
        prefs.putInt(EffectsConfig.KEY_VOICE, prefs.getInt(KEY_SUNG_VOICE, 0))
        listOf(EffectsConfig.KEY_DRUMS, EffectsConfig.KEY_BASS, EffectsConfig.KEY_OTHERS).forEach(prefs::remove)
        prefs.remove(KEY_SUNG_VOICE)
    }

    /** The player's settings, once it follows this. */
    private var store: KeyValueStore? = null

    private const val KEY_SUNG_VOICE = "karaoke_voice_sung"

    private val _mix = MutableStateFlow(Mix())

    /** How much of each part is heard. */
    val mix: StateFlow<Mix> = _mix.asStateFlow()

    private fun stored(prefs: KeyValueStore): Mix {
        fun part(key: String, usual: Int) = prefs.getInt(key, usual).coerceIn(0, 100) / 100f
        return Mix(
            part(EffectsConfig.KEY_DRUMS, 100), part(EffectsConfig.KEY_BASS, 100), part(EffectsConfig.KEY_OTHERS, 100),
            part(EffectsConfig.KEY_VOICE, 0),
        )
    }

    fun setMix(prefs: KeyValueStore, mix: Mix) {
        val before = _mix.value
        _mix.value = mix
        fun put(key: String, was: Float, now: Float) { if (was != now) prefs.putInt(key, (now * 100).roundToInt()) }
        put(EffectsConfig.KEY_DRUMS, before.drums, mix.drums)
        put(EffectsConfig.KEY_BASS, before.bass, mix.bass)
        put(EffectsConfig.KEY_OTHERS, before.others, mix.others)
        put(EffectsConfig.KEY_VOICE, before.voice, mix.voice)
    }

    fun setVoice(prefs: KeyValueStore, percent: Int) = setMix(prefs, _mix.value.copy(voice = percent.coerceIn(0, 100) / 100f))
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
        val id = track.id?.takeIf { _on.value && worthIt(track) && it !in unplayable } ?: return null
        return SongInsights.asked("voiceState") { CoreRequests.voiceState(dir, id, _apart.value == Apart.PARTS) }?.song?.path
    }

    /** Songs whose copy the player of this device could not play, and why. */
    private val unplayable = HashMap<String, String>()

    /** The copy of [trackId] does not play here: until the app starts again it sounds as it is. True the first time it is said. Main thread only. */
    fun cannotPlay(trackId: String, why: String): Boolean = unplayable.put(trackId, why) == null

    fun worthIt(track: FullTrack): Boolean = track.durationMs <= LONGEST_MS && when (track.id?.let(TrackRef::parse)) {
        null, is TrackRef.Radio, is TrackRef.Episode -> false
        is TrackRef.Local, is TrackRef.Spotify, is TrackRef.SpotifyLocal, is TrackRef.Ytm -> true
    }

    /** Where the songs taken apart are, once a player is there. */
    var folder: String? = null
        private set

    /** [part] of the song apart now (in the order of [Mix]) as a stereo FLAC, for whoever asks to copy and delete. */
    suspend fun alone(trackId: String, part: Int): AppFile = appFileAt(CoreRequests.voicePart(checkNotNull(folder), trackId, part))

    /** Another recording is played as [trackId] now: the copy of the last one goes. */
    suspend fun forget(dir: String, trackId: String) {
        SongInsights.asked("voiceForget") { CoreRequests.voiceForget(dir, trackId) }
    }

    /** The lyrics with each word timed by when it was sung, once the voice was taken out of the song. */
    suspend fun timed(trackId: String, lyrics: LyricsResult): LyricsResult =
        SongInsights.asked("voiceLevels") { CoreRequests.voiceLevels(trackId) }?.let(lyrics::timedBy) ?: lyrics

    /** What takes the voice out of what [stage] plays, for as long as it is collected. */
    suspend fun follow(stage: Stage, dir: String, prefs: KeyValueStore) {
        folder = dir
        store = prefs
        settle(prefs)
        _mix.value = stored(prefs)
        combine(apart, stage.sounding) { apart, now -> apart to now }.distinctUntilChanged().collectLatest { (apart, now) ->
            val parts = apart == Apart.PARTS
            when {
                apart == Apart.NOTHING -> {
                    // What is half done is finished: it takes a minute or two, and turned on again it goes on from there.
                    _state.value = State.Off
                    if (now?.sung == true) stage.changeSource()
                }
                now == null -> Unit
                !worthIt(now.track) -> _state.value = State.NotThis
                now.track.id in unplayable -> _state.value = State.Failed(unplayable[now.track.id].orEmpty())
                // Only its voice came apart: back to the song as it is, to take it apart whole.
                now.sung && parts && !now.inParts -> stage.changeSource()
                // It plays the copy now, so the next one's turn.
                now.sung -> {
                    _state.value = State.Ready
                    stage.following.collectLatest { next ->
                        if (next != null && !next.sung && worthIt(next.track) && take(next, parts, dir, prefs) {}) stage.prepareNextAgain()
                    }
                }
                take(now, parts, dir, prefs) { _state.value = it } -> {
                    // Said here too: with the queue ended there is nothing to change, and nobody else would say it.
                    _state.value = State.Ready
                    stage.changeSource()
                }
            }
        }
    }

    /** Takes [track], at [url], apart whether it plays or not; true when it is done. One at a time, as everything here. */
    suspend fun prepare(track: FullTrack, url: String, prefs: KeyValueStore, tell: (State) -> Unit): Boolean =
        folder?.let { take(SongSource(track, url), parts = false, it, prefs, tell) } == true

    /** The song being worked on. */
    private var working: String? = null

    private suspend fun leaveAll() {
        working?.let { SongInsights.asked("voiceStop") { CoreRequests.voiceStop(it) } }
        working = null
    }

    /** Has the copy of [song] made, telling how it goes; true when it is there. */
    private suspend fun take(song: SongSource, parts: Boolean, dir: String, prefs: KeyValueStore, tell: (State) -> Unit): Boolean {
        val id = song.track.id ?: return false
        // Another was being made, for a song that was skipped.
        if (working != null && working != id) leaveAll()
        working = id
        var started = 0
        while (true) {
            val now = SongInsights.asked("voiceState") { CoreRequests.voiceState(dir, id, parts) }
            when {
                now == null -> return false.also { tell(State.Failed("")) }
                (!now.possible || !SongInsights.ears.strongEnough) && !SongInsights.ears.elsewhere(id) && now.song.state != VoiceProgress.READY -> return false.also { tell(State.Impossible) }
                now.song.state == VoiceProgress.READY -> {
                    working = null
                    SongInsights.asked("voiceTrim") { CoreRequests.voiceTrim(dir, spaceMb(prefs) * 1_000_000L) }
                    return true
                }
                !now.model && !SongInsights.ears.elsewhere(id) && now.song.state != VoiceProgress.WORKING -> {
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
                        if (started > 0 && !SongInsights.ears.another(id)) return false.also { tell(State.Failed(now.song.error.orEmpty())) }
                        SongInsights.asked("voiceStop") { CoreRequests.voiceStop(id) }
                    }
                    started++
                    tell(State.Working(0f))
                    SongInsights.asked("voiceStart") { SongInsights.ears.takeVoice(dir, id, song.url, parts) }
                    // Until it has begun: the song has to be opened, and the one skipped lets go of the network
                    // only at the end of its ten seconds.
                    withTimeoutOrNull(BEGINS_WITHIN_MS) {
                        do delay(LOOK_EVERY_MS)
                        while (SongInsights.asked("voiceState") { CoreRequests.voiceState(dir, id, parts) }?.song?.state == VoiceProgress.NONE)
                    }
                }
            }
        }
    }
}
