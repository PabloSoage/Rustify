// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/Plugins.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.audio.AudioSourceCapabilities
import com.varuna.rustify.audio.AudioHttp
import com.varuna.rustify.audio.AudioSourceProvider
import com.varuna.rustify.audio.CacheHint
import com.varuna.rustify.audio.StreamInfo
import com.varuna.rustify.audio.songQuery
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.byteSize
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** What a plugin says of itself (`core_engine/src/plugin`), read before anything of it runs. */
@Serializable
data class PluginManifest(
    val id: String,
    val version: String,
    val name: String,
    val description: String? = null,
    val kinds: List<String> = emptyList(),
    /** The only ones it can speak to. */
    val hosts: List<String> = emptyList(),
)

@Serializable
data class Plugin(val manifest: PluginManifest, val sha256: String, val from: String? = null, val enabled: Boolean = true) {
    fun does(kind: String) = enabled && kind in manifest.kinds
}

@Serializable
data class PluginFact(val name: String, val value: String, val url: String? = null)

@Serializable
private class PluginWords(val lrc: String? = null, val text: String? = null)

/** The plugins installed: code by somebody else that the core runs shut in (docs serie-6.x/03, F). */
object Plugins {
    const val STREAM = "stream"
    const val LYRICS = "lyrics"
    const val FACTS = "facts"
    const val VISUAL = "visual"

    private val _all = MutableStateFlow<List<Plugin>>(emptyList())
    val all: StateFlow<List<Plugin>> = _all
    private val first = Mutex()
    private var known = false

    /** Reads them the first time. The core's storage is not open yet when the app starts to draw. */
    suspend fun ready() = first.withLock { if (!known) refresh() }

    /** Fails while the core's storage does not answer. */
    suspend fun read() {
        _all.value = CoreRequests.plugins()
        known = true
    }

    suspend fun refresh() {
        try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Plugins", "could not read them", e)
        }
    }

    fun providerId(id: String) = "plugin:$id"
    fun of(providerId: String): Plugin? = if (!isOne(providerId)) null else _all.value.firstOrNull { providerId(it.manifest.id) == providerId }
    fun isOne(providerId: String) = providerId.startsWith("plugin:")
    fun lyrics(): List<LyricsProvider> = _all.value.filter { it.does(LYRICS) }.map(::PluginLyrics)
    fun sources(): List<AudioSourceProvider> = _all.value.filter { it.does(STREAM) }.map(::PluginAudioSource)

    /** What the plugins know of [track], each with its name. */
    suspend fun facts(track: FullTrack): List<Pair<String, List<PluginFact>>> {
        ready()
        val song = songQuery(track) ?: return emptyList()
        return _all.value.filter { it.does(FACTS) }.mapNotNull { plugin ->
            val facts = answer(plugin) { CoreRequests.pluginAsk<List<PluginFact>>(plugin.manifest.id, FACTS, song) }
            if (facts.isNullOrEmpty()) null else plugin.manifest.name to facts
        }
    }

    private suspend fun <T> answer(plugin: Plugin, ask: suspend () -> T?): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Somebody else's code: it fails, and the app goes on as if it were not there.
        Log.w("Plugins", "${plugin.manifest.id} failed", e)
        null
    }

    private class PluginLyrics(private val plugin: Plugin) : LyricsProvider {
        override val id = providerId(plugin.manifest.id)
        override suspend fun fetch(artist: String, title: String, durationSec: Int): LyricsResult? = fetchFor("", artist, title, durationSec)
        override suspend fun fetchFor(trackId: String, artist: String, title: String, durationSec: Int): LyricsResult? {
            val song = songQuery(FullTrack(id = trackId, name = title, artists = listOf(SimpleArtist(name = artist)), durationMs = durationSec * 1000)) ?: return null
            val words = answer(plugin) { CoreRequests.pluginAsk<PluginWords>(plugin.manifest.id, LYRICS, song) } ?: return null
            return LyricsResult(words.lrc?.let(::parseLrcText).orEmpty(), words.text)
        }
    }

    private class PluginAudioSource(private val plugin: Plugin) : AudioSourceProvider {
        override val capabilities = AudioSourceCapabilities(providerId(plugin.manifest.id), canStream = true, canDownload = true, requiresToken = false, maxQualityKbps = null)
        override suspend fun isAvailableFor(track: FullTrack): Boolean = songQuery(track) != null

        override suspend fun resolveStreamUrl(track: FullTrack, hint: String?): Result<StreamInfo> = try {
            val song = songQuery(track) ?: error("it is not asked about ${track.id}")
            val found = CoreRequests.pluginAsk<JsonObject>(plugin.manifest.id, STREAM, song) ?: error("${plugin.manifest.id} does not have this track")
            val url = found.optString("url")
            Result.success(StreamInfo(url, expiresAtMs = found.optLong("expiresAtMs", 0L).takeIf { it > 0L }, mimeType = found.optString("mime").takeIf { it.isNotBlank() }, cache = CacheHint(upstreamUrl = url)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

        override suspend fun downloadTo(track: FullTrack, dst: AppFile, onProgress: (Int) -> Unit): Result<AppFile> = runCatching {
            val found = resolveStreamUrl(track, null).getOrThrow()
            if (dst.fileExists()) dst.deleteFile()
            AudioHttp.download(found.uri, dst, onProgress)
            require(dst.fileExists() && dst.byteSize() > 0) { "nothing came" }
            dst
        }
    }
}
