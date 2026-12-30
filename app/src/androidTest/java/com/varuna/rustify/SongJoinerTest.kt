package com.varuna.rustify

import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.engine.SongJoin
import com.varuna.rustify.player.SongJoiner
import com.varuna.rustify.player.TransitionSide
import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.varuna.rustify.ui.AndroidAppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** Two real players, two clicking songs: the end of one goes on in the second player and the next enters on the beat. */
@RunWith(AndroidJUnit4::class)
class SongJoinerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clicks(name: String, bpm: Double, seconds: Int): Uri {
        val rate = 44_100
        val pcm = ByteBuffer.allocate(44 + rate * seconds * 2).order(ByteOrder.LITTLE_ENDIAN)
        val bytes = rate * seconds * 2
        pcm.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
        for (i in 0 until rate * seconds) {
            val since = (i / rate.toDouble()) % (60 / bpm)
            pcm.putShort((sin(2 * PI * 880 * since) * exp(-since * 40) * 20_000).toInt().toShort())
        }
        return Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(pcm.array()) })
    }

    @Test
    fun theNextSongEntersOnTheBeat() = runBlocking(Dispatchers.Main) {
        val (first, second) = withContext(Dispatchers.IO) { clicks("a.wav", 120.0, 30) to clicks("b.wav", 126.0, 60) }
        val prefs = AndroidAppPlatform(context).prefs()
        val before = SongJoin.of(prefs)
        SongJoin.set(prefs, SongJoin.MIX)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val side = TransitionSide()
        val main = ExoPlayer.Builder(context).setRenderersFactory(object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(side)).build()
        }).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
        }
        val a = FullTrack(id = "local:a", name = "a", durationMs = 30_000)
        val b = FullTrack(id = "local:b", name = "b", durationMs = 60_000)
        var loaded = "local:a"
        var moved = 0
        lateinit var joiner: SongJoiner
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(context))
        joiner = SongJoiner(context, scope, main, prefs, object : SongJoiner.Host {
            override fun ending() = if (loaded != "local:a") null
                else SongJoiner.Ending(a, b, 30_000) { sources.createMediaSource(MediaItem.fromUri(first)) }

            // What AudioPlayerService.playTrack does with an arrival, after as long as it takes to find a song.
            override fun moveOn() {
                moved++
                scope.launch {
                    delay(400)
                    val arrival = joiner.arriving("local:b")
                    main.playWhenReady = false
                    main.setMediaSource(sources.createMediaSource(MediaItem.fromUri(second)))
                    main.prepare()
                    loaded = "local:b"
                    main.seekTo(arrival!!.startMs)
                    if (arrival.moment()) main.play()
                }
            }

            override val loaded get() = loaded
            override val volume = 1f
        }, side, mixOf = { _, _ -> SongMix(outMs = 20_000, inMs = 1_905, lengthMs = 7_619, rate = 1.05f) }, toleranceMs = 400)
        try {
            main.setMediaSource(sources.createMediaSource(MediaItem.fromUri(first)), 8_000)
            main.prepare()
            main.play()
            joiner.start()
            withTimeoutOrNull(25_000) { while (joiner.report?.beatOffMs == null) delay(50) }
            val report = joiner.report
            assertNotNull("never joined", report?.beatOffMs)
            // An emulator's sound card has no clock worth the name: on a phone both are a few milliseconds.
            assertTrue("off the beat $report", abs(report!!.beatOffMs!!) < 400)
            assertTrue(joiner.mixing)
            assertTrue("each song goes through its half", side.handles && joiner.leavingHandles)
            delay(9_000)
            assertEquals("the queue moved once", 1, moved)
            assertTrue("the second player is gone", !joiner.mixing)
            assertTrue(main.isPlaying && main.playbackState == Player.STATE_READY)
            assertEquals(1f, main.volume)
        } finally {
            scope.cancel()
            main.release()
            SongJoin.set(prefs, before)
        }
    }
}
