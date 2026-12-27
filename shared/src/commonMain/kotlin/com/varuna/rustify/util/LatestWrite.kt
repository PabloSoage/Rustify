package com.varuna.rustify.util

import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * Keeps one file as what it is written from is **now**, off the main thread.
 *
 * Two launched writes have no order between them, so the older could land last and undo the newer; here they take turns, and
 * [write] reads what it writes when its turn comes. Many changes in a row are one or two writes, not one each.
 */
class LatestWrite(private val scope: CoroutineScope, private val name: String, private val write: suspend () -> Unit) {
    private val turn = Mutex()

    /** A write that has not started yet will see whatever changed before it does. */
    @Volatile
    private var waiting = false

    /** Asks for a write and returns at once. The change must be made already. */
    fun save(): Job? {
        if (waiting) return null
        waiting = true
        return scope.launch(Dispatchers.IO) {
            turn.withLock {
                waiting = false
                try {
                    write()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LatestWrite", "$name could not be written", e)
                }
            }
        }
    }
}
