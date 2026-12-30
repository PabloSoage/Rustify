// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsRoot.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.resources.settings_between_songs
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.StringResource
import com.varuna.rustify.util.LocalSearch
import com.varuna.rustify.ui.AppPlatform.Kind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Build
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import com.varuna.rustify.ui.resources.settings_cat_advanced
import com.varuna.rustify.ui.resources.settings_sound
import com.varuna.rustify.ui.resources.settings_search_none
import com.varuna.rustify.ui.resources.settings_search
import com.varuna.rustify.ui.resources.support_rustify
import com.varuna.rustify.ui.resources.settings_advanced_sum
import com.varuna.rustify.ui.resources.settings_backup_sum
import com.varuna.rustify.ui.resources.settings_backup
import com.varuna.rustify.ui.resources.settings_devices_sum
import com.varuna.rustify.ui.resources.settings_devices
import com.varuna.rustify.ui.resources.settings_accounts_sum
import com.varuna.rustify.ui.resources.settings_accounts
import com.varuna.rustify.ui.resources.settings_storage_sum
import com.varuna.rustify.ui.resources.settings_storage_cat
import com.varuna.rustify.ui.resources.settings_sources_sum
import com.varuna.rustify.ui.resources.settings_sources
import com.varuna.rustify.ui.resources.settings_dj_sum
import com.varuna.rustify.ui.resources.settings_dj
import com.varuna.rustify.ui.resources.settings_sound_sum
import com.varuna.rustify.ui.resources.settings_playback_sum
import com.varuna.rustify.ui.resources.settings_playback
import com.varuna.rustify.ui.resources.settings_look_sum
import com.varuna.rustify.ui.resources.settings_look
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.Screen
import com.varuna.rustify.ui.AppShell
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.PlatformBackHandler
import com.varuna.rustify.ui.SettingsSlot
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.appearance
import com.varuna.rustify.ui.resources.lights
import com.varuna.rustify.ui.resources.alarm
import com.varuna.rustify.ui.resources.discord_status
import com.varuna.rustify.ui.resources.discord_status_desc
import com.varuna.rustify.ui.resources.obs_files
import com.varuna.rustify.ui.resources.obs_files_desc
import com.varuna.rustify.ui.fullPath
import com.varuna.rustify.ui.resources.egg_found_msg
import com.varuna.rustify.ui.resources.egg_found_title
import com.varuna.rustify.ui.resources.egg_jojo_msg
import com.varuna.rustify.ui.resources.settings_back
import com.varuna.rustify.ui.resources.settings_lang_system
import com.varuna.rustify.ui.resources.settings_language
import com.varuna.rustify.ui.resources.settings_logout
import com.varuna.rustify.ui.resources.settings_rustify_link
import com.varuna.rustify.ui.resources.settings_session
import com.varuna.rustify.ui.resources.settings_share_as_rustify
import com.varuna.rustify.ui.resources.settings_share_as_rustify_desc
import com.varuna.rustify.ui.resources.settings_title
import com.varuna.rustify.ui.resources.settings_wrapper_blank
import com.varuna.rustify.ui.resources.settings_wrapper_custom
import com.varuna.rustify.ui.resources.settings_wrapper_host
import com.varuna.rustify.ui.resources.settings_wrapper_host_desc
import com.varuna.rustify.ui.resources.spotify_sign_in
import com.varuna.rustify.ui.resources.look_size
import com.varuna.rustify.util.AppLinksHosts
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A category of Settings: what its row says, and what draws it is [CategorySections]. */
private class Category(val slot: SettingsSlot, val name: StringResource, val about: StringResource, val icon: ImageVector)

