package com.varuna.rustify.util

import com.varuna.rustify.bridge.DownloadStatus
import com.varuna.rustify.bridge.DownloadTask
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.platform.MemoryStore
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class RecentDownloadsTest {
    private fun task(id: String, status: DownloadStatus) = DownloadTask(id, id, "a", status, track = FullTrack(id = id, name = id))

    @Test
    fun eachSongIsKeptOnceAsItEndsAndTheNewestGoesFirst() = runBlocking {
        val prefs = MemoryStore()
        RecentDownloads.follow(
            flowOf(
                listOf(task("one", DownloadStatus.DOWNLOADING)),
                listOf(task("one", DownloadStatus.COMPLETE), task("two", DownloadStatus.DOWNLOADING)),
                listOf(task("one", DownloadStatus.COMPLETE), task("two", DownloadStatus.COMPLETE), task("bad", DownloadStatus.ERROR)),
                emptyList(),
                listOf(task("one", DownloadStatus.COMPLETE)),
            ),
            prefs,
        )
        assertEquals(listOf("one", "two"), RecentDownloads.list(prefs).map { it.id })
        RecentDownloads.clear(prefs)
        assertEquals(emptyList(), RecentDownloads.list(prefs))
    }
}
