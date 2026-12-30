// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/ui/DesktopSettingsSections.kt
package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.ui.screens.SettingsCard
import com.varuna.rustify.ui.screens.SettingsTitle
import com.varuna.rustify.ui.screens.Hint
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.floating_player
import com.varuna.rustify.ui.resources.floating_player_desc
import com.varuna.rustify.ui.resources.desktop_close_to_tray
import com.varuna.rustify.ui.resources.start_hidden_desc
import com.varuna.rustify.ui.resources.start_hidden
import com.varuna.rustify.ui.resources.start_with_system_desc
import com.varuna.rustify.ui.resources.start_with_system
import com.varuna.rustify.ui.resources.taskbar_progress_desc
import com.varuna.rustify.ui.resources.taskbar_progress
import com.varuna.rustify.ui.resources.desktop_close_to_tray_desc
import com.varuna.rustify.ui.resources.desktop_close_to_tray_unavailable
import com.varuna.rustify.ui.resources.desktop_mcp_copied
import com.varuna.rustify.ui.resources.desktop_mcp_copy_config
import com.varuna.rustify.ui.resources.desktop_mcp_enable
import com.varuna.rustify.ui.resources.desktop_mcp_enable_desc
import com.varuna.rustify.ui.resources.desktop_mcp_listening
import com.varuna.rustify.ui.resources.desktop_mcp_section
import com.varuna.rustify.ui.resources.desktop_update_open_folder
import com.varuna.rustify.ui.resources.desktop_update_package
import com.varuna.rustify.ui.resources.desktop_update_ready
import com.varuna.rustify.ui.resources.desktop_window_section
import com.varuna.rustify.ui.resources.update_auto_now
import com.varuna.rustify.ui.resources.update_available_title
import com.varuna.rustify.ui.resources.web_player_backend
import com.varuna.rustify.ui.resources.web_player_backend_desc
import com.varuna.rustify.ui.resources.web_player_open
import com.varuna.rustify.ui.resources.web_player_title
import com.varuna.rustify.ui.resources.web_player_windows_only
import com.varuna.rustify.ui.resources.update_cancel
import com.varuna.rustify.ui.resources.update_check
import com.varuna.rustify.ui.resources.update_check_failed
import com.varuna.rustify.ui.resources.update_check_on_start
import com.varuna.rustify.ui.resources.update_check_on_start_desc
import com.varuna.rustify.ui.resources.update_checking
import com.varuna.rustify.ui.resources.update_download
import com.varuna.rustify.ui.resources.update_downloading
import com.varuna.rustify.ui.resources.update_failed_toast
import com.varuna.rustify.ui.resources.update_install
import com.varuna.rustify.ui.resources.update_installing
import com.varuna.rustify.ui.resources.update_later
import com.varuna.rustify.ui.resources.settings_shortcuts
import com.varuna.rustify.ui.resources.settings_shortcuts_desc
import com.varuna.rustify.ui.resources.update_open_github
import com.varuna.rustify.ui.resources.update_retry
import com.varuna.rustify.ui.resources.update_succeeded_toast
import com.varuna.rustify.ui.resources.update_up_to_date
import com.varuna.rustify.ui.resources.update_verifying
import com.varuna.rustify.ui.resources.update_version_transition
import com.varuna.rustify.ui.resources.without_card
import com.varuna.rustify.ui.resources.without_card_desc
import com.varuna.rustify.ui.screens.SettingSwitchRow
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val Green get() = AccentColor
private val CardColor: Color get() = tone(0x1E)

/** The desktop's own settings, where the window (desktopApp's Main.kt) reads them. */
object DesktopSettings {
    /** Closing the window leaves Rustify playing in the tray (default: closing quits). */
    const val CLOSE_TO_TRAY = "desktop_close_to_tray"

    /** The window is drawn by the processor: some 70 MB less of memory, and more work for it. */
    const val WITHOUT_CARD = "desktop_without_card"

    /** Before anything is drawn. */
    fun chooseCard(prefs: com.varuna.rustify.platform.KeyValueStore) {
        if (prefs.getBoolean(WITHOUT_CARD, false)) System.setProperty("skiko.renderApi", "SOFTWARE")
    }

    /** The phone's key, so the switch means the same on both. */
    const val CHECK_UPDATES_ON_START = "check_updates_on_start"