/** The menu, in the groups it is shown in. */
private val MENU = listOf(
    listOf(
        Category(SettingsSlot.LOOK, Res.string.settings_look, Res.string.settings_look_sum, Icons.Default.Palette),
        Category(SettingsSlot.PLAYBACK, Res.string.settings_playback, Res.string.settings_playback_sum, Icons.Default.PlayCircle),
        Category(SettingsSlot.SOUND, Res.string.settings_sound, Res.string.settings_sound_sum, Icons.Default.GraphicEq),
        Category(SettingsSlot.DJ, Res.string.settings_dj, Res.string.settings_dj_sum, Icons.Default.Radio),
    ),
    listOf(
        Category(SettingsSlot.SOURCES, Res.string.settings_sources, Res.string.settings_sources_sum, Icons.Default.LibraryMusic),
        Category(SettingsSlot.DOWNLOADS, Res.string.settings_storage_cat, Res.string.settings_storage_sum, Icons.Default.FileDownload),
    ),
    listOf(
        Category(SettingsSlot.ACCOUNTS, Res.string.settings_accounts, Res.string.settings_accounts_sum, Icons.Default.Person),
        Category(SettingsSlot.DEVICES, Res.string.settings_devices, Res.string.settings_devices_sum, Icons.Default.Devices),
        Category(SettingsSlot.BACKUP, Res.string.settings_backup, Res.string.settings_backup_sum, Icons.Default.Cloud),
    ),
    listOf(Category(SettingsSlot.ADVANCED, Res.string.settings_cat_advanced, Res.string.settings_advanced_sum, Icons.Default.Build)),
)

/**
 * Settings: the menu of categories, a search over all of them, and each category's sections (docs
 * serie-4.x/27, phase E). What every platform has is drawn here; the rest, by the shell at its
 * [SettingsSlot].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(shell: AppShell, host: ShellHost) {
    // The open category is hoisted in the root, so it survives going to a sub-screen and back.
    val open = MENU.flatten().firstOrNull { it.slot.name == host.settingsCategory }
    var query by rememberSaveable { mutableStateOf("") }
    val menuScroll = rememberScrollState()
    fun show(category: Category?, setting: String? = null) { Overlays.setting = setting; host.onSettingsCategory(category?.slot?.name) }
    PlatformBackHandler(enabled = open != null) { show(null) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text(stringResource(open?.name ?: Res.string.settings_title), color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { if (open != null) show(null) else host.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                actions = { if (open == null) shell.SettingsActions(host) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground)
            )
        },
        containerColor = PageBackground
    ) { padding ->
        AnimatedContent(
            open, Modifier.fillMaxSize().padding(padding), contentKey = { it?.slot },
            transitionSpec = {
                val way = if (targetState != null) 1 else -1
                (slideInHorizontally(tween(220)) { way * it / 8 } + fadeIn(tween(220))) togetherWith
                    (slideOutHorizontally(tween(180)) { -way * it / 8 } + fadeOut(tween(120)))
            },
        ) { category ->
            // A window's width is no reason for a switch to be a metre from its name.
            Column(
                Modifier.fillMaxSize().verticalScroll(if (category == null) menuScroll else rememberScrollState())
                    .wrapContentWidth().widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp)
            ) {
                if (category == null) {
                    SettingsMenu(shell, query, { query = it }) { chosen, setting -> show(chosen, setting) }
                } else {
                    CompositionLocalProvider(LocalSettingsTarget provides Overlays.setting) { CategorySections(category.slot, shell, host) }
                }
                Spacer(Modifier.height(if (com.varuna.rustify.ui.isLandscape()) 24.dp else 110.dp))
            }
        }
    }
}

/** Every setting there is here, by the name it carries, and where it is. */
@Composable
internal fun settingNames(shell: AppShell): List<Pair<String, SettingsSlot>> {
    val kind = LocalAppPlatform.current.kind
    return SETTINGS_INDEX.filter { kind in it.kinds }.map { stringResource(it.name) to it.slot } + shell.settingsIndex() +
        MENU.flatten().map { stringResource(it.name) to it.slot }
}

