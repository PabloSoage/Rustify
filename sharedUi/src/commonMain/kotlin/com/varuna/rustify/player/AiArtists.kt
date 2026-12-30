// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/AiArtists.kt
package com.varuna.rustify.player

import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Artists of Spotify whose music is said to be made by a machine: a list its community keeps, fetched once a week and only
 * for who asks for it. Nothing of it comes with Rustify. It can be wrong about somebody, so it is never on by itself.
 */
object AiArtists {
    /** Who keeps the list, to be named where it is offered. */
    const val HOME = "https://github.com/CennoxX/spotify-ai-blocker"
    private const val LIST = "https://raw.githubusercontent.com/CennoxX/spotify-ai-blocker/main/SpotifyAiArtists.csv"
    private const val KEY = "ai_artists"
    private const val KEY_AT = "ai_artists_at"
    private const val FILE = "ai_artists.txt"
    private const val WEEK_MS = 7 * 86_400_000L

    enum class Do { NOTHING, MARK, SKIP }

    private val _ids = MutableStateFlow<Set<String>>(emptySet())
    val ids: StateFlow<Set<String>> = _ids
    private val turn = Mutex()

    fun chosen(platform: AppPlatform): Do = Do.entries.firstOrNull { it.name == platform.prefs().getString(KEY) } ?: Do.NOTHING

    /** False when there is no list to go by. */
    suspend fun choose(platform: AppPlatform, what: Do): Boolean {
        platform.prefs().putString(KEY, what.name)
        return load(platform)
    }

    suspend fun load(platform: AppPlatform): Boolean = turn.withLock {
        val prefs = platform.prefs()
        val what = chosen(platform)
        val ids = if (what == Do.NOTHING) emptySet() else withContext(Dispatchers.IO) { read(platform) }
        _ids.value = ids
        Blocklist.setAi(prefs, if (what == Do.SKIP) ids else emptySet())
        what == Do.NOTHING || ids.isNotEmpty()
    }

    private suspend fun read(platform: AppPlatform): Set<String> {
        val prefs = platform.prefs()
        val file = platform.filesDir.child(FILE)
        val kept = file.readTextOrNull()?.lineSequence()?.filterTo(HashSet()) { it.length == ID }.orEmpty()
        val now = currentTimeMillis()
        if (kept.isNotEmpty() && now - prefs.getLong(KEY_AT, 0) in 0..WEEK_MS) return kept
        return try {
            val fresh = withTimeout(30_000) {
                httpClient().use { client -> client.get(LIST).let { if (it.status.isSuccess()) parse(it.bodyAsText()) else emptySet() } }
            }
            if (fresh.isEmpty()) return kept
            file.writeTextAtomically(fresh.joinToString("\n"))
            prefs.putLong(KEY_AT, now)
            fresh
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            kept
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AiArtists", "the list did not come", e)
            kept
        }
    }

    /** Lines of `name,id`; a name may have commas of its own. */
    internal fun parse(csv: String): Set<String> = csv.lineSequence().map { it.trim().substringAfterLast(',') }
        .filterTo(HashSet()) { id -> id.length == ID && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }

    private const val ID = 22
}
