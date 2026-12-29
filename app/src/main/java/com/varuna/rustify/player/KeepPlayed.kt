package com.varuna.rustify.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import com.varuna.rustify.audio.StreamRouting
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Makes a song kept ([StreamRouting]) of the one the player has just loaded: downloaded once, and on the disk once. Its
 * copy in the player's cache goes when the song is no longer the one that plays.
 */
class KeepPlayed(private val context: Context, private val cache: SimpleCache) {
    /** The songs that sound off the network, and the name of each in the player's cache. */
    private val loading = ConcurrentHashMap<String, String>()
    private val one = Mutex()

    fun expect(trackId: String, cacheKey: String) {
        loading[trackId] = cacheKey
    }

    /** Another recording is wanted for [trackId]: what loads now is not to be kept as it. */
    fun forget(trackId: String) {
        loading.remove(trackId)
    }

    /** Keeps those loaded whole. Reads and writes them: call it off the main thread. */
    suspend fun settle(playing: String?) = one.withLock {
        var kept = false
        for ((trackId, key) in loading) {
            val to = StreamRouting.placeOf(context, trackId)
            if (to != null && !to.isFile) kept = keep(key, to) || kept
            if (trackId == playing) continue
            loading.remove(trackId)
            if (to?.isFile == true) cache.removeResource(key)
        }
        if (kept) StreamRouting.applyMost(context)
    }

    /** What was kept twice until 6.2. */
    suspend fun dropDoubles() = one.withLock {
        for (key in cache.keys.toList()) if (key !in loading.values && StreamRouting.placeOf(context, key)?.isFile == true) cache.removeResource(key)
    }

    private fun keep(key: String, to: File): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        if (length !in SMALLEST..LARGEST || !cache.isCached(key, 0, length)) return false
        val part = File(to.path + ".part")
        val from = CacheDataSource.Factory().setCache(cache).createDataSource()
        return runCatching {
            to.parentFile?.mkdirs()
            try {
                from.open(DataSpec.Builder().setUri("cache://$key").setKey(key).setLength(length).build())
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = from.read(buffer, 0, buffer.size)
                        if (n == C.RESULT_END_OF_INPUT) break
                        out.write(buffer, 0, n)
                    }
                }
            } finally {
                from.close()
            }
            check(part.length() == length && part.renameTo(to)) { "it was not whole" }
        }.onFailure {
            part.delete()
            Log.w("KeepPlayed", "$key was not kept", it)
        }.isSuccess
    }

    private companion object {
        const val SMALLEST = 64L * 1024
        const val LARGEST = 200L * 1024 * 1024
    }
}

/** Reads what is on this device from where it is, without a second copy in [cached]'s cache. */
class OnceCached(private val cached: DataSource.Factory, private val plain: DataSource.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private var now: DataSource? = null

        override fun addTransferListener(listener: TransferListener) {
            listeners += listener
        }

        override fun open(spec: DataSpec): Long {
            val here = spec.uri.host == "127.0.0.1"
            return (if (here) plain else cached).createDataSource().also { source ->
                listeners.forEach(source::addTransferListener)
                now = source
            }.open(spec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(now).read(buffer, offset, length)
        override fun getUri() = now?.uri
        override fun getResponseHeaders() = now?.responseHeaders.orEmpty()
        override fun close() {
            now?.close()
            now = null
        }
    }
}