    /** Whether this desktop shows tray icons at all (GNOME without an extension does not). */
    val traySupported: Boolean
        get() = runCatching { java.awt.SystemTray.isSupported() }.getOrDefault(false)
}

/** General: what closing the window does. */
@Composable
internal fun DesktopWindowSection() {
    val prefs = LocalAppPlatform.current.prefs()
    val supported = remember { DesktopSettings.traySupported }
    var closeToTray by remember { mutableStateOf(prefs.getBoolean(DesktopSettings.CLOSE_TO_TRAY, false)) }
    SettingsTitle(stringResource(Res.string.desktop_window_section))
    SettingsCard {
        if (supported) {
            SettingSwitchRow(
                title = stringResource(Res.string.desktop_close_to_tray),
                desc = stringResource(Res.string.desktop_close_to_tray_desc),
                checked = closeToTray,
                onChange = {
                    closeToTray = it
                    prefs.putBoolean(DesktopSettings.CLOSE_TO_TRAY, it)
                },
            )
        } else {
            Hint(stringResource(Res.string.desktop_close_to_tray_unavailable))
        }
        StartWithSystemSettings(supported)
        if (TaskbarProgress.supported) {
            Spacer(Modifier.height(12.dp))
            SettingSwitchRow(
                title = stringResource(Res.string.taskbar_progress),
                desc = stringResource(Res.string.taskbar_progress_desc),
                checked = TaskbarProgress.on,
                onChange = { TaskbarProgress.set(prefs, it) },
            )
        }
        Spacer(Modifier.height(12.dp))
        SettingSwitchRow(
            title = stringResource(Res.string.floating_player),
            desc = stringResource(Res.string.floating_player_desc),
            checked = FloatingPlayer.open,
            onChange = { FloatingPlayer.show(prefs, it) },
        )
        Spacer(Modifier.height(12.dp))
        var withoutCard by remember { mutableStateOf(prefs.getBoolean(DesktopSettings.WITHOUT_CARD, false)) }
        SettingSwitchRow(
            title = stringResource(Res.string.without_card),
            desc = stringResource(Res.string.without_card_desc),
            checked = withoutCard,
            onChange = {
                withoutCard = it
                prefs.putBoolean(DesktopSettings.WITHOUT_CARD, it)
            },
        )
    }
    SettingsTitle(stringResource(Res.string.settings_shortcuts))
    SettingsCard {
        Text(stringResource(Res.string.settings_shortcuts_desc), color = Color.LightGray, fontSize = 13.sp, lineHeight = 21.sp)
        Spacer(Modifier.height(12.dp))
        GlobalShortcutsSettings()
    }
}

