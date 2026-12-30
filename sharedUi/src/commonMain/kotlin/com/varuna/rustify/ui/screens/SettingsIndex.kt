// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsIndex.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.AppPlatform.Kind
import com.varuna.rustify.ui.SettingsSlot
import com.varuna.rustify.ui.resources.*
import org.jetbrains.compose.resources.StringResource

/** A setting the search finds: the name its section or row carries, its category, and where there is one. */
internal class Indexed(val name: StringResource, val slot: SettingsSlot, val kinds: Set<Kind>)

private val ALL = Kind.entries.toSet()
private val HERE = ALL - Kind.WEB
private val ANDROID = setOf(Kind.ANDROID)
private val DISK = setOf(Kind.ANDROID, Kind.DESKTOP)

internal val SETTINGS_INDEX = listOf(
    Indexed(Res.string.settings_language, SettingsSlot.LOOK, ALL),
    Indexed(Res.string.appearance, SettingsSlot.LOOK, ALL),
    Indexed(Res.string.look_theme, SettingsSlot.LOOK, ALL),
    Indexed(Res.string.look_size, SettingsSlot.LOOK, setOf(Kind.DESKTOP)),
    Indexed(Res.string.floating_player, SettingsSlot.LOOK, setOf(Kind.DESKTOP)),
    Indexed(Res.string.without_card, SettingsSlot.LOOK, setOf(Kind.DESKTOP)),
    Indexed(Res.string.lights, SettingsSlot.LOOK, HERE),
    Indexed(Res.string.settings_autoplay_radio, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.song_join, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.song_insights, SettingsSlot.PLAYBACK, HERE),
    Indexed(Res.string.karaoke, SettingsSlot.DOWNLOADS, ALL),
    Indexed(Res.string.settings_pause_fade, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.settings_skip_silence, SettingsSlot.PLAYBACK, HERE),
    Indexed(Res.string.settings_music_only, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.settings_previous_always, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.settings_shuffle_albums, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.shuffle_fair, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.beat_pulse, SettingsSlot.PLAYBACK, setOf(Kind.ANDROID, Kind.IOS)),
    Indexed(Res.string.obs_files, SettingsSlot.ACCOUNTS, setOf(Kind.DESKTOP)),
    Indexed(Res.string.settings_blocklist, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.no_explicit, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.ai_music, SettingsSlot.PLAYBACK, ALL),
    Indexed(Res.string.alarm, SettingsSlot.PLAYBACK, ANDROID),
    Indexed(Res.string.settings_normalize_volume, SettingsSlot.SOUND, HERE),
    Indexed(Res.string.settings_replaygain, SettingsSlot.SOUND, HERE),
    Indexed(Res.string.settings_equalizer, SettingsSlot.SOUND, ALL),
    Indexed(Res.string.settings_autoeq, SettingsSlot.SOUND, ALL),
    Indexed(Res.string.impulse, SettingsSlot.SOUND, ALL),
    Indexed(Res.string.settings_stereo, SettingsSlot.SOUND, ALL),
    Indexed(Res.string.settings_audio_backends, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.settings_addons, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.plugins, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.settings_local_music, SettingsSlot.SOURCES, HERE),
    Indexed(Res.string.dav_title, SettingsSlot.SOURCES, HERE),
    Indexed(Res.string.settings_lyrics_providers, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.inv_title, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.backend_deezer, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.settings_subsonic, SettingsSlot.SOURCES, ALL),
    Indexed(Res.string.settings_download_dir, SettingsSlot.DOWNLOADS, HERE),
    Indexed(Res.string.settings_custom_download, SettingsSlot.DOWNLOADS, DISK),
    Indexed(Res.string.smart_downloads, SettingsSlot.DOWNLOADS, HERE),
    Indexed(Res.string.settings_cache_storage, SettingsSlot.DOWNLOADS, ALL),
    Indexed(Res.string.settings_session, SettingsSlot.ACCOUNTS, ALL),
    Indexed(Res.string.ytm_account, SettingsSlot.ACCOUNTS, HERE),
    Indexed(Res.string.look_style, SettingsSlot.LOOK, ALL),
    Indexed(Res.string.connect_title, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.my_devices, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.friends, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.jam_title, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.settings_casting, SettingsSlot.DEVICES, DISK),
    Indexed(Res.string.server_link_title, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.my_server_invite, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.my_server_players, SettingsSlot.DEVICES, ALL),
    Indexed(Res.string.home_title, SettingsSlot.DEVICES, HERE),
    Indexed(Res.string.orders_apps, SettingsSlot.DEVICES, ANDROID),
    Indexed(Res.string.settings_drive_title, SettingsSlot.BACKUP, ALL),
    Indexed(Res.string.settings_data_export, SettingsSlot.BACKUP, ALL),
    Indexed(Res.string.settings_local_data, SettingsSlot.BACKUP, ALL),
    Indexed(Res.string.settings_advanced_data, SettingsSlot.BACKUP, ALL),
    Indexed(Res.string.proxy_title, SettingsSlot.ADVANCED, ALL),
    Indexed(Res.string.settings_diagnostics, SettingsSlot.ADVANCED, ALL),
    Indexed(Res.string.settings_rustify_link, SettingsSlot.ADVANCED, ALL),
    Indexed(Res.string.settings_share_as_rustify, SettingsSlot.ADVANCED, ALL),
)
