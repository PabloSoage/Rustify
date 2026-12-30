package com.varuna.rustify.player

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.MediaSource
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.engine.Recipe
import com.varuna.rustify.engine.SongJoin
import com.varuna.rustify.engine.TransitionStyle
import com.varuna.rustify.platform.KeyValueStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * One song over the next (6.0): [SongJoin.OVERLAP] and [SongJoin.MIX] on the phone.
 *
 * The app plays through one player, and every decision about the queue, the notification and the history hangs
 * from it. So the second one here plays not the next song but the *end of this one*: shortly before the join it
 * takes over from the main player in the same place, the main player moves on to the next song by its usual
 * road, and waits for the beat to start. If anything goes wrong on the way, what is left is a song that ends and
 * another that begins.
 */
class SongJoiner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val main: ExoPlayer,
    private val prefs: KeyValueStore,
    private val host: Host,
    /** In the main player's chain: the next song's half of the transition. */
    private val coming: TransitionSide,
    private val mixOf: suspend (FullTrack, FullTrack) -> SongMix? = SongInsights::mix,
    /** Further apart than this the hand-over would be heard as an echo: the song ends as it always did. */
    private val toleranceMs: Long = 30,
) {
    /** The song playing, when it may be joined to the [next]. */
    class Ending(val track: FullTrack, val next: FullTrack, val durationMs: Long, val source: () -> MediaSource)

    interface Host {
        /** Null when nothing follows, or when what follows must not start before this ends. */
        fun ending(): Ending?

        /** This song is over: the queue moves on, as when it ends by itself. */
        fun moveOn()

        /** The track the main player holds. */
        val loaded: String?

        /** How loud the main player is to be now: the song's level, lowered while the DJ speaks. */
        val volume: Float
    }

    /** The next song arriving at the main player: where it starts and when. */
    inner class Arrival internal constructor(val trackId: String, val startMs: Long) {
        internal val gate = CompletableDeferred<Boolean>()

        /** Waits for its moment; false when it was called off and must not start. */
        suspend fun moment(): Boolean = gate.await()
    }

    /** How exact the last join was: how far apart the two players were, and how far off the beat it began. */
    internal data class Report(val apartMs: Long, val beatOffMs: Long?)
    internal var report: Report? = null
        private set

    private var arrival: Arrival? = null
    private var tail: ExoPlayer? = null
    private var calledOff = false

    /** The next song waits for the beat: the main player is stopped, but there is music. */
    val holding: Boolean get() = arrival?.gate?.isActive == true

    /** Two songs sound: the volume of the main player is this class's. */
    val mixing: Boolean get() = tail != null

    fun arriving(trackId: String): Arrival? = arrival?.takeIf { it.trackId == trackId && it.gate.isActive }

    /** Paused by hand: the end of the last song does not go on over the silence. */
    fun callOff() {
        calledOff = true
        arrival?.gate?.complete(false)
        tail?.pause()
    }

    fun start() = scope.launch {
        while (true) {
            val wait = runCatching { step() }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w(TAG, "join given up", it)
                IDLE_MS
            }
            delay(wait)
        }
    }

    private suspend fun step(): Long {
        val join = SongJoin.of(prefs)
        if (join != SongJoin.OVERLAP && join != SongJoin.MIX && !GivenMixes.any) return IDLE_MS
        if (!main.isPlaying) return IDLE_MS
        val ending = host.ending() ?: return IDLE_MS
        // Far from the end there is nothing to ask yet.
        val left = ending.durationMs - main.currentPosition
        if (left > LONGEST_MS) return (left - LONGEST_MS).coerceAtMost(LOOK_MS)
        val mix = plan(join, ending) ?: return IDLE_MS
        val toTakeOver = mix.outMs - LEAD_MS - main.currentPosition
        return when {
            toTakeOver > READY_MS -> (toTakeOver - READY_MS).coerceIn(100, LOOK_MS)
            // Sought past the place, or known too late.
            toTakeOver < ALIGN_MS -> IDLE_MS
            else -> {
                join(ending, mix)
                IDLE_MS
            }
        }
    }

    private suspend fun plan(join: SongJoin, ending: Ending): SongMix? {
        // Made by hand: it is how these two go together, whatever the others do.
        val style = TransitionStyle.of(prefs).recipe
        GivenMixes.of(ending.track, ending.next)?.let { return it.or(style) }
        if (join == SongJoin.MIX) return mixOf(ending.track, ending.next)?.or(style)
        if (join != SongJoin.OVERLAP) return null
        val album = ending.track.album?.id
        if (album != null && album == ending.next.album?.id) return null
        val length = TransitionFade.seconds(context) * 1000L
        return SongMix(ending.durationMs - length, 0, length, 1f, Recipe.PLAIN).takeIf { length > 0 && it.outMs > length }
    }

    private suspend fun join(ending: Ending, mix: SongMix) {
        calledOff = false
        val from = host.loaded ?: return
        val nextId = ending.next.id ?: return
        val end = player().also { tail = it }
        try {
            if (!align(end, ending.source(), mix.outMs - LEAD_MS, from)) return
            // The same sound from the other player: a hand-over too short to hear.
            for (i in 1..4) {
                end.volume = host.volume * i / 4
                main.volume = host.volume * (4 - i) / 4
                delay(10)
            }
            val next = Arrival(nextId, mix.inMs).also { arrival = it }
            main.stop()
            val recipe = RustifyJson.encodeToString(mix.how ?: Recipe())
            coming.part = TransitionSide.Part(false, recipe, mix.inMs, mix.lengthMs)
            host.moveOn()
            val startAt = moment(end, mix, next, recipe) ?: return
            main.volume = if (coming.handles) host.volume else 0f
            next.gate.complete(true)
            overlap(end, mix, startAt, nextId)
        } finally {
            arrival?.gate?.complete(!calledOff)
            arrival = null
            tail = null
            coming.part = null
            end.release()
            main.volume = host.volume
        }
    }

    /** Leaves [end] playing in silence what the main player plays, within a few milliseconds, until [takeOverMs]. */
    private suspend fun align(end: ExoPlayer, source: MediaSource, takeOverMs: Long, from: String): Boolean {
        fun lost() = !main.isPlaying || host.loaded != from || calledOff
        end.volume = 0f
        endsVoice.sung = source.mediaItem.localConfiguration?.uri?.toString()?.endsWith(com.varuna.rustify.bridge.SUNG_ENDING) == true
        end.setMediaSource(source, main.currentPosition + AHEAD_MS)
        end.prepare()
        while (end.playbackState != Player.STATE_READY) {
            if (lost() || end.playerError != null || main.currentPosition > takeOverMs) return false
            delay(20)
        }
        // How long it takes to sound is this phone's, and its output's: measured with a start, made up with the next.
        var latency = START_LATENCY_MS
        for (attempt in 1..2) {
            if (attempt > 1 || end.currentPosition < main.currentPosition + 100) {
                end.pause()
                end.seekTo(main.currentPosition + 600)
                delay(20)
                while (end.playbackState != Player.STATE_READY) { if (lost()) return false; delay(10) }
            }
            while (main.currentPosition < end.currentPosition - latency) { if (lost()) return false; delay(2) }
            end.play()
            delay(SETTLE_MS)
            if (lost()) return false
            val off = apart(end)
            if (abs(off) < 50 || takeOverMs - main.currentPosition < 3 * SETTLE_MS) break
            latency = (latency - off).coerceIn(0, 450)
        }
        // What is left, and whatever they drift, a little at a time.
        while (takeOverMs - main.currentPosition > SETTLE_MS + 300) {
            if (lost()) return false
            val off = apart(end)
            if (abs(off) < 6) delay(200) else nudge(end, 1f, off)
        }
        while (main.currentPosition < takeOverMs) { if (lost()) return false; delay(10) }
        val off = apart(end)
        android.util.Log.i(TAG, "the end changes player $off ms apart")
        report = Report(off, null)
        return abs(off) < toleranceMs && end.isPlaying
    }

    /** How far [end] is ahead of the main player, over a few readings. */
    private suspend fun apart(end: ExoPlayer): Long {
        var sum = 0L
        repeat(8) { sum += end.currentPosition - main.currentPosition; delay(12) }
        return sum / 8
    }

    /** Makes up [off] ms (positive: it is ahead) by playing a little slower or faster than [speed] for a moment. */
    private suspend fun nudge(end: ExoPlayer, speed: Float, off: Long) {
        val by = (off.toFloat() / NUDGE_MS).coerceIn(-0.08f, 0.08f)
        end.playbackParameters = PlaybackParameters(speed * (1f - by))
        delay((off / by).toLong())
        end.playbackParameters = PlaybackParameters(speed)
        // What was already on its way out still plays at the old speed.
        delay(SETTLE_MS / 2)
    }

    /** Waits for the place where the next song starts and answers it; null when there is no mixing any more. */
    private suspend fun moment(end: ExoPlayer, mix: SongMix, next: Arrival, recipe: String): Long? {
        var at = end.currentPosition
        var movedAt = SystemClock.elapsedRealtime()
        // A player can say that it plays and be stuck: the next song does not wait for it for ever.
        fun stuck(): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (end.currentPosition != at) { at = end.currentPosition; movedAt = now }
            return now - movedAt > STUCK_MS
        }
        fun gone() = calledOff || !end.isPlaying || end.playbackState == Player.STATE_ENDED || stuck()
        // Up to the next song's tempo by steps, before its first beat.
        val from = end.currentPosition
        while (end.currentPosition < mix.outMs - RAMP_ENDS_MS) {
            if (gone()) return null
            val done = (end.currentPosition - from).toFloat() / (LEAD_MS - RAMP_ENDS_MS)
            val speed = 1f + (mix.rate - 1f) * (done.coerceIn(0f, 1f) * 4).toInt() / 4f
            if (abs(speed - end.playbackParameters.speed) > 0.001f) end.playbackParameters = PlaybackParameters(speed)
            delay(20)
        }
        end.playbackParameters = PlaybackParameters(mix.rate)
        // One bar later each time it is not ready.
        val bar = (mix.lengthMs * mix.rate / 4).toLong().coerceAtLeast(500)
        suspend fun until(at: Long, before: Long): Boolean {
            while ((at - end.currentPosition) / mix.rate > before) {
                if (gone()) return false
                delay(5)
            }
            return true
        }
        for (late in 0..3) {
            val at = mix.outMs + bar * late
            if (!until(at, AHEAD_OF_SOUND_MS)) return null
            if (main.playbackState != Player.STATE_READY || host.loaded != next.trackId) continue
            leaving.part = TransitionSide.Part(true, recipe, at, (mix.lengthMs * mix.rate).toLong())
            return if (until(at, START_LATENCY_MS)) at else null
        }
        return null
    }

    private suspend fun overlap(end: ExoPlayer, mix: SongMix, startedAt: Long, nextId: String) {
        val length = (mix.lengthMs - (startedAt - mix.outMs) / mix.rate).toLong().coerceAtLeast(1_500)
        var corrected = mix.rate == 1f && mix.lengthMs == 0L
        var waited = 0
        while (true) {
            if (calledOff || host.loaded != nextId) return
            if (!main.isPlaying) {
                // It takes a moment to sound; afterwards, a pause is a pause for both.
                if (waited++ > 60) return
                delay(10)
                continue
            }
            val done = main.currentPosition - mix.inMs
            if (done >= length) return
            // Each song goes through its half on its own way out; what cannot, by its volume. Equal power: together they are as loud as one.
            val x = (done.toFloat() / length).coerceIn(0f, 1f) * (PI / 2).toFloat()
            main.volume = host.volume * if (coming.handles) 1f else sin(x)
            end.volume = host.volume * if (leaving.handles) 1f else cos(x)
            if (!corrected && done > 250) {
                corrected = true
                val off = ((end.currentPosition - startedAt) / mix.rate).toLong() - (main.currentPosition - mix.inMs)
                android.util.Log.i(TAG, "the next song starts $off ms off the beat")
                report = report?.copy(beatOffMs = off)
                if (abs(off) in 6..200) scope.launch { runCatching { if (tail === end) nudge(end, mix.rate, off) } }
            }
            delay(25)
        }
    }

    private var endsVoice = VoiceBack()
    private var leaving = TransitionSide(always = true)
    internal val leavingHandles get() = leaving.handles

    private fun player(): ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(VoiceBack().also { endsVoice = it }, TransitionSide(always = true).also { leaving = it }, StereoTools.Processor())).build()
        })
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build().apply {
            // The main player answers for the audio focus of both, and its equaliser hears both.
            setAudioAttributes(main.audioAttributes, false)
            if (main.audioSessionId != C.AUDIO_SESSION_ID_UNSET) audioSessionId = main.audioSessionId
        }

    private companion object {
        const val TAG = "SongJoiner"
        const val IDLE_MS = 2_000L
        const val LOOK_MS = 5_000L
        /** No join starts further than this from the end. */
        const val LONGEST_MS = 60_000L
        /** How long before the join the end of the song changes player: what the next one has to load. */
        const val LEAD_MS = 3_500L
        /** The tempo is the next song's by then: before its place is on its way out. */
        const val RAMP_ENDS_MS = 1_500L
        /** What the player has already sent out and is still to be heard. */
        const val AHEAD_OF_SOUND_MS = 1_200L
        /** How long before that the second player is made. */
        const val READY_MS = 8_000L
        /** What it needs, at the least. */
        const val ALIGN_MS = 3_000L
        const val AHEAD_MS = 1_200L
        const val NUDGE_MS = 400L
        const val STUCK_MS = 700L
        /** From a start until the player's clock can be trusted. */
        const val SETTLE_MS = 700L
        /** From `play()` to sound, more or less; what is left is measured and made up. */
        const val START_LATENCY_MS = 40L
    }
}
