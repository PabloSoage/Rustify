package com.varuna.rustify.player

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.UserAlternatives
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException

/**
 * The videos kept by themselves before 6.1.1, which could be of any song at all, each looked at the
 * first time it plays (`youtube::server::check_match`).
 */
object OldMatches {
    /** Whether the video kept for [track] was of another song: it is forgotten, and the song has to be found again. */
    suspend fun wrong(platform: AppPlatform, track: FullTrack): Boolean {
        val id = (TrackRef.parse(track.id) as? TrackRef.Spotify)?.id ?: return false
        return try {
            NativeEngine.getAlternativeTrackNative(id).isNotBlank() &&
                !UserAlternatives.isUserSet(platform.filesDir, id) &&
                CoreRequests.matchCheck(track)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("OldMatches", "could not look at the match of $id", e)
            false
        }
    }
}
