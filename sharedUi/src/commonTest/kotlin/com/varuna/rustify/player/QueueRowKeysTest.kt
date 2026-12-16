package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import kotlin.test.Test
import kotlin.test.assertEquals

class QueueRowKeysTest {
    private fun t(id: String) = FullTrack(id = id, name = id)

    private fun keyed(vararg ids: String): List<Pair<String, FullTrack>> = ids.mapIndexed { i, id -> "k$i" to t(id) }

    private fun counter(): () -> String {
        var n = 100
        return { "k${n++}" }
    }

    @Test
    fun removingTheQueuedCopyKeepsTheListCopysKey() {
        // [X (queued), A, B, C, X (from the list), D]: the queued X goes.
        val old = keyed("X", "A", "B", "C", "X", "D")
        val new = listOf(t("A"), t("B"), t("C"), t("X"), t("D"))
        val out = QueueRowKeys.reassign(old, new, counter())
        assertEquals(listOf("k1", "k2", "k3", "k4", "k5"), out.map { it.first })
    }

    @Test
    fun removingTheListCopyKeepsTheQueuedCopysKey() {
        val old = keyed("X", "A", "B", "C", "X", "D")
        val new = listOf(t("X"), t("A"), t("B"), t("C"), t("D"))
        assertEquals(listOf("k0", "k1", "k2", "k3", "k5"), QueueRowKeys.reassign(old, new, counter()).map { it.first })
    }

    @Test
    fun anInsertedRowGetsAFreshKeyAndTheOthersKeepTheirs() {
        val old = keyed("A", "B", "C")
        val new = listOf(t("A"), t("X"), t("B"), t("C"))
        assertEquals(listOf("k0", "k100", "k1", "k2"), QueueRowKeys.reassign(old, new, counter()).map { it.first })
    }

    @Test
    fun keysStayUniqueWhenASongRepeats() {
        val out = QueueRowKeys.reassign(emptyList(), listOf(t("X"), t("X"), t("X")), counter())
        assertEquals(3, out.map { it.first }.toSet().size)
    }
}