@Composable
private fun ColumnScope.SettingsMenu(shell: AppShell, query: String, onQuery: (String) -> Unit, onOpen: (Category, String?) -> Unit) {
    OutlinedTextField(
        query, onQuery, Modifier.fillMaxWidth().padding(top = 4.dp), singleLine = true, shape = RoundedCornerShape(50),
        placeholder = { Text(stringResource(Res.string.settings_search), color = Color.Gray) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color.Gray) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Clear, contentDescription = null, tint = Color.Gray) }
        },
        colors = TextFieldDefaults.colors(
            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
            focusedContainerColor = tone(0x24), unfocusedContainerColor = tone(0x24),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = AccentColor,
        ),
    )
    if (query.isBlank()) {
        MENU.forEach { group ->
            SettingLinks { group.forEach { SettingLink(stringResource(it.name), it.icon, stringResource(it.about)) { onOpen(it, null) } } }
        }
        val platform = LocalAppPlatform.current
        SettingLinks {
            SettingLink("Ko-fi", KofiMark, stringResource(Res.string.support_rustify)) { platform.openUrl("https://ko-fi.com/pablosoage") }
            SettingLink("GitHub Sponsors", SponsorsMark, stringResource(Res.string.support_rustify)) { platform.openUrl("https://github.com/sponsors/PabloSoage") }
        }
        VersionLine(shell)
        return
    }
    val categories = MENU.flatten().associateBy { it.slot }
    val all = settingNames(shell)
    val found = remember(query, all) {
        LocalSearch.index("settings", all.withIndex().toList(), { "${it.index}" }) { listOf(it.value.first) }
        LocalSearch.filter("settings", all.withIndex().toList(), query) { "${it.index}" }.map { it.value }.distinct()
    }
    if (found.isEmpty()) {
        Text(stringResource(Res.string.settings_search_none), color = Color.Gray, modifier = Modifier.align(Alignment.CenterHorizontally).padding(32.dp))
    } else {
        SettingLinks {
            found.forEach { (name, slot) ->
                val category = categories.getValue(slot)
                SettingLink(name, category.icon, stringResource(category.name)) { onOpen(category, name) }
            }
        }
    }
}

