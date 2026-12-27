package com.varuna.rustify.bridge

import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.LatestWrite
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A download that was asked for: what it takes to start it again after the app was closed. */
@Serializable
data class DownloadOrder(val id: String, val title: String, val artist: String, val folder: String, val track: FullTrack? = null) {
    /** The song as the screen had it, or made of the little that was known. */
    fun song(): FullTrack = track?.takeIf { it.id == id } ?: FullTrack(
        id = id, name = title, externalUri = "", explicit = false, durationMs = 0, isrc = "",
        artists = if (artist.isBlank()) emptyList() else artist.split(",").map { SimpleArtist("", it.trim(), "", null) },
        album = null,
    )
}

/**
 * The downloads in order, the same on every platform: a few at once and the rest waiting, each with its state for the
 * Downloads screen. [run] fetches one, says how far it is, and throws when it cannot.
 *
 * What has not ended is kept in [kept], so that what the closing of the app cut short is started again ([resume]).
 */
class DownloadQueue(
    private val kept: AppFile?,
    private val messageOf: suspend (Exception) -> String,
    private val run: suspend (DownloadOrder, (Int) -> Unit) -> Unit,
) {
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _active = MutableStateFlow(0)
    val active: StateFlow<Int> = _active.asStateFlow()

    private class Going(val order: DownloadOrder, val job: Job)

    private val lock = Lock()
    private val going = LinkedHashMap<String, Going>()
    private var resumed = false
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val turns = Semaphore(PARALLEL)
    private val file = LatestWrite(scope, "the pending downloads") {
        kept?.writeTextAtomically(RustifyJson.encodeToString(ORDERS, lock.locked { going.values.map { it.order } }))
    }

    /** Asked again while it is going, it is the same one. */
    fun add(order: DownloadOrder) {
        val job = scope.launch(start = CoroutineStart.LAZY) { turns.withPermit { process(order) } }
        val fresh = lock.locked { if (order.id in going) false else { going[order.id] = Going(order, job); true } }
        if (!fresh) return
        val task = DownloadTask(order.id, order.title, order.artist, DownloadStatus.QUEUED, track = order.track)
        _tasks.update { list -> if (list.any { it.id == order.id }) list.map { if (it.id == order.id) task else it } else list + task }
        changed()
        job.start()
    }

    /** Stopped or never started, and gone from the list. */
    fun cancel(id: String) {
        val one = lock.locked { going.remove(id) }
        _tasks.update { list -> list.filter { it.id != id } }
        changed()
        one?.job?.cancel()
    }

    fun clearEnded() = _tasks.update { list -> list.filter { it.status != DownloadStatus.COMPLETE && it.status != DownloadStatus.ERROR } }

    /** Starts again what the last run left; true when there was something. Once: after that the list is this run's. */
    fun resume(): Boolean {
        if (lock.locked { resumed.also { resumed = true } }) return false
        val left = try {
            kept?.readTextOrNull()?.takeIf { it.isNotBlank() }?.let { RustifyJson.decodeFromString(ORDERS, it) }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "the pending downloads could not be read", e)
            emptyList()
        }
        left.forEach(::add)
        return left.isNotEmpty()
    }

    suspend fun untilDone() {
        active.first { it == 0 }
    }

    private suspend fun process(order: DownloadOrder) {
        tell(order.id, DownloadStatus.RESOLVING)
        try {
            var last = -1
            run(order) { percent ->
                val now = percent.coerceIn(0, 100)
                if (now != last) {
                    last = now
                    tell(order.id, DownloadStatus.DOWNLOADING, now)
                }
            }
            end(order, DownloadStatus.COMPLETE, 100)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download failed for ${order.id}", e)
            end(order, DownloadStatus.ERROR, error = messageOf(e))
        }
    }

    private suspend fun end(order: DownloadOrder, status: DownloadStatus, progress: Int = 0, error: String? = null) {
        // One that was cancelled, and perhaps asked for again since, is not this one's to end.
        val mine = kotlin.coroutines.coroutineContext[Job]
        if (!lock.locked { if (going[order.id]?.job === mine) going.remove(order.id) != null else false }) return
        tell(order.id, status, progress, error, ended = true)
        changed()
    }

    /** Said late, after the end, it changes nothing: the state only goes forward. */
    private fun tell(id: String, status: DownloadStatus, progress: Int = 0, error: String? = null, ended: Boolean = false) {
        if (!ended && lock.locked { id !in going }) return
        _tasks.update { list -> list.map { if (it.id == id) it.copy(status = status, progress = progress, errorMessage = error) else it } }
    }

    private fun changed() {
        _active.value = lock.locked { going.size }
        if (kept != null) file.save()
    }

    private companion object {
        const val TAG = "Downloads"

        /** At once: more is a burst that YouTube takes for a robot, and a phone running that many yt-dlp. */
        const val PARALLEL = 2
        val ORDERS = ListSerializer(DownloadOrder.serializer())
    }
}
