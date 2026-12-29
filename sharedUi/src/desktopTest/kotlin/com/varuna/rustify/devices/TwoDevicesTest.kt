package com.varuna.rustify.devices

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.engine.CorePlayerBackend
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.engine.StreamResolver
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.jam.NativeJamCore
import com.varuna.rustify.platform.DesktopStores
import com.varuna.rustify.player.DesktopPlayerController
import com.varuna.rustify.player.RoomPlayer
import com.varuna.rustify.sync.DevicesKey
import com.varuna.rustify.ui.DesktopAppPlatform
import com.varuna.rustify.ui.VirtualRoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Two Rustifys in one room, each a process with its own engine, meeting at a broker of their own and told to play
 * together. The same song beeps lower in one than in the other, so what the room heard says how far apart they sound.
 * Only with `tools/ci/virtual-microphone.sh`, and `mosquitto` installed.
 */
class TwoDevicesTest {
    private fun device(name: String, hz: Int, port: Int, key: String): Process {
        val folder = Files.createTempDirectory("rustify-$name").toFile()
        val song = VirtualRoom.wav(File(folder, "song.wav"), SECONDS * VirtualRoom.RATE) { t ->
            if (t % VirtualRoom.RATE < BEEP) sin(2 * PI * hz * t / VirtualRoom.RATE) * 9_000 else 0.0
        }
        return ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-Djava.awt.headless=true",
            "-Djava.library.path=" + System.getProperty("java.library.path"), "-cp", System.getProperty("java.class.path"),
            "com.varuna.rustify.devices.OneDevice", name, port.toString(), key, song.path,
        ).also { it.environment()["RUSTIFY_PORTABLE_DIR"] = folder.path }.inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE).start()
    }

    /** When each beep of [hz] began in what was [heard], in milliseconds. */
    private fun beeps(heard: ShortArray, hz: Int): List<Int> {
        val step = VirtualRoom.RATE / 1_000
        val loud = DoubleArray(heard.size / step - 5) { ms ->
            var a = 0.0
            var b = 0.0
            for (i in 0 until 5 * step) {
                val turn = 2 * PI * hz * i / VirtualRoom.RATE
                a += heard[ms * step + i] * cos(turn)
                b += heard[ms * step + i] * sin(turn)
            }
            a * a + b * b
        }
        val enough = loud.max() / 4
        val found = mutableListOf<Int>()
        loud.forEachIndexed { ms, l -> if (l > enough && ms - (found.lastOrNull() ?: -1_000) > 300) found += ms }
        return found
    }

    @Test
    fun twoDevicesSoundAsOne() {
        if (System.getenv("RUSTIFY_VIRTUAL_MICROPHONE") == null) return
        val port = 18_830
        val key = runBlocking { CoreRequests.devicesNewKey() }
        val running = mutableListOf(ProcessBuilder("mosquitto", "-p", port.toString()).inheritIO().start())
        val file = File.createTempFile("room", ".raw")
        try {
            running += device("leads", LOW, port, key)
            Thread.sleep(3_000)
            running += device("follows", HIGH, port, key)
            Thread.sleep(40_000)
            val ear = ProcessBuilder("parec", "-d", "room.monitor", "--rate=${VirtualRoom.RATE}", "--channels=1", "--format=s16le").redirectOutput(file).start()
            running += ear
            Thread.sleep(12_000)
        } finally {
            running.asReversed().forEach { it.destroy(); it.waitFor(5, TimeUnit.SECONDS) }
        }
        val heard = VirtualRoom.samples(file.readBytes())
        val low = beeps(heard, LOW)
        val high = beeps(heard, HIGH)
        println("beeps of one: $low, of the other: $high")
        assertTrue(low.size in 9..13 && high.size in 9..13, "heard ${low.size} and ${high.size} beeps in 12 s")
        val apart = high.map { h -> h - low.minBy { abs(it - h) } }.sorted()[high.size / 2]
        println("they sound $apart ms apart")
        assertTrue(abs(apart) <= 60, "$apart ms apart")
    }

    companion object {
        const val SECONDS = 180
        private const val BEEP = VirtualRoom.RATE / 20
        private const val LOW = 1_000
        private const val HIGH = 3_000
    }
}

/** One of the two: the app without its windows. The song is the same for both, and each has its own file of it. */
object OneDevice {
    @JvmStatic
    fun main(args: Array<String>) {
        val (name, port, key, song) = args
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            val platform = DesktopAppPlatform("ES")
            DevicesKey.store(platform.prefs(), buildJsonObject { put("key", key) })
            val queue = QueuePlayer(scope, CorePlayerBackend)
            val player = DesktopPlayerController(queue, scope, platform)
            queue.sources = object : StreamResolver.Sources {
                override suspend fun resolve(track: FullTrack, hint: String?) = StreamResolver.Stream(url = File(song).toURI().toString(), success = true)
            }
            queue.start()
            val jam = JamSession(scope, NativeJamCore, RoomPlayer { player }, DesktopStores.named(null), name)
            jam.setBroker("127.0.0.1", port.toInt())
            MyDevices.start(platform, player, jam, name, sync = null)
            if (name == "leads") {
                player.loadPlaylist(listOf(FullTrack(id = "4uLU6hMCjMI75M1A2tKUQC", name = "Beeps", durationMs = TwoDevicesTest.SECONDS * 1_000)))
            } else {
                val other = MyDevices.ui.first { ui -> ui.others.any { it.playing } }.others.first { it.playing }
                println("$name: there is ${other.name}")
                MyDevices.playTogether(other.id)
            }
            while (true) {
                delay(2_000)
                val ui = MyDevices.ui.value
                println("$name: at ${player.positionNow()}, playing ${player.state.value.isPlaying}, together ${ui.together}, apart ${ui.apart}, ${ui.problem ?: "well"}")
            }
        }
        // Until whoever started it goes.
        while (System.`in`.read() >= 0) Unit
        exitProcess(0)
    }
}
