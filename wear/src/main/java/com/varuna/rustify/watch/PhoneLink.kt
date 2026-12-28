package com.varuna.rustify.watch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.metrics.PlayEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** The watch's half of the link: what the phone says it plays, its library, and the songs it sends. */
class PhoneLink(context: Context, private val music: WatchMusic) : WatchEars {
    lateinit var wire: WatchWire

    /** [now], heard at [at] of this watch's clock: the two clocks are never compared. */
    data class Heard(val now: WatchNow, val at: Long)

    /** Bytes of the song that is coming. */
    data class Coming(val id: String, val done: Long, val total: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _heard = MutableStateFlow<Heard?>(null)
    val heard: StateFlow<Heard?> = _heard.asStateFlow()
    private val _cover = MutableStateFlow<Pair<String, Bitmap>?>(null)
    val cover: StateFlow<Pair<String, Bitmap>?> = _cover.asStateFlow()
    private val _lyrics = MutableStateFlow<WatchLyrics?>(null)
    val lyrics: StateFlow<WatchLyrics?> = _lyrics.asStateFlow()
    private val _shelves = MutableStateFlow<Map<String, WatchShelf>>(emptyMap())
    val shelves: StateFlow<Map<String, WatchShelf>> = _shelves.asStateFlow()

    /** Null until it was looked for. */
    private val _near = MutableStateFlow<Boolean?>(null)
    val near: StateFlow<Boolean?> = _near.asStateFlow()
    private val _coming = MutableStateFlow<Coming?>(null)
    val coming: StateFlow<Coming?> = _coming.asStateFlow()

    @Volatile private var phone: String? = null
    private val awaited = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    @Volatile private var lastByteAt = 0L

    private val plays = File(context.filesDir, "plays.json")
    private val events = ListSerializer(PlayEvent.serializer())

    // --- While somebody looks ---

    /** Runs while the app is on screen: finds the phone and keeps it telling. */
    suspend fun look() {
        try {
            while (true) {
                val here = say(WatchPaths.HELLO, WatchWords.pack(WatchHello(_cover.value?.first.orEmpty(), _lyrics.value?.id.orEmpty())))
                if (here) tellPlays()
                delay(if (here) 30_000 else 5_000)
            }
        } finally {
            withContext(NonCancellable) { phone?.let { wire.say(it, WatchPaths.BYE) } }
        }
    }

    private suspend fun find(): String? = wire.others().firstOrNull().also {
        phone = it
        _near.value = it != null
    }

    private suspend fun say(path: String, body: ByteArray): Boolean {
        val to = phone ?: find() ?: return false
        return wire.say(to, path, body).also { if (!it) { phone = null; _near.value = false } }
    }

    fun tell(what: WatchDo, value: Long = 0, id: String = "") {
        scope.launch { say(WatchPaths.DO, WatchWords.pack(WatchCommand(what, value, id))) }
    }

    // --- The library ---

    fun ask(shelf: String) {
        scope.launch { say(WatchPaths.SHELF, WatchWords.pack(WatchAsk(shelf))) }
    }

    /** The folder to its last song; null when the phone did not answer. */
    suspend fun whole(shelf: String): WatchShelf? {
        _shelves.update { it - shelf }
        if (!say(WatchPaths.SHELF, WatchWords.pack(WatchAsk(shelf, whole = true)))) return null
        return withTimeoutOrNull(60_000) { _shelves.mapNotNull { it[shelf] }.first { it.whole } }
    }

    // --- Songs ---

    /** True once the song is here, or the phone said it will not be. False when it is out of reach. */
    suspend fun bring(song: PlayEvent): Boolean {
        val arrival = awaited.getOrPut(song.trackId) { CompletableDeferred() }
        lastByteAt = SystemClock.elapsedRealtime()
        try {
            if (!say(WatchPaths.SONG, WatchWords.pack(song))) return false
            while (withTimeoutOrNull(2_000) { arrival.await() } == null) {
                // The phone may have to find it on the internet first.
                if (SystemClock.elapsedRealtime() - lastByteAt > QUIET_MS) return false
            }
            return true
        } finally {
            awaited.remove(song.trackId)
            _coming.value = null
        }
    }

    override fun stream(from: String, path: String, input: InputStream) {
        if (path != WatchPaths.SONG) return
        val (head, cover) = WatchWords.readSong(input, { music.part(it.song.trackId) }) { head, done ->
            lastByteAt = SystemClock.elapsedRealtime()
            _coming.value = Coming(head.song.trackId, done, head.bytes)
        }
        music.arrived(head, cover)
        awaited[head.song.trackId]?.complete(Unit)
    }

    // --- What was heard here ---

    @Synchronized
    fun played(event: PlayEvent) {
        write(read() + event)
        scope.launch { tellPlays() }
    }

    private fun read(): List<PlayEvent> = runCatching { RustifyJson.decodeFromString(events, plays.readText()) }.getOrDefault(emptyList())
    private fun write(all: List<PlayEvent>) = plays.writeText(RustifyJson.encodeToString(events, all.takeLast(MOST_PLAYS)))

    private suspend fun tellPlays() {
        val some = synchronized(this) { read() }.take(PLAYS_AT_ONCE)
        if (some.isNotEmpty()) say(WatchPaths.PLAYS, WatchWords.pack(events, some))
    }

    override fun heard(from: String, path: String, body: ByteArray) {
        phone = from
        _near.value = true
        when (path) {
            WatchPaths.NOW -> WatchWords.unpack<WatchNow>(body)?.let { _heard.value = Heard(it, SystemClock.elapsedRealtime()) }
            WatchPaths.COVER -> WatchWords.unpackCover(body)?.let { (id, jpeg) ->
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { _cover.value = id to it }
            }
            WatchPaths.LYRICS -> WatchWords.unpack<WatchLyrics>(body)?.let { _lyrics.value = it }
            WatchPaths.SHELF -> WatchWords.unpack<WatchShelf>(body)?.let { shelf -> _shelves.update { it + (shelf.id to shelf) } }
            WatchPaths.NO_SONG -> WatchWords.unpack<WatchNoSong>(body)?.let {
                Log.i("PhoneLink", "${it.id} is not coming: ${it.why}")
                music.refused(it)
                awaited[it.id]?.complete(Unit)
            }
            // The phone has the first of them: the next go.
            WatchPaths.PLAYS -> WatchWords.unpack<Int>(body)?.let { kept ->
                synchronized(this) { write(read().drop(kept)) }
                scope.launch { tellPlays() }
            }
        }
    }

    private companion object {
        const val QUIET_MS = 150_000L
        const val MOST_PLAYS = 2_000
        const val PLAYS_AT_ONCE = 100
    }
}
