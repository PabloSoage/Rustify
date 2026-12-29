package com.varuna.rustify.metrics

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What an account plays in its service's own apps, into this history, off unless switched on. It is
 * asked every [everyMs] while the app runs. The core keeps each play once, so asking too often costs a
 * request and nothing else.
 */
abstract class AccountPlays<S>(private val service: String, private val key: String, private val everyMs: Long) {
    private val one = Mutex()

    protected abstract suspend fun ask(source: S): PlayImportReport

    fun enabled(prefs: KeyValueStore): Boolean = prefs.getBoolean(key, false)

    fun enable(prefs: KeyValueStore, on: Boolean) = prefs.putBoolean(key, on)

    /** When it last worked; 0 when it never has. */
    fun lastSync(prefs: KeyValueStore): Long = prefs.getLong("${key}_last", 0L)

    /** Asks now. Throws what the account answered, for the screen that asked. */
    suspend fun sync(prefs: KeyValueStore, source: S): PlayImportReport = one.withLock {
        val report = ask(source)
        prefs.putLong("${key}_last", currentTimeMillis())
        if (report.added > 0) Log.i("AccountPlays", "${report.added} plays from $service")
        report
    }

    /** Asks if it is on and [every] has passed. True when it did and it worked. */
    suspend fun syncIfDue(prefs: KeyValueStore, source: S, every: Long = everyMs): Boolean {
        if (!enabled(prefs) || currentTimeMillis() - lastSync(prefs) < every) return false
        return try {
            sync(prefs, source)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AccountPlays", "$service's last plays could not be read; later again", e)
            false
        }
    }

    /** For as long as the app is open. */
    suspend fun keepSyncing(prefs: KeyValueStore, source: S) {
        while (true) {
            syncIfDue(prefs, source)
            delay(everyMs / 3)
        }
    }
}

/**
 * Spotify only tells the last 50 plays (docs `31` §13.4), fifty songs of three minutes being two hours
 * and a half: on Android it is asked also with the app closed (`SpotifyPlaysJob`).
 */
object SpotifyPlays : AccountPlays<SpotifyRepository>("Spotify", "spotify_recent_plays", 45L * 60_000) {
    override suspend fun ask(source: SpotifyRepository) = source.importRecentPlays()
}

/** YouTube Music tells the days of today and yesterday, so a few times a day is enough. */
object YtmPlays : AccountPlays<Unit>("YouTube Music", "ytm_account_plays", 3L * 3_600_000) {
    override suspend fun ask(source: Unit) = CoreRequests.ytmSyncHistory(deviceZoneOffsetsJson())
}
