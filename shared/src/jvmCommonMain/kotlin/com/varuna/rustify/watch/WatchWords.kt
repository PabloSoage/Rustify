package com.varuna.rustify.watch

import com.varuna.rustify.bridge.RustifyJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** How what is in [WatchPaths] travels. A message takes 100 KB, so the JSON goes compressed. */
object WatchWords {
    const val MESSAGE_MAX = 100_000
    private const val JSON_MAX = 8 shl 20
    private const val HEAD_MAX = 1 shl 20
    private const val COVER_MAX = 1 shl 20
    private const val SONG_MAX = 200L shl 20
    private const val MAGIC = 0x52575331 // RWS1

    inline fun <reified T> pack(value: T): ByteArray = pack(serializer<T>(), value)

    /** Null when it is not what was expected: the other side may be another version. */
    inline fun <reified T> unpack(bytes: ByteArray): T? = unpack(serializer<T>(), bytes)

    fun <T> pack(of: KSerializer<T>, value: T): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(RustifyJson.encodeToString(of, value).encodeToByteArray()) }
    }.toByteArray()

    fun <T> unpack(of: KSerializer<T>, bytes: ByteArray): T? = runCatching {
        val json = GZIPInputStream(bytes.inputStream()).use { it.upTo(JSON_MAX) }
        RustifyJson.decodeFromString(of, json.decodeToString())
    }.getOrNull()

    fun packCover(id: String, jpeg: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        DataOutputStream(out).run { writeUTF(id); write(jpeg) }
    }.toByteArray()

    fun unpackCover(bytes: ByteArray): Pair<String, ByteArray>? = runCatching {
        DataInputStream(bytes.inputStream()).run { readUTF() to readBytes() }
    }.getOrNull()

    /** A whole song: its head, its cover and its audio, whose length is [WatchSongHead.bytes]. */
    fun writeSong(out: OutputStream, head: WatchSongHead, cover: ByteArray?, audio: InputStream) {
        val to = DataOutputStream(out)
        val said = pack(head.copy(coverBytes = cover?.size ?: 0))
        to.writeInt(MAGIC)
        to.writeInt(said.size)
        to.write(said)
        cover?.let(to::write)
        audio.copyTo(to, 64 shl 10)
        to.flush()
    }

    /** Reads one, its audio into the file [part] says; [progress] is told the bytes so far. One cut short throws. */
    fun readSong(from: InputStream, part: (WatchSongHead) -> File, progress: (WatchSongHead, Long) -> Unit = { _, _ -> }): Pair<WatchSongHead, ByteArray?> {
        val input = DataInputStream(from)
        if (input.readInt() != MAGIC) throw IOException("not a song")
        val head = unpack<WatchSongHead>(input.exactly(input.readInt(), HEAD_MAX)) ?: throw IOException("a head that cannot be read")
        val cover = if (head.coverBytes > 0) input.exactly(head.coverBytes, COVER_MAX) else null
        if (head.bytes !in 1..SONG_MAX) throw IOException("a song of ${head.bytes} bytes")
        part(head).outputStream().use { out ->
            val buffer = ByteArray(64 shl 10)
            var left = head.bytes
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) throw EOFException("$left bytes short")
                out.write(buffer, 0, n)
                left -= n
                progress(head, head.bytes - left)
            }
        }
        return head to cover
    }

    private fun DataInputStream.exactly(size: Int, most: Int): ByteArray {
        if (size !in 0..most) throw IOException("$size bytes are too many")
        return ByteArray(size).also(::readFully)
    }

    private fun InputStream.upTo(most: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 shl 10)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > most) throw IOException("too long")
            out.write(buffer, 0, n)
        }
    }
}

/** How one side reaches the other: Google's Data Layer, or a socket between two emulators. */
interface WatchWire {
    /** The devices with Rustify in reach. */
    suspend fun others(): List<String>
    suspend fun say(to: String, path: String, body: ByteArray = ByteArray(0)): Boolean
    suspend fun stream(to: String, path: String, write: (OutputStream) -> Unit): Boolean
}

/** What a [WatchWire] calls with what arrives, on a thread of its own. */
interface WatchEars {
    fun heard(from: String, path: String, body: ByteArray)
    fun stream(from: String, path: String, input: InputStream) {}
}
