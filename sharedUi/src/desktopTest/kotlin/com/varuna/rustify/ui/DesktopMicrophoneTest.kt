package com.varuna.rustify.ui

import com.varuna.rustify.studio.EarClock
import com.varuna.rustify.studio.SingingScore
import com.varuna.rustify.ui.screens.notes
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

/** Somebody sings into the microphone, and the karaoke scores it. Only with `tools/ci/virtual-microphone.sh`, where nobody hears it. */
class DesktopMicrophoneTest {
    /** Frère Jacques, in MIDI notes of [NOTE_MS]; 0 for a breath. */
    private val song = listOf(57, 59, 61, 57, 0, 57, 59, 61, 57, 0, 61, 62, 64, 64, 0, 61, 62, 64, 64, 0)

    /** A throat, more or less: a note with its overtones, that trembles a little. */
    private fun sing(notes: List<Int>): File {
        var turn = 0.0
        return VirtualRoom.wav(File.createTempFile("sung", ".wav").also { it.deleteOnExit() }, notes.size * NOTE_MS * VirtualRoom.RATE / 1_000) { t ->
            val note = notes[(t.toLong() * 1_000 / VirtualRoom.RATE / NOTE_MS).toInt()]
            val hz = 440 * 2.0.pow((note - 69 + 0.15 * sin(2 * PI * 5.5 * t / VirtualRoom.RATE)) / 12)
            turn += 2 * PI * hz / VirtualRoom.RATE
            if (note == 0) 0.0 else (1..6).sumOf { sin(turn * it) / it } * 5_000
        }
    }

    private fun scoreOf(sung: List<Int>): SingingScore = runBlocking {
        val score = SingingScore(song.flatMap { n -> List(NOTE_MS / STEP_MS) { n * 100 } }, STEP_MS)
        val file = sing(sung)
        var player: Process? = null
        var began = 0L
        val clock = EarClock()
        withTimeoutOrNull(song.size * NOTE_MS + 4_000L) {
            DesktopMicrophone.notes(lowestHz = 75f, highestHz = 1_100f).collect { note ->
                val now = clock.at(System.nanoTime() / 1_000_000, note.lengthMs)
                if (player == null) player = ProcessBuilder("paplay", file.path).inheritIO().start()
                if (began == 0L && note.hz != null) began = now
                if (began > 0) score.sang(now - began, note.hz, note.lengthMs.toInt())
            }
        }
        player?.waitFor()
        score
    }

    @Test
    fun whoSingsWellScoresWellAndWhoDoesNotDoesNot() {
        if (System.getenv("RUSTIFY_VIRTUAL_MICROPHONE") == null) return
        val well = scoreOf(song)
        println("sung well: ${well.score}, of ${well.sungPart} of the song")
        assertTrue(well.sungPart > 0.8f, "heard only ${well.sungPart}")
        assertTrue(well.score > 80, "scored ${well.score}")
        // An octave lower is the same song.
        val low = scoreOf(song.map { if (it > 0) it - 12 else 0 })
        println("an octave lower: ${low.score}")
        assertTrue(low.score > 75, "an octave lower scored ${low.score}")
        // Somebody who sings another thing.
        val badly = scoreOf(song.mapIndexed { i, n -> if (n > 0) n + if (i % 2 == 0) 3 else -4 else 0 })
        println("another song: ${badly.score}")
        assertTrue(badly.score < 40, "another song scored ${badly.score}")
    }

    private companion object {
        const val NOTE_MS = 500
        const val STEP_MS = 50
    }
}
