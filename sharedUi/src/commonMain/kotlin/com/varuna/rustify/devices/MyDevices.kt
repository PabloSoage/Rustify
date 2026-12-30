// sharedUi/src/commonMain/kotlin/com/varuna/rustify/devices/MyDevices.kt
package com.varuna.rustify.devices

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.jam.JamRoom
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.sync.DevicesKey
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * "My devices": the person's own phones, tablets and computers seeing what each other plays, driving
 * it, passing it between them, or playing it together (docs serie-4.x/35). The meeting place, the
 * encryption and what a stranger or the broker cannot do are the core's (`core_engine/src/devices.rs`).
 *
 * A device is there only while the app is open or playing: one asleep is not kept awake for this, so
 * the others do not see it. Nothing happens by itself either — a second device that opens while
 * another plays is told, and stays independent until something is chosen.
 *
 * Runs on the main thread, which is the player's.
 */
object MyDevices {
    enum class Problem { NO_ANSWER, NOTHING_THERE, FILE_OF_ITS_OWN, COULD_NOT_PLAY, NO_ROOM }

    data class Ui(
        val on: Boolean = false,
        val connected: Boolean = false,
        val others: List<DeviceStatus> = emptyList(),
        /** The device something was asked of and has not answered yet. */
        val waitingFor: String? = null,
        val problem: Problem? = null,
        /** In the Jam these devices made for themselves. */
        val together: Boolean = false,
        /** How far from the one that leads this one sounds, in milliseconds; null when it leads, or is not known yet. */
        val apart: Long? = null,
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui

    private const val TAG = "MyDevices"
    private const val ENABLED = "devices_enabled"
    private const val ID = "devices_id"
    /** And the name of the output. */
    private const val LATE = "devices_late_ms:"
    private const val HOME = "devices_home"
    private const val PLACE = "devices_place"
    private const val AWAY = "away"
    private const val ANSWER_MS = 40_000L
    private const val START_MS = 30_000L
    /** Kept for a while after the screen goes off or the music stops, so a glance away does not drop it. */
    private const val LINGER_MS = 120_000L
    private const val DRIFT_MS = 4_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private lateinit var platform: AppPlatform
    private lateinit var player: PlayerController
    private var room: JamRoom? = null
    private var name = ""
    private var sync: (suspend () -> Unit)? = null
    private var output: () -> String? = { null }
    private var running: Job? = null
    private var stepping: Job? = null
    private var inStep = InStep()
    private var listening: Job? = null

    private var foreground = true
    private var lastNeeded = 0L
    /** The key it is connected with. */
    private var joinedWith: String? = null
    private var others: Map<String, DeviceStatus> = emptyMap()
    private var said: DeviceStatus? = null
    /** The devices' own Jam, by its code; a Jam with friends is left alone. */
    private var sharedCode: String? = null
    private var hostless = 0

    private class Asked(val id: String, val of: String, val timeout: Job)

    private var asked: Asked? = null
    /** Sessions handed out, by request: the music stops here when one says it plays there. */
    private val handedOut = mutableSetOf<String>()

    private val prefs: KeyValueStore get() = platform.prefs()

    /** [sync] uploads the key to the Drive copy, for the other devices to get. */
    fun start(platform: AppPlatform, player: PlayerController, room: JamRoom?, name: String, sync: (suspend () -> Unit)?, output: () -> String? = { null }) {
        this.platform = platform
        this.player = player
        this.room = room
        this.name = name
        this.sync = sync
        this.output = output
        if (running?.isActive == true) return
        running = scope.launch {
            launch {
                player.state.map { Triple(it.currentTrack?.id, it.isPlaying, it.queue.size) }
                    .distinctUntilChanged().collect { wake.trySend(Unit) }
            }
            run()
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        wake.trySend(Unit)
    }

    /** The key may have come, or changed, with a sync. */
    fun keyChanged() {
        wake.trySend(Unit)
    }

    /** On where there is a key, unless switched off here: turning it on once is enough for every device. */
    private fun isOn(): Boolean = DevicesKey.key(prefs) != null && prefs.getBoolean(ENABLED, true)

    suspend fun setOn(on: Boolean) {
        prefs.putBoolean(ENABLED, on)
        if (on) DevicesKey.ensure(prefs)
        _ui.update { it.copy(on = on) }
        wake.trySend(Unit)
        if (on) sync?.invoke()
    }

    fun dismissProblem() = _ui.update { it.copy(problem = null) }

    @OptIn(ExperimentalUuidApi::class)
    private fun myId(): String = prefs.getString(ID) ?: Uuid.random().toHexString().take(16).also { prefs.putString(ID, it) }

    // ---- Being there -------------------------------------------------------------------------------

    private suspend fun run() {
        var key: String? = null
        while (scope.isActive) {
            try {
                key = if (isOn()) DevicesKey.key(prefs) else null
                _ui.update { it.copy(on = key != null) }
                val now = currentTimeMillis()
                if (foreground || player.state.value.isPlaying) lastNeeded = now
                val wanted = key?.takeIf { now - lastNeeded < LINGER_MS }
                if (wanted != joinedWith) {
                    part()
                    if (wanted != null) join(wanted)
                }
                if (joinedWith != null) {
                    keepRoom()
                    describe()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "devices", e)
            }
            when {
                joinedWith != null -> withTimeoutOrNull(if (player.state.value.isPlaying) 3_000L else 10_000L) { wake.receive() }
                // On, with nobody there: whatever would change that wakes it.
                else -> wake.receive()
            }
        }
    }

    private suspend fun join(key: String) {
        val port = room?.port ?: JamSession.DEFAULT_PORT
        CoreRequests.devicesJoin(buildJsonObject {
            put("brokerHost", room?.broker ?: JamSession.DEFAULT_BROKER)
            put("brokerPort", port)
            put("tls", port == 8883)
            put("key", key)
            put("id", myId())
        })
        joinedWith = key
        said = null
        listening = scope.launch { listen() }
    }

    private suspend fun part() {
        if (joinedWith == null) return
        joinedWith = null
        listening?.cancel()
        others = emptyMap()
        _ui.update { it.copy(connected = false, others = emptyList()) }
        runCatching { CoreRequests.devicesLeave() }
    }

    private fun mine(): DeviceStatus {
        val st = player.state.value
        val shared = sharedCode
        val r = room?.takeIf { it.part != JamRoom.Part.NONE }?.let {
            DeviceStatus.Room(it.code, it.part == JamRoom.Part.HOST, shared != null && JamRoom.sameCode(shared, it.code))
        }
        return DeviceStatus(
            id = myId(), name = name, kind = platform.kind.name,
            playing = st.isPlaying, track = st.currentTrack,
            index = player.currentQueuePosition(st).coerceAtLeast(0), queueSize = st.queue.size,
            positionMs = st.positionMs, durationMs = st.durationMs, atMs = currentTimeMillis(), room = r,
        )
    }

    /** Says what this device is doing when that is not what the others would already work out. */
    private suspend fun describe() {
        val now = mine()
        val before = said
        val same = before != null &&
            before.copy(positionMs = 0, atMs = 0) == now.copy(positionMs = 0, atMs = 0) &&
            abs(before.positionAt(now.atMs) - now.positionMs) < DRIFT_MS
        if (same) return
        CoreRequests.devicesPublish(RustifyJson.encodeToJsonElement(DeviceStatus.serializer(), now) as JsonObject)
        said = now
    }

    private suspend fun listen() {
        while (scope.isActive) {
            val asked = currentTimeMillis()
            val events = runCatching { CoreRequests.devicesPoll(10_000) }.getOrElse {
                if (it is CancellationException) throw it
                emptyList()
            }
            events.forEach { event ->
                runCatching { hear(event) }.onFailure { if (it is CancellationException) throw it else Log.w(TAG, "message", it) }
            }
            // An answer at once with nothing in it is a connection that is not there: not in a hurry.
            if (events.isEmpty() && currentTimeMillis() - asked < 500) delay(1_000)
        }
    }

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun hear(event: JsonObject) {
        when (event.text("type")) {
            "connected" -> {
                _ui.update { it.copy(connected = true) }
                scope.launch { runCatching { arrive() }.onFailure { if (it is CancellationException) throw it else Log.w(TAG, "arriving", it) } }
            }
            "disconnected" -> {
                others = emptyMap()
                _ui.update { it.copy(connected = false, others = emptyList()) }
            }
            "devices" -> {
                others = (event["devices"] as? JsonObject).orEmpty().mapNotNull { (id, status) ->
                    runCatching { id to RustifyJson.decodeFromJsonElement(DeviceStatus.serializer(), status) }.getOrNull()
                }.toMap()
                _ui.update { it.copy(connected = true, others = others.values.sortedWith(compareBy({ d -> !d.playing }, { d -> d.name }))) }
            }
            // Apart: starting a song takes seconds, and the next message may be about it.
            "message" -> (event["body"] as? JsonObject)?.let { body ->
                scope.launch { runCatching { obey(event.text("from"), body) }.onFailure { Log.w(TAG, "message", it) } }
            }
        }
    }

    // ---- Getting home ------------------------------------------------------------------------------

    /** The device the music goes on at on getting where it is; null for none. */
    fun home(): Pair<String, String>? = prefs.getString(HOME)?.split('\n', limit = 2)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun setHome(device: Pair<String, String>?) {
        prefs.putString(HOME, device?.let { "${it.first}\n${it.second}" }.orEmpty())
        // From here on: being there already is not getting there.
        prefs.putString(PLACE, "")
        if (device != null) scope.launch { runCatching { here() }.getOrNull()?.let { prefs.putString(PLACE, it) } }
    }

    /** The network this device is in; [AWAY] over a telephone's data. */
    private suspend fun here(): String = if (platform.isMetered()) AWAY else CoreRequests.devicesPlace(DevicesKey.key(prefs) ?: return AWAY)

    /** A connection was made, which is what changing networks comes to. The other device knows whether this is where it is. */
    private suspend fun arrive() {
        val home = home() ?: return
        val now = here()
        val before = prefs.getString(PLACE).orEmpty()
        prefs.putString(PLACE, now)
        if (before.isEmpty() || before == now || now == AWAY || !player.state.value.isPlaying) return
        withTimeoutOrNull(15_000) { while (home.first !in others) delay(500) } ?: return
        say(home.first, "near", "") { put("place", now) }
    }

    // ---- What another device asks ------------------------------------------------------------------

    private suspend fun obey(from: String, m: JsonObject) {
        val request = m.text("request")
        when (m.text("type")) {
            "control" -> when (m.text("action")) {
                "play" -> player.play()
                "pause" -> player.pause()
                "next" -> player.skipToNext()
                "previous" -> player.skipToPrevious()
                "seek" -> (m["positionMs"] as? JsonPrimitive)?.longOrNull?.let { player.seekTo(it.coerceAtLeast(0)) }
            }
            "give" -> {
                val session = session()
                if (session == null) {
                    say(from, "cannot", request) { put("why", (if (player.state.value.currentTrack == null) Problem.NOTHING_THERE else Problem.FILE_OF_ITS_OWN).name) }
                } else {
                    handedOut += request
                    say(from, "session", request) { put("session", RustifyJson.encodeToJsonElement(HandedSession.serializer(), session)) }
                }
            }
            // It has got where this one is, playing: the music goes on here, unless there is some already.
            "near" -> if (platform.kind != AppPlatform.Kind.WEB && !player.state.value.isPlaying && m.text("place") == here()) bringHere(from)
            // Many a minute, so with nothing more in them than what is needed.
            "where" -> {
                val st = player.state.value
                say(from, "here", request) {
                    put("at", currentTimeMillis())
                    put("track", st.currentTrack?.id)
                    put("positionMs", player.positionNow() - late())
                    put("playing", st.isPlaying && !st.isBuffering)
                }
            }
            "here" -> request.toLongOrNull()?.let { askedAt ->
                fun long(key: String) = (m[key] as? JsonPrimitive)?.longOrNull ?: 0
                inStep.heard(InStep.Answer(askedAt, long("at"), m.text("track").ifEmpty { null }, long("positionMs"), m.text("playing") == "true"), currentTimeMillis())
            }
            "session" -> {
                val session = (m["session"] as? JsonObject)?.let { RustifyJson.decodeFromJsonElement(HandedSession.serializer(), it) }
                val plays = session != null && playHere(session)
                if (plays) say(from, "took", request) else say(from, "cannot", request) { put("why", Problem.COULD_NOT_PLAY.name) }
                if (asked?.id == request) answered(if (plays) null else Problem.COULD_NOT_PLAY)
            }
            // Only now, with the other one sounding, does the music stop here.
            "took" -> if (handedOut.remove(request)) {
                leaveShared()
                player.pause()
                if (asked?.id == request) answered(null)
            }
            "cannot" -> {
                handedOut.remove(request)
                if (asked?.id == request) answered(Problem.entries.firstOrNull { it.name == m.text("why") } ?: Problem.NO_ANSWER)
            }
            "together" -> {
                val r = room
                val why = when {
                    r == null -> "no room"
                    r.part == JamRoom.Part.NONE -> r.open().also { if (it == null) sharedCode = r.code }
                    else -> null
                }
                if (r == null || why != null) {
                    say(from, "cannot", request) { put("why", Problem.NO_ROOM.name) }
                } else {
                    // Said first, so the one entering already sees who carries the room.
                    describe()
                    say(from, "room", request) {
                        put("code", r.code)
                        put("shared", sharedCode != null && JamRoom.sameCode(sharedCode.orEmpty(), r.code))
                    }
                }
            }
            "room" -> if (asked?.id == request) {
                val code = m.text("code")
                val why = room?.enter(code) ?: if (room == null) "no room" else null
                sharedCode = code.takeIf { why == null && m.text("shared") == "true" }
                hostless = 0
                answered(if (why == null) null else Problem.NO_ROOM)
                wake.trySend(Unit)
            }
        }
    }

    private suspend fun say(to: String, type: String, request: String, more: JsonObjectBuilder.() -> Unit = {}) =
        CoreRequests.devicesSend(to, buildJsonObject {
            put("type", type)
            put("request", request)
            more()
        })

    private fun session(): HandedSession? {
        val st: AudioPlayerState = player.state.value
        return HandedSession.of(st.queue, player.currentQueuePosition(st), st.positionMs, st.isPlaying, currentTimeMillis(), player.queueContext)
    }

    /** Plays [session], and answers whether it really sounds: the other device waits for that. */
    private suspend fun playHere(session: HandedSession): Boolean {
        val track = session.tracks.getOrNull(session.index) ?: return false
        leaveShared()
        player.loadPlaylist(session.tracks, session.index, context = session.context(), startPositionMs = session.startAt(currentTimeMillis()))
        val sounds = withTimeoutOrNull(START_MS) {
            player.state.first { it.currentTrack?.id == track.id && it.isPlaying && !it.isBuffering }
        } != null
        if (!sounds) player.pause()
        return sounds
    }

    // ---- What this device asks ---------------------------------------------------------------------

    @OptIn(ExperimentalUuidApi::class)
    private fun ask(device: String, send: suspend (request: String) -> Unit) {
        asked?.timeout?.cancel()
        val request = Uuid.random().toHexString()
        asked = Asked(request, device, scope.launch {
            delay(ANSWER_MS)
            handedOut.remove(request)
            if (asked?.id == request) answered(Problem.NO_ANSWER)
        })
        _ui.update { it.copy(waitingFor = device, problem = null) }
        scope.launch {
            runCatching { send(request) }.onFailure {
                Log.w(TAG, "ask", it)
                handedOut.remove(request)
                if (asked?.id == request) answered(Problem.NO_ANSWER)
            }
        }
    }

    private fun answered(problem: Problem?) {
        // The caller may be the timeout itself; cancelling it then changes nothing.
        asked?.timeout?.cancel()
        asked = null
        _ui.update { it.copy(waitingFor = null, problem = problem) }
    }

    /** Remote control. [action]: play, pause, next, previous, or seek with [positionMs]. */
    fun control(device: String, action: String, positionMs: Long? = null) {
        scope.launch {
            runCatching {
                say(device, "control", "") {
                    put("action", action)
                    positionMs?.let { put("positionMs", it) }
                }
            }.onFailure { _ui.update { ui -> ui.copy(problem = Problem.NO_ANSWER) } }
        }
    }

    /** What [device] plays goes on here, and stops there. */
    fun bringHere(device: String) = ask(device) { say(device, "give", it) }

    /** What this device plays goes on in [device], and stops here. */
    fun sendTo(device: String) {
        val session = session()
        if (session == null) {
            _ui.update { it.copy(problem = Problem.FILE_OF_ITS_OWN) }
            return
        }
        ask(device) {
            handedOut += it
            say(device, "session", it) { put("session", RustifyJson.encodeToJsonElement(HandedSession.serializer(), session)) }
        }
    }

    /** Both at once: a Jam nobody types a code for, carried on by another when its host leaves. */
    fun playTogether(device: String) = ask(device) { say(device, "together", it) }

    fun stopTogether() {
        scope.launch {
            leaveShared()
            player.pause()
            wake.trySend(Unit)
        }
    }

    /** How much later than it is told to this device sounds: a wireless speaker, a television. */
    fun late(): Long = prefs.getInt(LATE + output().orEmpty(), 0).toLong()
    fun setLate(ms: Int) = prefs.putInt(LATE + output().orEmpty(), ms)

    /** While they play together, keeps this one with the one that leads. */
    private fun keepInStep() {
        val code = sharedCode
        val leader = if (code == null || room?.part != JamRoom.Part.GUEST) null else others.values.firstOrNull { d -> d.room?.let { it.host && JamRoom.sameCode(it.code, code) } == true }?.id
        if (leader == null) {
            stepping?.cancel()
            stepping = null
            _ui.update { it.copy(apart = null) }
            return
        }
        if (stepping?.isActive == true) return
        inStep = InStep()
        stepping = scope.launch {
            var round = 0
            var song: String? = null
            while (isActive) {
                runCatching { say(leader, "where", currentTimeMillis().toString()) }
                // The answer to this one, or it counts for the next.
                delay(700)
                val st = player.state.value
                val id = st.currentTrack?.id
                if (id != song) { song = id; round = 0 }
                val drift = inStep.drift(id, player.positionNow(), st.isPlaying && !st.isBuffering, currentTimeMillis(), late())
                if (drift != null && id != null) {
                    _ui.update { it.copy(apart = drift) }
                    if (round >= 2) inStep.jump(id, drift, player.positionNow())?.let(player::seekTo)
                }
                // Close together until it is in step, and then only to see that it stays.
                delay(if (round++ < 12) 800 else 12_000)
            }
        }
    }

    private suspend fun leaveShared() {
        val code = sharedCode ?: return
        sharedCode = null
        room?.takeIf { JamRoom.sameCode(it.code, code) }?.exit()
        _ui.update { it.copy(together = false) }
        keepInStep()
    }

    private suspend fun keepRoom() {
        val r = room ?: return
        // Left from the Jam's own dialog, or put in another room.
        if (sharedCode != null && !JamRoom.sameCode(sharedCode.orEmpty(), r.code)) sharedCode = null
        _ui.update { it.copy(together = sharedCode != null) }
        keepInStep()
        if (sharedCode == null || !_ui.value.connected) {
            hostless = 0
            return
        }
        when (RoomKeeping.move(mine(), others.values)) {
            RoomKeeping.Move.NOTHING -> hostless = 0
            RoomKeeping.Move.STEP_DOWN -> r.enter(r.code)
            // Twice in a row: the host's own word may still be on its way.
            RoomKeeping.Move.TAKE_OVER -> if (++hostless >= 2) {
                hostless = 0
                r.takeOver()?.let { Log.w(TAG, "could not carry the room on: $it") }
            }
        }
    }
}
