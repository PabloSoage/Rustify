package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack

/**
 * Keys for the rows of "Up next" that stay with the row when another one is removed.
 *
 * They used to be the track id plus which copy of it the row was (`X@1`, `X@2`). A song queued by
 * hand that is also further down the list is there twice, and removing the queued copy renamed the
 * other one `X@1`: Compose gave it the swiped row's state, already dismissed, and with a stale
 * position it removed the next row, and the next, until the list reached that song (docs `31` §13.1).
 *
 * Here a row keeps its key for as long as it is the same entry: the old and new lists are matched by
 * their common start and end and, in between, by a longest common subsequence, so a removal or an
 * insertion leaves every other row's key as it was. New entries get fresh keys from [fresh].
 */
object QueueRowKeys {
    private const val MAX_MIDDLE_CELLS = 4_000_000

    fun reassign(
        old: List<Pair<String, FullTrack>>,
        new: List<FullTrack>,
        fresh: () -> String,
    ): List<Pair<String, FullTrack>> {
        var start = 0
        while (start < old.size && start < new.size && same(old[start].second, new[start])) start++
        var endOld = old.size
        var endNew = new.size
        while (endOld > start && endNew > start && same(old[endOld - 1].second, new[endNew - 1])) {
            endOld--
            endNew--
        }
        val keys = arrayOfNulls<String>(new.size)
        for (i in 0 until start) keys[i] = old[i].first
        for (k in 0 until new.size - endNew) keys[endNew + k] = old[endOld + k].first

        val n = endOld - start
        val m = endNew - start
        if (n > 0 && m > 0 && n.toLong() * m <= MAX_MIDDLE_CELLS) {
            // lcs[i][j]: longest common run of old[start+i..] and new[start+j..].
            val lcs = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                lcs[i][j] = if (same(old[start + i].second, new[start + j])) lcs[i + 1][j + 1] + 1
                else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
            var i = 0
            var j = 0
            while (i < n && j < m) {
                when {
                    same(old[start + i].second, new[start + j]) -> { keys[start + j] = old[start + i].first; i++; j++ }
                    lcs[i + 1][j] >= lcs[i][j + 1] -> i++
                    else -> j++
                }
            }
        }
        return new.mapIndexed { idx, t -> (keys[idx] ?: fresh()) to t }
    }

    private fun same(a: FullTrack, b: FullTrack): Boolean = if (a.id != null) a.id == b.id else a == b
}