@Composable
private fun CategorySections(slot: SettingsSlot, shell: AppShell, host: ShellHost) {
    val platform = LocalAppPlatform.current
    // A page keeps nothing of its own: files, accounts and lights belong to the server's machine.
    val here = platform.kind != Kind.WEB
    when (slot) {
        SettingsSlot.LOOK -> {
            SettingsCard { LanguageChoice(shell, host) }
            SettingsTitle(stringResource(Res.string.appearance))
            SettingsCard { AppearanceSettings() }
            if (platform.kind == Kind.DESKTOP) {
                SettingsTitle(stringResource(Res.string.look_size))
                SettingsCard { SizeSettings() }
            }
            if (here) {
                SettingsTitle(stringResource(Res.string.lights))
                SettingsCard { LightsSettings() }
            }
            shell.SettingsSections(slot, host)
        }
        SettingsSlot.PLAYBACK -> {
            shell.SettingsSections(slot, host)
            if (LocalAppServices.current.hasAlarm()) {
                SettingsTitle(stringResource(Res.string.alarm))
                SettingsCard { AlarmSettings() }
            }
        }
        SettingsSlot.SOUND -> shell.SettingsSections(slot, host)
        SettingsSlot.DJ -> DjSettingsSection()
        SettingsSlot.SOURCES -> {
            shell.SettingsSections(slot, host)
            LyricsProvidersSection()
        }
        SettingsSlot.DOWNLOADS -> {
            shell.SettingsSections(slot, host)
            // A browser keeps nothing: the server has its own cache.
            if (here) SmartDownloadsSection()
            KaraokeSection()
            CacheStorageSection()
            shell.SettingsSections(SettingsSlot.STORAGE, host)
        }
        SettingsSlot.ACCOUNTS -> {
            SessionSection(host)
            // Not on the web: the server's settings are a file, and this is a whole Google account.
            if (here) YtmAccountSection(shell, host.ytmRepo)
            ListenBrainzSection()
            LastFmSection()
            if (com.varuna.rustify.ui.DiscordStatus.offered(platform)) {
                val shown by com.varuna.rustify.ui.DiscordStatus.on.collectAsState()
                SettingsTitle("Discord")
                SettingsCard {
                    SettingSwitchRow(stringResource(Res.string.discord_status), stringResource(Res.string.discord_status_desc), shown) {
                        com.varuna.rustify.ui.DiscordStatus.choose(platform.prefs(), it)
                    }
                }
            }
            if (com.varuna.rustify.ui.NowPlayingFiles.offered(platform)) {
                val written by com.varuna.rustify.ui.NowPlayingFiles.on.collectAsState()
                SettingsTitle("OBS")
                SettingsCard {
                    SettingSwitchRow(stringResource(Res.string.obs_files), stringResource(Res.string.obs_files_desc), written) {
                        com.varuna.rustify.ui.NowPlayingFiles.choose(platform.prefs(), it)
                    }
                    if (written) {
                        val folder = com.varuna.rustify.ui.NowPlayingFiles.folder(platform).fullPath
                        TextButton({ platform.copyToClipboard("Rustify", folder) }) { Text(folder, color = AccentColor, fontSize = 12.sp) }
                    }
                }
            }
        }
        SettingsSlot.DEVICES -> {
            MyDevicesSection()
            FriendsSection()
            JamSettings()
            shell.SettingsSections(slot, host)
            MyServerSection(host.spotifyRepo, host.ytmRepo)
            if (here) HomeAssistantSection()
        }
        SettingsSlot.BACKUP -> {
            DriveSyncSection(host.spotifyRepo, host.ytmRepo)
            LocalDataSection()
            DataExportSection()
            AdvancedDataSection(onNavigateMatchEditor = { host.navigate(Screen.MatchEditor) })
        }
        SettingsSlot.ADVANCED -> {
            AdvancedLinks(
                onMetrics = { host.navigate(Screen.Metrics) },
                onMinigames = { host.navigate(Screen.Minigames) },
                onMatchEditor = { host.navigate(Screen.MatchEditor) },
                onNanoChat = { host.navigate(Screen.NanoChat) },
                onAudioLab = { host.navigate(Screen.AudioLab) },
                onTools = { host.navigate(Screen.Tools()) },
            )
            NetworkProxySection()
            shell.SettingsSections(slot, host)
            RustifyLinkSection()
        }
        SettingsSlot.STORAGE -> Unit
    }
}

/** How one song gives way to the next. */
@Composable
fun BetweenSongs(skipSilence: Boolean = true) {
    SettingsTitle(stringResource(Res.string.settings_between_songs))
    SongJoinSection()
    PauseFadeSection()
    if (skipSilence) {
        SkipSilenceSection()
        SongInsightsSection()
    }
    MusicOnlySection()
    PreviousButtonSection()
    ShuffleSection()
}

/** What plays once the queue is over, and what never does. */
@Composable
fun QueueEnd() {
    AutoplayRadioSection()
    BlocklistSection()
}

/**
 * What the platforms whose player is the engine draw at [slot]: desktop, iOS and, for what Web Audio
 * can do in a page, the web. Not normalisation, ReplayGain or skipping silence there: they need the
 * track measured or read first.
 */
@Composable
fun EngineSettings(slot: SettingsSlot, web: Boolean = false) {
    when (slot) {
        SettingsSlot.PLAYBACK -> {
            BetweenSongs(skipSilence = !web)
            QueueEnd()
        }
        SettingsSlot.SOUND -> {
            if (!web) NormalizeVolumeSection()
            EqualizerSection()
            AutoEqSection()
            ImpulseSection()
            StereoToolsSection()
        }
        SettingsSlot.SOURCES -> {
            AudioSourcesOrderSection()
            if (!web) LocalMusicSection()
            InvidiousBackendSection()
            DeezerBackendSection()
            SubsonicBackendSection()
        }
        else -> Unit
    }
}

