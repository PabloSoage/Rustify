package com.varuna.rustify.player

import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.AppFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The saved queues of a player ([SavedQueues]). The one the queue came from is saved again, with where it got to, when another
 * is loaded: switching away and back resumes it.
 *
 * [snapshot] is the queue as it plays, under a name; null when there is none.
 */
class QueueShelf(
    private val scope: CoroutineScope,
    private val dir: AppFile,
    private val snapshot: (String) -> SavedQueues.SavedQueue?,
    private val play: (SavedQueues.SavedQueue) -> Unit,
) {
    private val _queues = MutableStateFlow<List<SavedQueues.SavedQueue>>(emptyList())
    val queues: StateFlow<List<SavedQueues.SavedQueue>> = _queues
    private val _active = MutableStateFlow<String?>(null)
    val active: StateFlow<String?> = _active
    private val turn = Mutex()

    fun refresh() {
        scope.launch { change { it } }
    }

    /** Blank is "Queue N". */
    fun save(name: String, defaultPrefix: String) {
        scope.launch {
            change { kept ->
                val chosen = name.trim().ifEmpty { SavedQueues.defaultName(kept, defaultPrefix) }
                snapshot(chosen)?.let { _active.value = chosen; SavedQueues.upsert(kept, it) } ?: kept
            }
        }
    }

    fun switchTo(name: String) {
        scope.launch {
            val leaving = _active.value?.takeIf { !it.equals(name, ignoreCase = true) }?.let(snapshot)
            change { if (leaving == null) it else SavedQueues.upsert(it, leaving) }
            val target = _queues.value.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return@launch
            _active.value = target.name
            play(target)
        }
    }

    fun delete(name: String) {
        scope.launch {
            change { SavedQueues.remove(it, name) }
            if (_active.value.equals(name, ignoreCase = true)) _active.value = null
        }
    }

    /** Over what the file says, never over what is shown: on the desktop, saving before the list had been read lost the rest. */
    private suspend fun change(what: (List<SavedQueues.SavedQueue>) -> List<SavedQueues.SavedQueue>) = turn.withLock {
        val kept = withContext(Dispatchers.IO) { SavedQueues.load(dir) }
        val next = what(kept)
        if (next !== kept) withContext(Dispatchers.IO) { SavedQueues.store(dir, next) }
        _queues.value = next
    }
}
