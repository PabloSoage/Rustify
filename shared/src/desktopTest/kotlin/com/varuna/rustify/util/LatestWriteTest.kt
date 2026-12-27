package com.varuna.rustify.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LatestWriteTest {
    @Test
    fun `the last value is what stays however many changes there were`() = runBlocking {
        val value = AtomicInteger()
        val written = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val file = LatestWrite(CoroutineScope(SupervisorJob()), "test") {
            val now = value.get()
            delay((5 - now % 5).toLong()) // The earlier, the slower.
            written += now
        }
        (1..200).mapNotNull { value.set(it); if (it % 20 == 0) delay(3); file.save() }.joinAll()
        assertEquals(200, written.last())
        assertEquals(written.sorted(), written.toList())
        assertTrue(written.size < 200, "${written.size} writes")
    }

    @Test
    fun `a write that fails does not stop the next`() = runBlocking {
        var tries = 0
        val file = LatestWrite(CoroutineScope(SupervisorJob()), "test") { if (++tries == 1) error("disk full") }
        file.save()!!.join()
        file.save()!!.join()
        assertEquals(2, tries)
    }
}
