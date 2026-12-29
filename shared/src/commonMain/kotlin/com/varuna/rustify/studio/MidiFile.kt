// shared/src/commonMain/kotlin/com/varuna/rustify/studio/MidiFile.kt
package com.varuna.rustify.studio

import com.varuna.rustify.bridge.SongInsight
import kotlin.math.roundToInt

/**
 * A song written down as a standard MIDI file: its tempo beat by beat, so that it lines up with the recording, its
 * chords, a bass under them, a click, and the melody when the voice was taken out. What any sequencer or score editor opens.
 */
object MidiFile {
    private const val PER_BEAT = 480

    private class Event(val tick: Long, val order: Int, val bytes: ByteArray)

    /** [notes] is what the voice sings every [stepMs], in hundredths of a MIDI number, 0 for nothing. */
    fun write(title: String, insight: SongInsight, notes: List<Int> = emptyList(), stepMs: Int = 50): ByteArray? {
        val beats = insight.beats
        if (beats.size < 2) return null
        // Before the first beat, the beats there would have been.
        val lead = beats[1] - beats[0]
        val pre = if (beats[0] <= 0) 0 else ((beats[0] + lead - 1) / lead).toInt()
        val grid = List(pre) { (beats[0] - lead * (pre - it)).coerceAtLeast(0) } + beats
        fun tickAt(ms: Long): Long {
            val i = grid.indexOfLast { it <= ms }.coerceIn(0, grid.size - 2)
            val long = (grid[i + 1] - grid[i]).coerceAtLeast(1)
            return i * PER_BEAT + ((ms - grid[i]) * PER_BEAT / long).coerceAtLeast(0)
        }

        val meter = insight.meter ?: 4
        val map = ArrayList<Event>()
        map += Event(0, 0, meta(0x03, title.encodeToByteArray()))
        map += Event(0, 0, meta(0x58, byteArrayOf(meter.toByte(), 2, 24, 8)))
        insight.key?.let { map += Event(0, 0, meta(0x59, byteArrayOf(sharps(it).toByte(), if (it >= 12) 1 else 0))) }
        var last = 0
        for (i in 0 until grid.size - 1) {
            val micros = ((grid[i + 1] - grid[i]).coerceIn(150, 3_000) * 1_000).toInt()
            // Twenty times a second would be a tempo nobody reads: only when it moves.
            if (kotlin.math.abs(micros - last) < last / 200) continue
            last = micros
            map += Event(i.toLong() * PER_BEAT, 0, meta(0x51, byteArrayOf((micros shr 16).toByte(), (micros shr 8).toByte(), micros.toByte())))
        }
        insight.parts.forEach { map += Event(tickAt(it.startMs), 0, meta(0x06, it.kind.name.lowercase().encodeToByteArray())) }

        val chords = ArrayList<Event>()
        val bass = ArrayList<Event>()
        named(chords, "Chords", 0, 0)
        named(bass, "Bass", 1, 32)
        insight.chords.forEachIndexed { i, (start, number) ->
            val chord = Chord.of(number.toInt()) ?: return@forEachIndexed
            val from = tickAt(start)
            val to = tickAt(insight.chords.getOrNull(i + 1)?.get(0) ?: insight.endsMs.coerceAtLeast(start + 500)).coerceAtLeast(from + PER_BEAT / 4)
            chord.shape.notes.forEach { note(chords, 0, 60 + chord.root - (if (chord.root > 7) 12 else 0) + it, from, to, 72) }
            note(bass, 1, 36 + chord.root - (if (chord.root > 7) 12 else 0), from, to, 84)
        }

        val melody = ArrayList<Event>()
        named(melody, "Melody", 2, 53)
        sung(notes).forEach { (pitch, from, to) -> note(melody, 2, pitch, tickAt(from * stepMs.toLong()), tickAt(to * stepMs.toLong()), 96) }

        val click = ArrayList<Event>()
        named(click, "Click", 9, 0)
        val firsts = insight.bars.toSet()
        beats.forEach { ms -> tickAt(ms).let { note(click, 9, if (ms in firsts) 76 else 77, it, it + PER_BEAT / 8, 90) } }

        val tracks = listOfNotNull(map, chords, bass, melody.takeIf { it.size > 2 }, click)
        val out = Bytes()
        out.text("MThd").int(6).short(1).short(tracks.size).short(PER_BEAT)
        for (track in tracks) {
            val body = Bytes()
            var at = 0L
            for (event in track.sortedWith(compareBy({ it.tick }, { it.order }))) {
                body.variable(event.tick - at).raw(event.bytes)
                at = event.tick
            }
            body.variable(0).raw(meta(0x2F, ByteArray(0)))
            out.text("MTrk").int(body.size).raw(body.done())
        }
        return out.done()
    }

    /** What is sung as whole notes: (MIDI number, first step, step after the last). */
    internal fun sung(notes: List<Int>): List<Triple<Int, Int, Int>> {
        val out = ArrayList<Triple<Int, Int, Int>>()
        var from = 0
        while (from < notes.size) {
            if (notes[from] == 0) { from++; continue }
            val pitch = (notes[from] / 100f).roundToInt()
            var to = from + 1
            // A vibrato of over half a semitone is still the same note.
            while (to < notes.size && notes[to] != 0 && kotlin.math.abs(notes[to] - pitch * 100) <= 70) to++
            if (to - from >= 2) out += Triple(pitch, from, to)
            from = to
        }
        return out
    }

    private fun named(track: MutableList<Event>, name: String, channel: Int, program: Int) {
        track += Event(0, 0, meta(0x03, name.encodeToByteArray()))
        if (channel != 9) track += Event(0, 0, byteArrayOf((0xC0 or channel).toByte(), program.toByte()))
    }

    private fun note(track: MutableList<Event>, channel: Int, pitch: Int, from: Long, to: Long, loud: Int) {
        track += Event(from, 2, byteArrayOf((0x90 or channel).toByte(), pitch.coerceIn(0, 127).toByte(), loud.toByte()))
        // What ends at a moment ends before what starts there.
        track += Event(maxOf(to, from + 1), 1, byteArrayOf((0x80 or channel).toByte(), pitch.coerceIn(0, 127).toByte(), 0))
    }

    private fun meta(type: Int, data: ByteArray): ByteArray = Bytes().raw(byteArrayOf(0xFF.toByte(), type.toByte())).variable(data.size.toLong()).raw(data).done()

    /** The sharps of a key's signature, negative for flats. */
    private fun sharps(key: Int): Int {
        val major = if (key >= 12) (key - 12 + 3) % 12 else key
        return (major * 7 % 12).let { if (it > 6) it - 12 else it }
    }

    private class Bytes {
        private var buffer = ByteArray(256)
        var size = 0
            private set

        fun raw(bytes: ByteArray) = apply {
            if (size + bytes.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + bytes.size))
            bytes.copyInto(buffer, size)
            size += bytes.size
        }

        fun text(text: String) = raw(text.encodeToByteArray())
        fun short(n: Int) = raw(byteArrayOf((n shr 8).toByte(), n.toByte()))
        fun int(n: Int) = short(n shr 16).short(n)

        fun variable(n: Long) = apply {
            var bits = 63 / 7 * 7
            while (bits > 0 && n shr bits == 0L) bits -= 7
            while (bits >= 0) {
                raw(byteArrayOf(((n shr bits and 0x7F) or (if (bits > 0) 0x80 else 0)).toByte()))
                bits -= 7
            }
        }

        fun done(): ByteArray = buffer.copyOf(size)
    }
}
