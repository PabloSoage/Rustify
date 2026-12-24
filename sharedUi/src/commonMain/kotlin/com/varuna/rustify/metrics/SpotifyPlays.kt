package com.varuna.rustify.metrics

import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What the account plays in Spotify's own apps, into this history (docs `31` §13.4), off unless
 * switched on. Spotify only tells the last 50 plays, so it is asked while the app runs and, on
 * Android, also with it closed (`SpotifyPlaysJob`). The core keeps each play once
 * (`core_engine/src/metrics/recent.rs`), so asking too often costs a request and nothing else.
 */
object SpotifyPlays {
    private const val TAG = "SpotifyPlays"
    const val K_ENABLED = "spotify_recent_plays"
    private const val K_LAST = "spotify_recent_plays_last"

    /** Fifty songs of three minutes are two hours and a half. */
    const val EVERY_MS = 45L * 60_000

    private val one = Mutex()

    fun enabled(prefs: KeyValueStore): Boolean = prefs.getBoolean(K_ENABLED, false)

    /** When it last worked; 0 when it never has. */
    fun lastSync(prefs: KeyValueStore): Long = prefs.getLong(K_LAST, 0L)

    /** Asks now. Throws what the account answered, for the screen that asked. */
    suspend fun sync(prefs: KeyValueStore, repo: SpotifyRepository): PlayImportReport = one.withLock {
        val report = repo.importRecentPlays()
        prefs.putLong(K_LAST, currentTimeMillis())
        if (report.added > 0) Log.i(TAG, "${report.added} plays from Spotify")
        report
    }

    /** Asks if it is on and [every] has passed. True when it did and it worked. */
    suspend fun syncIfDue(prefs: KeyValueStore, repo: SpotifyRepository, every: Long = EVERY_MS): Boolean {
        if (!enabled(prefs) || currentTimeMillis() - lastSync(prefs) < every) return false
        return try {
            sync(prefs, repo)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Spotify's last plays could not be read; later again", e)
            false
        }
    }

    /** For as long as the app is open. */
    suspend fun keepSyncing(prefs: KeyValueStore, repo: SpotifyRepository) {
        while (true) {
            syncIfDue(prefs, repo)
            delay(EVERY_MS / 3)
        }
    }
}
