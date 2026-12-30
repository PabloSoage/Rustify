// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/MixSets.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SmartDownloads
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * A set as something to hand over: its songs and how each goes into the next, never the sound. Whoever opens it hears
 * the same mixes, even where nobody has listened to those songs before.
 */
@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class MixSet(@EncodeDefault val rustifySet: Int = 1, val name: String = "", val songs: List<FullTrack> = emptyList(), val mixes: List<SongMix?> = emptyList()) {
    fun write(): String = RustifyJson.encodeToString(serializer(), this)

    companion object {
        /** Null for a file that is not one, or whose mixes make no sense. */
        fun read(text: String): MixSet? = runCatching { RustifyJson.decodeFromString(serializer(), text) }.getOrNull()
            ?.takeIf { "\"rustifySet\"" in text && it.songs.isNotEmpty() && it.songs.size <= 2_000 }
            ?.let { set -> set.copy(mixes = set.mixes.map { m -> m?.takeIf { it.outMs >= 0 && it.inMs >= 0 && it.lengthMs in 500..60_000 && it.rate in 0.5f..2f } }) }

        suspend fun of(name: String, songs: List<FullTrack>): MixSet =
            MixSet(name = name, songs = songs, mixes = songs.zipWithNext { a, b -> SongInsights.mix(a, b) })
    }
}

/** The mixes that came with a set and the ones made by hand: they win over those worked out here, and over how songs are joined. */
object GivenMixes {
    private const val FILE = "given_mixes.json"
    private const val MOST = 5_000
    private var known: Map<String, SongMix>? = null

    private fun key(from: FullTrack, to: FullTrack) = "${from.id}>${to.id}"

    fun load(dir: AppFile): Map<String, SongMix> = known ?: runCatching {
        dir.child(FILE).readTextOrNull()?.let { RustifyJson.decodeFromString<Map<String, SongMix>>(it) }
    }.getOrNull().orEmpty().also { known = it }

    fun of(from: FullTrack, to: FullTrack): SongMix? = known?.get(key(from, to))

    val any: Boolean get() = !known.isNullOrEmpty()

    /** With null, back to the one worked out here. */
    fun set(dir: AppFile, from: FullTrack, to: FullTrack, mix: SongMix?) {
        val rest = load(dir) - key(from, to)
        write(dir, if (mix == null) rest else rest + (key(from, to) to mix))
    }

    fun keep(dir: AppFile, set: MixSet) {
        val new = set.songs.zipWithNext().zip(set.mixes).mapNotNull { (pair, mix) -> mix?.let { key(pair.first, pair.second) to it } }
        write(dir, load(dir) + new)
    }

    private fun write(dir: AppFile, mixes: Map<String, SongMix>) {
        val all = mixes.entries.toList().takeLast(MOST).associate { it.key to it.value }
        known = all
        dir.child(FILE).writeTextAtomically(RustifyJson.encodeToString(all))
    }
}

/** What another program reads, `export::dj` in the core. */
enum class DjFormat(val wire: String, val title: String, val ending: String) {
    REKORDBOX("rekordbox", "rekordbox (XML)", "xml"),
    TRAKTOR("traktor", "Traktor (NML)", "nml"),
    M3U("m3u", "M3U8", "m3u8"),
    XSPF("xspf", "XSPF", "xspf"),
    JSON("json", "JSON", "json");

    /** Those programs play files: a song that is not on this device is only named. */
    suspend fun write(name: String, songs: List<FullTrack>, platform: AppPlatform): String =
        CoreRequests.djExport(wire, name, songs.map { it to pathOf(it, platform).orEmpty() })

    companion object {
        fun pathOf(track: FullTrack, platform: AppPlatform): String? =
            (TrackRef.localUriOf(track.id) ?: SmartDownloads.streamFor(platform, track)?.url)?.takeIf { it.startsWith("file:") }
    }
}
