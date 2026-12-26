// sharedUi/src/commonMain/kotlin/com/varuna/rustify/util/RecentDownloads.kt
package com.varuna.rustify.util

import com.varuna.rustify.bridge.DownloadStatus
import com.varuna.rustify.bridge.DownloadTask
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.platform.KeyValueStore
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer

/** The songs downloaded lately, newest first: the tasks themselves last only as long as the app is open. */
object RecentDownloads {
    private const val KEY = "recent_downloads"
    const val MAX = 60
    private val songs = ListSerializer(FullTrack.serializer())

    fun list(prefs: KeyValueStore): List<FullTrack> =
        prefs.getString(KEY)?.let { runCatching { RustifyJson.decodeFromString(songs, it) }.getOrNull() }.orEmpty()

    fun clear(prefs: KeyValueStore) = prefs.putString(KEY, "[]")

    /** Keeps each song as its download ends. */
    suspend fun follow(tasks: Flow<List<DownloadTask>>, prefs: KeyValueStore) {
        var ended = emptySet<String>()
        tasks.collect { list ->
            val now = list.filter { it.status == DownloadStatus.COMPLETE }
            val new = now.filter { it.id !in ended }.mapNotNull { it.track }
            ended = now.mapTo(HashSet()) { it.id }
            if (new.isNotEmpty()) prefs.putString(KEY, RustifyJson.encodeToString(songs, (new.asReversed() + list(prefs)).distinctBy { it.id }.take(MAX)))
        }
    }
}
