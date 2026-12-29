package com.varuna.rustify.ui

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem

/** Sound made and heard in the room of `tools/ci/virtual-microphone.sh`. */
object VirtualRoom {
    const val RATE = 48_000

    /** [file] with [length] samples of [sound], from -32768 to 32767. */
    fun wav(file: File, length: Int, sound: (Int) -> Double): File {
        val bytes = ByteBuffer.allocate(length * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(length) { bytes.putShort(sound(it).toInt().toShort()) }
        val format = AudioFormat(RATE.toFloat(), 16, 1, true, false)
        AudioSystem.write(AudioInputStream(ByteArrayInputStream(bytes.array()), format, length.toLong()), AudioFileFormat.Type.WAVE, file)
        return file
    }

    fun samples(bytes: ByteArray): ShortArray =
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { b -> ShortArray(b.remaining()).also(b::get) }
}
