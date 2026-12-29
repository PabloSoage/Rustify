// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/AppShell.kt
package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import com.varuna.rustify.Screen
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.player.PlayerController

/**
 * What the app's root ([RustifyApp]) takes from the platform: signing in, the start-up chores only
 * one platform has, and — until they move to :sharedUi (docs serie-4.x/27) — the screens still
 * written against Android. A screen leaves [PlatformScreen] the day it moves.
 */
interface AppShell {
    /** The sign-in screen; [onLogin] gets what the login produced (the `sp_dc` cookie). */
    @Composable
    fun SignIn(onLogin: (String) -> Unit, onCancel: () -> Unit)

    /**
     * Google's own sign-in page for the YouTube Music account, answering the cookies it leaves for
     * music.youtube.com; null where the platform has no page to show, and then they are pasted.
     */
    val ytmSignIn: (@Composable (onCookie: (String) -> Unit, onCancel: () -> Unit) -> Unit)? get() = null

    /**
     * Silently renews YouTube Music cookies using the platform's persistent login WebView profile
     * (handles Google DBSC / short-lived `*PSIDTS` rotation without prompting the user again).
     */
    suspend fun refreshYtmCookie(): String? = null

    /** Clears any persistent YouTube Music WebView profile on explicit disconnect. */
    fun clearYtmLoginProfile() = Unit

    /** A sign-in that failed: Android clears the WebView's cookies so the next one starts clean. */
    fun onLoginFailed()

    /**
     * The user signed out. Android forgets the WebView's cookies too: with `sp_dc` still there, the next
     * «Conectar Spotify» signed the same account back in by itself (measured on the tablet, 2026-12-16).
     */
    fun onSignedOut() = Unit

    /**
     * The platform's own start-up, run once inside the root: Android checks for an update (and
     * shows its dialog over everything but the sign-in), syncs with Drive and restores the web
     * player mode.
     */
    @Composable
    fun StartupEffects(host: ShellHost)

    /** Landscape on the phone is full screen; nothing to do in a desktop window. */
    @Composable
    fun SystemBars(landscape: Boolean)

    /** Follows a Maps short link to the place it names (network; Travel is Android's for now). */
    suspend fun resolveMapsLink(url: String): Screen.TravelWithDestination?

    /** A screen [RustifyApp] does not draw itself yet (see the list in [Screen]'s users). */
    @Composable
    fun PlatformScreen(screen: Screen, host: ShellHost)

    /**
     * The Settings sections only this platform has, drawn at [slot] of their category, so the shared
     * screen keeps the phone's order (docs serie-4.x/27, phase E).
     */
    @Composable
    fun SettingsSections(slot: SettingsSlot, host: ShellHost)

    /**
     * The page the Settings easter egg ends on: Android shows it over the app, in a full-screen
     * WebView with a close button; the desktop opens it in the browser and closes at once.
     */
    @Composable
    fun EasterEggPage(url: String, onClose: () -> Unit)

    /** The names of the settings only this platform draws, for the search over them all. */
    @Composable
    fun settingsIndex(): List<Pair<String, SettingsSlot>> = emptyList()

    /** The Settings menu's top-bar actions (Android: check for an update). */
    @Composable
    fun SettingsActions(host: ShellHost)

    /**
     * Puts the interface (and what the core answers in, Spotify's titles) in [code]'s language, or
     * the system's for `"system"`. Settings has already stored the choice.
     */
    fun applyLanguage(code: String)
}

/** The categories of Settings, at each of which the platform draws what only it has ([AppShell.SettingsSections]). */
enum class SettingsSlot {
    LOOK, PLAYBACK, SOUND, DJ, SOURCES, DOWNLOADS, ACCOUNTS, DEVICES, BACKUP, ADVANCED,

    /** Not a category: the end of [DOWNLOADS], what the app takes up. */
    STORAGE,
}

/**
 * What a platform screen can reach in the root: the repositories, the player and the navigation.
 *
 * The root keeps one for its whole life, and a screen's content captures it once (the root wraps each
 * screen in `remember(screen) { movableContentOf { … } }`), so what changes is read through a function
 * every time: a plain `Boolean` here stayed what it was when the screen opened, and Settings' menu
 * never opened a category.
 */
class ShellHost(
    val spotifyRepo: SpotifyRepository,
    val ytmRepo: YtMusicRepository,
    val player: PlayerController,
    val navigate: (Screen) -> Unit,
    val back: () -> Unit,
    private val isSignedInNow: () -> Boolean,
    val signIn: () -> Unit,
    private val isSigningInNow: () -> Boolean,
    /** The account was signed out from Settings: Home forgets its sections. */
    val signedOut: () -> Unit,
    private val settingsCategoryNow: () -> String?,
    val onSettingsCategory: (String?) -> Unit,
    /** The app's language changed in Settings: the root re-reads what Spotify answered in the old one. */
    val onLanguageChanged: (String) -> Unit,
) {
    val isSignedIn: Boolean get() = isSignedInNow()

    /** The sign-in screen is up, in place of the app: nothing of the platform's goes over it. */
    val isSigningIn: Boolean get() = isSigningInNow()

    /** Settings' open category, kept by the root so a sub-screen and back returns to it. */
    val settingsCategory: String? get() = settingsCategoryNow()
}
