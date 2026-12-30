// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/FollowedSongs.kt
package com.varuna.rustify.ui

import androidx.compose.runtime.snapshotFlow
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.bridge.SmartPlaylists
import com.varuna.rustify.engine.PlayingList
import com.varuna.rustify.player.GivenMixes
import com.varuna.rustify.player.FarEars
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.RecentContexts
import com.varuna.rustify.player.Rules
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.SongWays
import com.varuna.rustify.player.WhySong
import com.varuna.rustify.player.AiArtists
import com.varuna.rustify.ui.screens.KidsMode
import com.varuna.rustify.ui.screens.MySongNotes
import com.varuna.rustify.ui.screens.RecordSides
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What is done with each song that plays for as long as the app lives, its window shown or not. */
internal object FollowedSongs {
    private var started = false

    suspend fun start(player: PlayerController, platform: AppPlatform, services: AppServices) {
        if (started) return
        started = true
        if (platform.kind != AppPlatform.Kind.WEB) SongInsights.ears = FarEars(SongInsights.ears, platform.prefs())
        services.audioSettings.findImpulse(platform.filesDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        ListWays.load(platform.prefs())
        ListWays.follow(player)
        // A list whose last song got to its last seconds was heard to the end.
        scope.launch {
            player.state.map { s ->
                val last = s.queue.isNotEmpty() && player.currentQueuePosition(s) == s.queue.lastIndex
                player.queueContext?.id?.takeIf { last && s.isPlaying && s.durationMs > 60_000 && s.positionMs > s.durationMs - 15_000 }
            }.distinctUntilChanged().collect { if (it != null) RecentContexts.finish(platform.prefs(), it) }
        }
        // Where each song came from, once it has really been listened to and not just passed by.
        com.varuna.rustify.bridge.RecentPlaces.load(platform.prefs())
        scope.launch {
            player.state.map { (it.currentTrack to player.queueContext).takeIf { _ -> it.isPlaying } }.distinctUntilChanged().collectLatest { playing ->
                val song = playing?.first ?: return@collectLatest
                kotlinx.coroutines.delay(5_000)
                com.varuna.rustify.bridge.RecentPlaces.of(song, playing.second)?.takeIf { !com.varuna.rustify.engine.PrivateSession.on.value }?.let { com.varuna.rustify.bridge.RecentPlaces.note(platform.prefs(), it) }
            }
        }
        // The playlists that make themselves, at their time or as soon as there is somebody to do it.
        scope.launch {
            while (true) {
                // A little at a time, so that what one likes can be asked for without having been heard.
                com.varuna.rustify.player.SaidList.describe(com.varuna.rustify.player.LibraryEar.likes(), most = 500)
                runCatching { SmartPlaylists.makeDue(platform.prefs()) { com.varuna.rustify.bridge.SpotifyRepository.instance?.likedIds().orEmpty() } }
                kotlinx.coroutines.delay(10 * 60_000L)
            }
        }
        // One list mixes its songs and the next one does not: how they are joined is settled again.
        scope.launch {
            combine(player.state.map { it.currentTrack?.id }.distinctUntilChanged(), snapshotFlow { ListWays.all }) { _, _ -> PlayingList.mixed() }
                .distinctUntilChanged().drop(1).collect { player.transitionsChanged(); services.audioSettings.joinChanged() }
        }
        SongWays(player, MySongNotes.of(platform), services.audioSettings, platform.prefs()).follow(scope)
        scope.launch { RecordSides.follow(player) }
        scope.launch { WhySong.load(platform) }
        GivenMixes.load(platform.filesDir)
        KidsMode.load(platform)
        scope.launch { AiArtists.load(platform) }
        if (platform.kind != AppPlatform.Kind.WEB) {
            Rules.ready(player, platform)
            // Set again: what waited for them may be gone, after the app was made to stop.
            if (services.hasRules()) scope.launch { runCatching { Rules.load(platform.prefs()).takeIf { it.isNotEmpty() }?.let { Rules.set(platform.prefs(), services, it) } } }
            HomeAssistant.follow(player, platform, services.driveAuth?.device?.name ?: "Rustify", scope)
        }
    }
}
