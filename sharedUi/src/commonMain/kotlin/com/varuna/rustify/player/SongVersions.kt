// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/SongVersions.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Other recordings of a song, told apart by what their titles say. */
object SongVersions {
    enum class Kind { OTHERS, LIVE, UNPLUGGED, REMIX, INSTRUMENTAL, EXTENDED }

    private val INSTRUMENTAL = Regex("\\b(instrumental|karaoke|backing track)\\b", RegexOption.IGNORE_CASE)
    private val REMIX = Regex("\\b(remix|rmx|mix|edit|rework|bootleg|sped up|slowed|nightcore)\\b", RegexOption.IGNORE_CASE)
    private val EXTENDED = Regex("\\b(extended|club mix|12\\s*(\"|''|”|inch)|long version|versi[oó]n extendida|version longue)", RegexOption.IGNORE_CASE)
    private val UNPLUGGED = Regex("\\b(acoustic|unplugged|stripped|piano version|orchestral|ac[uú]stic[ao]|acoustique|akustik)\\b", RegexOption.IGNORE_CASE)
    private val LIVE = Regex("\\b(live|en vivo|en directo|ao vivo|dal vivo|en concert|unplugged session)\\b", RegexOption.IGNORE_CASE)
    private val AFTER = Regex("\\s*[(\\[].*$|\\s+[-–—]\\s+.*$")
    /** The same recording put out again is no other version. */
    private val SAME = Regex("\\b(remaster(ed)?|radio edit|single version|album version|mono|stereo|deluxe|bonus)\\b", RegexOption.IGNORE_CASE)

    /** The song's name with nothing of which recording it is. */
    fun plain(name: String): String = name.replace(AFTER, "").trim().ifEmpty { name }

    private fun letters(name: String) = name.lowercase().filter(Char::isLetterOrDigit).ifEmpty { name }

    /** Null for the song itself. */
    fun kindOf(of: FullTrack, other: FullTrack): Kind? {
        val said = other.name.drop(plain(other.name).length)
        val artists = of.artists.mapTo(HashSet()) { it.name.lowercase() }
        return when {
            INSTRUMENTAL.containsMatchIn(said) -> Kind.INSTRUMENTAL
            UNPLUGGED.containsMatchIn(said) -> Kind.UNPLUGGED
            LIVE.containsMatchIn(said) -> Kind.LIVE
            EXTENDED.containsMatchIn(said) -> Kind.EXTENDED
            !SAME.containsMatchIn(said) && REMIX.containsMatchIn(said) -> Kind.REMIX
            other.artists.none { it.name.lowercase() in artists } -> Kind.OTHERS
            else -> null
        }
    }

    suspend fun find(track: FullTrack, search: suspend (String) -> List<FullTrack>): List<Pair<Kind, FullTrack>> {
        val name = plain(track.name)
        val artist = track.artists.firstOrNull()?.name.orEmpty()
        val wanted = letters(name)
        val found = coroutineScope { listOf("$name $artist", "track:\"$name\"", "$name cover", "$name $artist extended").map { async { search(it) } }.awaitAll() }
        return found.flatten()
            .filter { it.id != null && it.id != track.id && (it.isrc.isEmpty() || it.isrc != track.isrc) && letters(plain(it.name)) == wanted }
            .distinctBy { it.isrc.ifEmpty { it.id.orEmpty() } }
            .mapNotNull { other -> kindOf(track, other)?.let { it to other } }
            .distinctBy { (kind, t) -> "$kind ${t.name.lowercase()} ${t.artists.firstOrNull()?.name}" }
            .sortedBy { it.first }
    }
}