/** Each language by its own name, which its speakers find whatever language the app is in. */
internal val LANGUAGES = listOf(
    "en" to "English",
    "es" to "Español",
    "pt" to "Português (Brasil)",
    "fr" to "Français",
    "de" to "Deutsch",
    "it" to "Italiano",
    "pl" to "Polski",
    "tr" to "Türkçe",
    "id" to "Bahasa Indonesia",
    "ru" to "Русский",
    "ja" to "日本語",
    "zh" to "简体中文",
)

@Composable
private fun LanguageChoice(shell: AppShell, host: ShellHost) {
    val prefs = LocalAppPlatform.current.prefs()
    var chosen by remember { mutableStateOf(prefs.getString("app_language") ?: "system") }
    SettingChoice(stringResource(Res.string.settings_language), listOf("system" to stringResource(Res.string.settings_lang_system)) + LANGUAGES, chosen) { code ->
        chosen = code
        prefs.putString("app_language", code)
        shell.applyLanguage(code)
        host.onLanguageChanged(code)
    }
}

// The host shared Spotify links are wrapped in, and whether they are.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RustifyLinkSection() {
    val prefs = LocalAppPlatform.current.prefs()
    // null pref (never set) → preselect default. Explicit "" (user cleared it) → blank/fallback.
    var wrapperHost by remember {
        mutableStateOf(prefs.getString("rustify_wrapper_host") ?: AppLinksHosts.DEFAULT_HOST)
    }
    // "Custom…" mode: user typing a free host not in verifiedHosts.
    var wrapperHostCustom by remember {
        mutableStateOf(wrapperHost.isNotBlank() && wrapperHost !in AppLinksHosts.verifiedHosts)
    }
    var wrapperMenuExpanded by remember { mutableStateOf(false) }
    // First run (pref never set): persist the preselected default so behavior matches the UI.
    LaunchedEffect(Unit) {
        if (!prefs.contains("rustify_wrapper_host")) prefs.putString("rustify_wrapper_host", AppLinksHosts.DEFAULT_HOST)
    }
    var shareAsRustify by remember { mutableStateOf(prefs.getBoolean("share_as_rustify_link", false)) }

    SettingsTitle(stringResource(Res.string.settings_rustify_link))
    SettingsCard {
        // Persist helper: blank → empty pref (fallback rustify://); else store trimmed host.
        val persistWrapperHost: (String) -> Unit = { value ->
            wrapperHost = value
            prefs.putString("rustify_wrapper_host", if (value.isBlank()) "" else value.trim())
        }
        val customOption = stringResource(Res.string.settings_wrapper_custom)
        val blankOption = stringResource(Res.string.settings_wrapper_blank)
        val fieldColors = TextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedContainerColor = AppBackground,
            unfocusedContainerColor = AppBackground
        )
        val selectionLabel = when {
            wrapperHostCustom -> customOption
            wrapperHost.isBlank() -> blankOption
            else -> wrapperHost
        }

        ExposedDropdownMenuBox(
            expanded = wrapperMenuExpanded,
            onExpandedChange = { wrapperMenuExpanded = it }
        ) {
            OutlinedTextField(
                value = selectionLabel,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(Res.string.settings_wrapper_host)) },
                singleLine = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = wrapperMenuExpanded) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
                colors = fieldColors
            )
            DropdownMenu(
                expanded = wrapperMenuExpanded,
                onDismissRequest = { wrapperMenuExpanded = false }
            ) {
                AppLinksHosts.verifiedHosts.forEach { host ->
                    DropdownMenuItem(
                        text = { Text(host) },
                        onClick = {
                            wrapperHostCustom = false
                            wrapperMenuExpanded = false
                            persistWrapperHost(host)
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(blankOption) },
                    onClick = {
                        wrapperHostCustom = false
                        wrapperMenuExpanded = false
                        persistWrapperHost("")
                    }
                )
                DropdownMenuItem(
                    text = { Text(customOption) },
                    onClick = {
                        wrapperHostCustom = true
                        wrapperMenuExpanded = false
                        // Keep current value; user edits it in the free-text field below.
                    }
                )
            }
        }

        if (wrapperHostCustom) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = wrapperHost,
                onValueChange = { persistWrapperHost(it) },
                label = { Text(customOption) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = fieldColors
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Hint(stringResource(Res.string.settings_wrapper_host_desc))

        Spacer(modifier = Modifier.height(16.dp))
        SettingSwitchRow(stringResource(Res.string.settings_share_as_rustify), stringResource(Res.string.settings_share_as_rustify_desc), shareAsRustify) {
            shareAsRustify = it
            prefs.putBoolean("share_as_rustify_link", it)
        }
    }
}