/** Only for an installed copy: a portable one leaves nothing behind, and a run from the build has no launcher. */
@Composable
private fun StartWithSystemSettings(tray: Boolean) {
    val launcher = remember { UrlScheme.launcher().takeIf { !com.varuna.rustify.platform.AppDirs.portable } } ?: return
    val system = remember { StartWithSystem.here() }
    val scope = rememberCoroutineScope()
    var now by remember { mutableStateOf<StartWithSystem.Now?>(null) }
    fun change(on: Boolean, hidden: Boolean) {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            system.set(launcher.absolutePath, on, hidden)
            now = system.now()
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { now = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { system.now() } }
    val known = now ?: return
    Spacer(Modifier.height(12.dp))
    SettingSwitchRow(
        title = stringResource(Res.string.start_with_system),
        desc = stringResource(Res.string.start_with_system_desc),
        checked = known.on,
        onChange = { change(it, known.hidden) },
    )
    if (known.on && tray) {
        Spacer(Modifier.height(12.dp))
        SettingSwitchRow(
            title = stringResource(Res.string.start_hidden),
            desc = stringResource(Res.string.start_hidden_desc),
            checked = known.hidden,
            onChange = { change(true, it) },
        )
    }
}

/** Advanced: Spotify's own web player as where its songs sound. Only Windows' webview has the DRM the page asks for. */
@Composable
internal fun DesktopWebPlayerSection() {
    val window = com.varuna.rustify.player.SpotifyWindow.current ?: return
    var enabled by remember { mutableStateOf(window.enabled) }
    SettingsTitle(stringResource(Res.string.web_player_title))
    SettingsCard {
        if (System.getProperty("os.name").orEmpty().startsWith("Windows") && window.available) {
            SettingSwitchRow(
                title = stringResource(Res.string.web_player_backend),
                desc = stringResource(Res.string.web_player_backend_desc),
                checked = enabled,
                onChange = {
                    enabled = it
                    window.enabled = it
                },
            )
            if (enabled) TextButton(onClick = window::show) { Text(stringResource(Res.string.web_player_open), color = Green) }
        } else {
            Hint(stringResource(Res.string.web_player_windows_only))
        }
    }
}

/**
 * General: AI agents over MCP (docs serie-4.x/34). The switch opens or closes the loopback endpoint
 * at once; the configuration copied names this launcher with `--mcp`, the stdio relay every agent
 * can start, so nothing secret goes on the clipboard.
 */
@Composable
internal fun DesktopMcpSection() {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    var enabled by remember { mutableStateOf(prefs.getBoolean(com.varuna.rustify.mcp.DesktopMcp.ENABLED, false)) }
    val endpoint by com.varuna.rustify.mcp.DesktopMcp.endpoint.collectAsState()
    val copiedMsg = stringResource(Res.string.desktop_mcp_copied)
    SettingsTitle(stringResource(Res.string.desktop_mcp_section))
    SettingsCard {
        SettingSwitchRow(
            title = stringResource(Res.string.desktop_mcp_enable),
            desc = stringResource(Res.string.desktop_mcp_enable_desc),
            checked = enabled,
            onChange = {
                enabled = it
                prefs.putBoolean(com.varuna.rustify.mcp.DesktopMcp.ENABLED, it)
                com.varuna.rustify.mcp.DesktopMcp.apply(it)
            },
        )
        endpoint?.let { open ->
            Spacer(Modifier.height(8.dp))
            Hint(stringResource(Res.string.desktop_mcp_listening, open.url))
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    platform.copyToClipboard("Rustify MCP", mcpClientConfig())
                    platform.toast(copiedMsg)
                },
                colors = ButtonDefaults.buttonColors(containerColor = Green),
                shape = rounded(10.dp),
            ) {
                Text(stringResource(Res.string.desktop_mcp_copy_config), color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The `mcpServers` entry most agents read (Claude, Cursor, VS Code…): this launcher, `--mcp`. */
internal fun mcpClientConfig(): String {
    val launcher = System.getProperty("jpackage.app-path")
        ?: ProcessHandle.current().info().command().orElse("rustify")
    val escaped = launcher.replace("\\", "\\\\").replace("\"", "\\\"")
    return "{\n  \"mcpServers\": {\n    \"rustify\": {\n      \"command\": \"$escaped\",\n      \"args\": [\"--mcp\"]\n    }\n  }\n}\n"
}

/**
 * Advanced: the update check, as on the phone (check on launch, check now).
 */
@Composable
internal fun DesktopUpdatesSection(onQuit: () -> Unit = {}) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    var checkOnStart by remember { mutableStateOf(prefs.getBoolean(DesktopSettings.CHECK_UPDATES_ON_START, true)) }
    val check = rememberUpdateCheck()
    check.found?.let { info -> DesktopUpdateDialog(info, onQuit = onQuit, onDismiss = check::dismiss) }

    SettingsTitle(stringResource(Res.string.update_check))
    SettingsCard {
        SettingSwitchRow(
            title = stringResource(Res.string.update_check_on_start),
            desc = stringResource(Res.string.update_check_on_start_desc),
            checked = checkOnStart,
            onChange = {
                checkOnStart = it
                prefs.putBoolean(DesktopSettings.CHECK_UPDATES_ON_START, it)
            },
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = check::start,
            enabled = !check.checking,
            colors = ButtonDefaults.buttonColors(containerColor = Green),
            shape = rounded(10.dp),
        ) {
            if (check.checking) {
                CircularProgressIndicator(color = Color.Black, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.update_checking), color = Color.Black, fontWeight = FontWeight.Bold)
            } else {
                Text(stringResource(Res.string.update_check), color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Settings' top bar: the phone's refresh button, which checks for an update. */
@Composable
internal fun DesktopUpdateAction(onQuit: () -> Unit = {}) {
    val check = rememberUpdateCheck()
    check.found?.let { info -> DesktopUpdateDialog(info, onQuit = onQuit, onDismiss = check::dismiss) }
    if (check.checking) {
        CircularProgressIndicator(color = Green, strokeWidth = 2.dp, modifier = Modifier.size(20.dp).padding(end = 4.dp))
        Spacer(Modifier.width(8.dp))
    } else {
        IconButton(onClick = check::start) {
            Icon(Icons.Default.Refresh, contentDescription = stringResource(Res.string.update_check), tint = Color.White)
        }
    }
}

/**
 * The check on launch, silent unless there is something new, as the phone's; not over the sign-in,
 * where it waits until that closes. Also confirms completion (or rollback/error) of a previous
 * automatic Windows update once after restart.
 */
@Composable
internal fun DesktopStartupUpdateCheck(host: ShellHost, onQuit: () -> Unit = {}) {
    val platform = LocalAppPlatform.current
    var pending by remember { mutableStateOf<DesktopUpdate.UpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        if (platform.appVersion.isNotBlank() && WindowsAutoUpdater.isWindows()) {
            when (val outcome = WindowsAutoUpdater.consumePostUpdateOutcome(platform.appVersion, platform.prefs())) {
                is WindowsAutoUpdater.PostUpdateOutcome.Succeeded -> {
                    platform.toast(appString(Res.string.update_succeeded_toast, outcome.toVersion), long = true)
                }
                is WindowsAutoUpdater.PostUpdateOutcome.Failed -> {
                    Log.w("DesktopUpdate", "previous auto-update failed: ${outcome.detail}")
                    platform.toast(appString(Res.string.update_failed_toast, outcome.targetVersion), long = true)
                }
                null -> {}
            }
        }
        if (platform.appVersion.isBlank() || AppDirs.fromStore) return@LaunchedEffect
        if (!platform.prefs().getBoolean(DesktopSettings.CHECK_UPDATES_ON_START, true)) return@LaunchedEffect
        pending = runCatching { DesktopUpdate.check(platform.appVersion) }
            .onFailure { Log.w("DesktopUpdate", "the check on launch failed: ${it.message}") }
            .getOrNull()
    }
    pending?.let { info ->
        if (!host.isSigningIn) DesktopUpdateDialog(info, onQuit = onQuit, onDismiss = { pending = null })
    }
}

/** One manual check: its progress, what it found, and the toasts for "nothing new" and "failed". */
private class UpdateCheck(private val scope: CoroutineScope, private val platform: AppPlatform) {
    var checking by mutableStateOf(false)
        private set
    var found by mutableStateOf<DesktopUpdate.UpdateInfo?>(null)
        private set

    fun start() {
        if (checking) return
        checking = true
        scope.launch {
            val result = runCatching { DesktopUpdate.check(platform.appVersion) }
            checking = false
            result.onSuccess { info ->
                if (info != null) found = info else platform.toast(Res.string.update_up_to_date)
            }.onFailure {
                Log.w("DesktopUpdate", "the check failed: ${it.message}")
                platform.toast(Res.string.update_check_failed)
            }
        }
    }

    fun dismiss() {
        found = null
    }
}

@Composable
private fun rememberUpdateCheck(): UpdateCheck {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    return remember(scope, platform) { UpdateCheck(scope, platform) }
}

/** Where the download / installation of an update is. */
private sealed interface UpdateStep {
    data object Offered : UpdateStep
    data class Downloading(val progress: Float) : UpdateStep
    data object Verifying : UpdateStep
    data object Installing : UpdateStep
    data class Ready(val file: java.io.File) : UpdateStep
    data class Failed(val reason: String) : UpdateStep
}

/** What is new, and the way to it: verified auto-update on Windows or verified installer elsewhere. */
@Composable
internal fun DesktopUpdateDialog(
    info: DesktopUpdate.UpdateInfo,
    onQuit: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var step by remember(info) { mutableStateOf<UpdateStep>(UpdateStep.Offered) }
    val busy = step is UpdateStep.Downloading || step is UpdateStep.Verifying || step is UpdateStep.Installing
    val autoCapable = remember(info.asset) {
        val asset = info.asset
        info.file != null && asset != null && WindowsAutoUpdater.canAutoInstall(java.io.File(asset))
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = CardColor,
        title = {
            Column {
                Text(stringResource(Res.string.update_available_title), color = Green, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(info.title.ifBlank { info.tag }, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (platform.appVersion.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(Res.string.update_version_transition, platform.appVersion, info.tag.removePrefix("v")),
                        color = Color(0xFF9E9E9E),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        },
        text = {
            Column {
                com.varuna.rustify.ui.components.ReleaseNotes(
                    remember(info) { DesktopUpdate.plainNotes(info.body).ifBlank { info.tag } },
                    // The computer's: Settings' language replaces the JVM's default, not this.
                    remember { System.getProperty("user.language").orEmpty() },
                )
                info.asset?.let { asset ->
                    Spacer(Modifier.height(12.dp))
                    Hint(stringResource(Res.string.desktop_update_package, asset))
                }
                when (val now = step) {
                    UpdateStep.Offered -> {}
                    is UpdateStep.Downloading -> {
                        Spacer(Modifier.height(12.dp))
                        if (now.progress < 0f) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Green)
                            Spacer(Modifier.height(4.dp))
                            Text(stringResource(Res.string.update_downloading), color = Color.Gray, fontSize = 12.sp)
                        } else {
                            LinearProgressIndicator(progress = { now.progress }, modifier = Modifier.fillMaxWidth(), color = Green)
                            Spacer(Modifier.height(4.dp))
                            Text("${stringResource(Res.string.update_downloading)} ${(now.progress * 100).toInt()}%", color = Color.Gray, fontSize = 12.sp)
                        }
                    }
                    UpdateStep.Verifying -> {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Green)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(Res.string.update_verifying), color = Color.LightGray, fontSize = 12.sp)
                    }
                    UpdateStep.Installing -> {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Green)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(Res.string.update_installing), color = Color.White, fontSize = 12.sp)
                    }
                    is UpdateStep.Ready -> {
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(Res.string.desktop_update_ready, now.file.path), color = Color.White, fontSize = 12.sp)
                    }
                    is UpdateStep.Failed -> {
                        Spacer(Modifier.height(12.dp))
                        Text(now.reason, color = Color(0xFFFF6B6B), fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            val now = step
            Button(
                enabled = !busy,
                onClick = {
                    when {
                        info.file == null -> {
                            platform.openUrl(info.htmlUrl)
                            onDismiss()
                        }
                        now is UpdateStep.Ready -> scope.launch {
                            if (WindowsAutoUpdater.canAutoInstall(now.file)) {
                                step = UpdateStep.Installing
                                runCatching {
                                    WindowsAutoUpdater.launchAutoInstall(
                                        verifiedFile = now.file,
                                        targetVersion = info.tag,
                                        installedVersion = platform.appVersion,
                                        prefs = platform.prefs(),
                                        onQuit = onQuit,
                                    )
                                }.onFailure {
                                    Log.w("DesktopUpdate", "auto-install failed: ${it.message}")
                                    step = UpdateStep.Failed(it.message ?: "")
                                }
                            } else if (DesktopUpdate.open(now.file)) {
                                onDismiss()
                            }
                        }
                        else -> scope.launch {
                            step = UpdateStep.Downloading(-1f)
                            try {
                                val file = DesktopUpdate.download(info) { p ->
                                    step = if (p >= 1f) UpdateStep.Verifying else UpdateStep.Downloading(p)
                                }
                                if (WindowsAutoUpdater.canAutoInstall(file)) {
                                    step = UpdateStep.Installing
                                    WindowsAutoUpdater.launchAutoInstall(
                                        verifiedFile = file,
                                        targetVersion = info.tag,
                                        installedVersion = platform.appVersion,
                                        prefs = platform.prefs(),
                                        onQuit = onQuit,
                                    )
                                } else {
                                    step = UpdateStep.Ready(file)
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("DesktopUpdate", "the update failed: ${e.message}")
                                step = UpdateStep.Failed(e.message ?: "")
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Green),
                shape = rounded(10.dp),
            ) {
                val label = when {
                    info.file == null -> Res.string.update_open_github
                    now is UpdateStep.Ready -> if (DesktopUpdate.isInstaller(now.file)) Res.string.update_install else Res.string.desktop_update_open_folder
                    now is UpdateStep.Downloading -> Res.string.update_downloading
                    now is UpdateStep.Verifying -> Res.string.update_verifying
                    now is UpdateStep.Installing -> Res.string.update_installing
                    now is UpdateStep.Failed -> Res.string.update_retry
                    autoCapable -> Res.string.update_auto_now
                    else -> Res.string.update_download
                }
                Text(stringResource(label), color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(Res.string.update_later), color = Color.Gray) }
        },
    )
}
