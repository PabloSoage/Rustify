package com.varuna.rustify.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** So long working and so long resting, over and over: what sounds is quiet in the rests, and that is the bell. Main thread only. */
internal object WorkTimer {
    data class Plan(val workMs: Long, val restMs: Long) {
        /** Whether one works [elapsedMs] after starting, and how long is left of that. */
        fun at(elapsedMs: Long): Moment {
            val into = elapsedMs.coerceAtLeast(0) % (workMs + restMs)
            return if (into < workMs) Moment(true, workMs - into) else Moment(false, workMs + restMs - into)
        }
    }

    data class Moment(val working: Boolean, val leftMs: Long)

    val PLANS = listOf(25 to 5, 50 to 10, 90 to 20).map { (work, rest) -> Plan(work * 60_000L, rest * 60_000L) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    var plan by mutableStateOf<Plan?>(null)
        private set
    var now by mutableStateOf<Moment?>(null)
        private set

    /** [onChange] is told when work gives way to rest and back; not when it starts or is stopped. */
    fun start(plan: Plan, onChange: (working: Boolean) -> Unit) {
        stop()
        this.plan = plan
        val from = currentTimeMillis()
        now = plan.at(0)
        job = scope.launch {
            while (true) {
                // By the clock: a phone that slept wakes up in the right place.
                delay(1_000)
                val next = plan.at(currentTimeMillis() - from)
                val changed = next.working != now?.working
                now = next
                if (changed) onChange(next.working)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        plan = null
        now = null
    }
}