@Composable
private fun SessionSection(host: ShellHost) {
    val coroutineScope = rememberCoroutineScope()
    SettingsTitle(stringResource(Res.string.settings_session))
    if (host.isSignedIn) {
        SpotifyKeepUpSection(host.spotifyRepo)
        SettingsCard {
            TextButton(onClick = {
                coroutineScope.launch {
                    host.spotifyRepo.logout()
                    // The rest of the app keeps working; only what needs the account goes.
                    host.signedOut()
                    host.back()
                }
            }) { Text(stringResource(Res.string.settings_logout), color = Color(0xFFFF6B6B), fontWeight = FontWeight.SemiBold) }
        }
    } else {
        SettingsCard {
            Button(onClick = host.signIn, colors = ButtonDefaults.buttonColors(containerColor = AccentColor), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.spotify_sign_in), color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// Easter egg (level 1): tap the version 7 times to reveal an animated crab. Tap it 9 more times to
// trigger the nested egg (level 2), which opens standle.net in the app's language (the platform's
// page: over the app on Android, the browser on the desktop).
@Composable
private fun ColumnScope.VersionLine(shell: AppShell) {
    val platform = LocalAppPlatform.current
    var eggTaps by remember { mutableIntStateOf(0) }
    var showEgg by remember { mutableStateOf(false) }
    var showJojo by remember { mutableStateOf(false) }
    var showWeb by remember { mutableStateOf(false) }
    var oraCount by remember { mutableIntStateOf(0) }
    // Resolved here, in the screen's composition, so the dialogs show the app's language.
    val eggTitle = stringResource(Res.string.egg_found_title)
    val eggMsg = stringResource(Res.string.egg_found_msg)
    val eggJojoMsg = stringResource(Res.string.egg_jojo_msg)
    val webLang = androidx.compose.ui.text.intl.Locale.current.language.let {
        when { it.startsWith("es") -> "es"; it.startsWith("ja") -> "ja"; else -> "en" }
    }

    Spacer(modifier = Modifier.height(24.dp))
    Text(
        "Rustify ${platform.appVersion} 🦀",
        color = Color(0xFF555555), fontSize = 12.sp,
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            // No ripple: the default highlight looked poor over the text.
            .noRippleClickable { eggTaps++; if (eggTaps >= 7) { eggTaps = 0; oraCount = 0; showEgg = true } }
            .padding(vertical = 10.dp)
    )

    if (showEgg) {
        JojoOraOra(
            title = eggTitle,
            msg = eggMsg,
            oraCount = oraCount,
            onOra = { oraCount++; if (oraCount >= 9) { showEgg = false; showJojo = true } },
            onClose = { showEgg = false }
        )
    }

    if (showJojo) {
        JojoTimeStop(
            message = eggJojoMsg,
            onContinue = { showJojo = false; showWeb = true },
            onDismiss = { showJojo = false }
        )
    }

    if (showWeb) {
        shell.EasterEggPage("https://standle.net/$webLang", onClose = { showWeb = false })
    }
}
