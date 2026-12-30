// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/FollowedSongs.kt
package com.varuna.rustify.ui

import com.varuna.rustify.player.GivenMixes
import com.varuna.rustify.player.FarEars
import com.varuna.rustify.player.PlayerController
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
