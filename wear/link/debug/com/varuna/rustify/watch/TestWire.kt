package com.varuna.rustify.watch

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Debug builds only: two emulators cannot be paired without Google's own app and an account, so they talk by sockets. On when
 * `files/watch-wire.txt` says `<port listened on> <host>:<port of the other>`; `tools/watch-pair.sh` writes it.
 */
internal class TestWire private constructor(private val listen: Int, private val host: String, private val port: Int, private val ears: WatchEars) : WatchWire {
    init {
        thread(name = "test-wire", isDaemon = true) {
            ServerSocket(listen, 8, InetAddress.getByName("127.0.0.1")).use { server ->
                while (true) {
                    val from = server.accept()
                    thread(isDaemon = true) { runCatching { from.use(::hear) }.onFailure { Log.w("TestWire", "lost", it) } }
                }
            }
        }
    }

    private fun hear(from: Socket) {
        val input = DataInputStream(from.getInputStream().buffered())
        val path = input.readUTF()
        val size = input.readInt()
        val body = if (size >= 0) ByteArray(size).also(input::readFully) else null
        if (body == null) ears.stream(PEER, path, input)
        // The other end waits for this before it closes: adb drops what is on its way when it does.
        from.getOutputStream().write(1)
        if (body != null) ears.heard(PEER, path, body)
    }

    private suspend fun reach(write: (DataOutputStream) -> Unit): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket(host, port).use { s ->
                s.soTimeout = 60_000
                DataOutputStream(s.getOutputStream().buffered()).also(write).flush()
                check(s.getInputStream().read() == 1) { "nobody heard it" }
            }
        }
            .onFailure { Log.i("TestWire", "${it.message}") }.isSuccess
    }

    override suspend fun others(): List<String> = listOf(PEER)

    override suspend fun say(to: String, path: String, body: ByteArray): Boolean =
        body.size <= WatchWords.MESSAGE_MAX && reach { it.writeUTF(path); it.writeInt(body.size); it.write(body) }

    override suspend fun stream(to: String, path: String, write: (OutputStream) -> Unit): Boolean =
        reach { it.writeUTF(path); it.writeInt(-1); write(it) }

    companion object {
        private const val PEER = "test"

        /** With sockets nobody wakes the phone's half when the watch speaks: the app has to start it. */
        fun on(context: Context): Boolean = File(context.filesDir, "watch-wire.txt").exists()

        fun of(context: Context, ears: WatchEars): WatchWire? {
            val said = runCatching { File(context.filesDir, "watch-wire.txt").readText().trim() }.getOrNull() ?: return null
            val (listen, to) = said.split(' ')
            return TestWire(listen.toInt(), to.substringBefore(':'), to.substringAfter(':').toInt(), ears)
        }
    }
}
