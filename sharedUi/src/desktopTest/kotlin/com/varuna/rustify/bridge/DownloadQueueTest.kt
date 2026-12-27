package com.varuna.rustify.bridge

import com.varuna.rustify.ui.AppFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadQueueTest {
    private val file = File.createTempFile("rustify", "pending.json").apply { delete() }

    @AfterTest
    fun gone() { file.delete() }

    private fun order(id: String) = DownloadOrder(id, "Song $id", "A, B", "/music")
    private fun queue(run: suspend (DownloadOrder, (Int) -> Unit) -> Unit) = DownloadQueue(AppFile(file.path), { it.message.orEmpty() }, run)
    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun `a few at once however many are asked for`() = test {
        val now = AtomicInteger()
        val most = AtomicInteger()
        val q = queue { _, tell ->
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            tell(50); delay(20)
            now.decrementAndGet()
        }
        repeat(12) { q.add(order("$it")) }
        assertEquals(12, q.active.value)
        q.untilDone()
        assertEquals(2, most.get())
        assertTrue(q.tasks.value.all { it.status == DownloadStatus.COMPLETE && it.progress == 100 })
    }

    @Test
    fun `one that fails says why and the rest go on`() = test {
        val q = queue { order, _ -> if (order.id == "bad") throw IllegalStateException("no such song") }
        q.add(order("bad")); q.add(order("good"))
        q.untilDone()
        assertEquals(listOf("no such song", null), q.tasks.value.map { it.errorMessage })
        q.clearEnded()
        assertEquals(emptyList(), q.tasks.value)
    }

    @Test
    fun `a cancelled one is gone and may be asked for again`() = test {
        val started = CompletableDeferred<Unit>()
        var times = 0
        val q = queue { _, tell -> if (times++ == 0) { started.complete(Unit); delay(60_000) }; tell(10) }
        q.add(order("a"))
        started.await()
        q.cancel("a")
        assertEquals(emptyList(), q.tasks.value)
        q.add(order("a"))
        q.untilDone()
        assertEquals(DownloadStatus.COMPLETE, q.tasks.value.single().status)
    }

    @Test
    fun `what the app left half done is started again by the next one`() = test {
        val first = queue { _, _ -> delay(60_000) }
        listOf("a", "b", "c").forEach { first.add(order(it)) }
        while (!file.exists() || !file.readText().contains("Song c")) delay(5)

        val done = java.util.Collections.synchronizedList(mutableListOf<String>())
        val second = queue { order, _ -> done += order.song().artists.joinToString("+") { it.name } + order.id }
        assertTrue(second.resume())
        second.untilDone()
        assertEquals(listOf("A+Ba", "A+Bb", "A+Bc"), done.sorted())
        while (file.readText() != "[]") delay(5)
    }

    @Test
    fun `a progress said late does not undo the end`() = test {
        var late: (Int) -> Unit = {}
        val q = queue { _, tell -> late = tell }
        q.add(order("a"))
        q.active.first { it == 0 }
        late(40)
        assertEquals(DownloadStatus.COMPLETE, q.tasks.value.single().status)
    }

    @Test
    fun `a folder inside another is known on a phone too`() {
        assertTrue(DownloadFinish.isUnder("content://x/tree/primary%3AMusic%2FRustify", "content://x/tree/primary%3AMusic"))
        assertTrue(!DownloadFinish.isUnder("content://x/tree/primary%3AMusicals", "content://x/tree/primary%3AMusic"))
        assertTrue(DownloadFinish.isUnder("D:\\Music\\New", "D:/Music"))
    }
}
