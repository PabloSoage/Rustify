// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/ui/DesktopAppShell.kt
package com.varuna.rustify.ui

import com.varuna.rustify.ui.resources.update_check
import com.varuna.rustify.ui.resources.desktop_mcp_section
import com.varuna.rustify.ui.resources.global_shortcuts
import com.varuna.rustify.ui.resources.settings_shortcuts
import com.varuna.rustify.ui.resources.start_with_system
import com.varuna.rustify.ui.resources.taskbar_progress
import com.varuna.rustify.ui.resources.desktop_window_section
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.Screen
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.ytm_account
import com.varuna.rustify.ui.resources.ytm_account_window
import com.varuna.rustify.ui.resources.cancel
import com.varuna.rustify.ui.resources.desktop_screen_not_here
import com.varuna.rustify.ui.resources.desktop_sign_in_cookie
import com.varuna.rustify.ui.resources.desktop_sign_in_help
import com.varuna.rustify.ui.resources.desktop_sign_in_open_window
import com.varuna.rustify.ui.resources.desktop_sign_in_paste_instead
import com.varuna.rustify.ui.resources.desktop_sign_in_waiting
import com.varuna.rustify.ui.resources.desktop_sign_in_waiting_help
import com.varuna.rustify.ui.resources.desktop_sign_in_window_failed
import com.varuna.rustify.ui.resources.spotify_sign_in
import java.io.File
import org.jetbrains.compose.resources.stringResource

private val Background get() = AppBackground
private val Accent get() = AccentColor

/**
 * [AppShell] on the desktop. Signing in is the phone's: Spotify's login page, here in the system's
 * own webview in a window of its own (`rustify-login`, [LoginHelper]; docs serie-4.x/27, phase H),
 * and the `sp_dc` cookie it leaves. Pasting the cookie by hand stays, for when that window cannot
 * open and for whoever prefers it. The screens not moved yet say so, with a way back. [onLanguage]
 * is the window's: it puts the interface in the language Settings picked.
 */
class DesktopAppShell(
    private val onLanguage: (String) -> Unit = {},
    private val onQuit: () -> Unit = {},
) : AppShell {
    @Composable
    override fun SignIn(onLogin: (String) -> Unit, onCancel: () -> Unit) {
        val helper = remember { LoginHelper.locate() }
        var inWindow by remember { mutableStateOf(helper != null) }
        // Why the window is not there, said above the pasted cookie rather than swallowed.
        var windowFailure by remember { mutableStateOf<String?>(null) }
        if (helper != null && inWindow) {
            WindowSignIn(
                helper,
                onLogin = onLogin,
                onCancel = onCancel,
                onPasteInstead = { failure ->
                    windowFailure = failure
                    inWindow = false
                },
            )
        } else {
            PasteSignIn(
                failure = windowFailure,
                onLogin = onLogin,
                onCancel = onCancel,
                onOpenWindow = if (helper == null) null else ({
                    windowFailure = null
                    inWindow = true
                }),
            )
        }
    }

    /**
     * The Spotify window is open and this one waits for it. Leaving this screen — Cancel, back, the
     * cookie instead — closes it ([LoginSession.stop]); closing it is a cancel here too.
     */
    @Composable
    private fun WindowSignIn(
        helper: File,
        onLogin: (String) -> Unit,
        onCancel: () -> Unit,
        onPasteInstead: (failure: String?) -> Unit,
    ) {
        val session = remember(helper) { LoginSession(helper) }
        // The answer can take minutes; by then the root may have recomposed with new callbacks.
        val loggedIn by rememberUpdatedState(onLogin)
        val cancelled by rememberUpdatedState(onCancel)
        val pasteInstead by rememberUpdatedState(onPasteInstead)
        DisposableEffect(session) { onDispose { session.stop() } }
        LaunchedEffect(session) {
            when (val outcome = session.await()) {
                is LoginOutcome.SignedIn -> loggedIn(outcome.spDc)
                LoginOutcome.Closed -> cancelled()
                is LoginOutcome.Failed -> pasteInstead(outcome.reason)
            }
        }
        Page(stringResource(Res.string.spotify_sign_in), onBack = onCancel) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Accent, strokeWidth = 2.5.dp)
                Text(stringResource(Res.string.desktop_sign_in_waiting), color = Color.White, fontSize = 17.sp)
            }
            Text(stringResource(Res.string.desktop_sign_in_waiting_help), color = Color.LightGray)
            Button(onClick = onCancel) { Text(stringResource(Res.string.cancel)) }
            TextButton(onClick = { onPasteInstead(null) }) {
                Text(stringResource(Res.string.desktop_sign_in_paste_instead), color = Accent)
            }
        }
    }

    /** The `sp_dc` cookie pasted by hand: the way in before the window, and its fallback now. */
    @Composable
    private fun PasteSignIn(
        failure: String?,
        onLogin: (String) -> Unit,
        onCancel: () -> Unit,
        onOpenWindow: (() -> Unit)?,
    ) {
        var cookie by remember { mutableStateOf("") }
        Page(stringResource(Res.string.spotify_sign_in), onBack = onCancel) {
            failure?.let {
                Text(stringResource(Res.string.desktop_sign_in_window_failed, it), color = Color(0xFFE57373), fontSize = 13.sp)
            }
            Text(stringResource(Res.string.desktop_sign_in_help), color = Color.LightGray)
            OutlinedTextField(
                value = cookie,
                onValueChange = { cookie = it.trim() },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(Res.string.desktop_sign_in_cookie)) },
                visualTransformation = PasswordVisualTransformation(),
            )
            Button(
                enabled = cookie.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                onClick = { onLogin(cookie) },
            ) { Text(stringResource(Res.string.spotify_sign_in)) }
            Button(onClick = onCancel) { Text(stringResource(Res.string.cancel)) }
            onOpenWindow?.let { open ->
                TextButton(onClick = open) {
                    Text(stringResource(Res.string.desktop_sign_in_open_window), color = Accent)
                }
            }
        }
    }

    /**
     * The browser profile that keeps Google's session, to renew it by itself. Only on Windows, where WebView2 encrypts it
     * for this user: macOS ignores the folder, so disconnecting could not empty it, and Linux would leave it readable.
     * Nor in a portable copy, which would carry it to another computer.
     */
    private fun ytmProfileDir(): File? =
        File(com.varuna.rustify.platform.AppDirs.data, "ytm_webview")
            .takeIf { System.getProperty("os.name").orEmpty().startsWith("Windows") && !com.varuna.rustify.platform.AppDirs.portable }

    override val ytmSignIn: (@Composable (onCookie: (String) -> Unit, onCancel: () -> Unit) -> Unit)? by lazy {
        LoginHelper.locate()?.let { helper -> { onCookie, onCancel -> YtmWindow(helper, onCookie, onCancel) } }
    }

    override suspend fun refreshYtmCookie(): String? {
        val helper = LoginHelper.locate() ?: return null
        val profile = ytmProfileDir()?.takeIf { it.isDirectory } ?: return null
        val session = LoginSession(helper, youtubeMusic = true, profileDir = profile, silentRefresh = true)
        return when (val outcome = session.await()) {
            is LoginOutcome.SignedIn -> outcome.spDc
            else -> null
        }
    }

    override fun clearYtmLoginProfile() {
        ytmProfileDir()?.deleteRecursively()
    }

    /** Google's page is open in the helper's window and this one waits for it. */
    @Composable
    private fun YtmWindow(helper: File, onCookie: (String) -> Unit, onCancel: () -> Unit) {
        val session = remember(helper) { LoginSession(helper, youtubeMusic = true, profileDir = ytmProfileDir()) }
        val signedIn by rememberUpdatedState(onCookie)
        val cancelled by rememberUpdatedState(onCancel)
        var failure by remember { mutableStateOf<String?>(null) }
        DisposableEffect(session) { onDispose { session.stop() } }
        LaunchedEffect(session) {
            when (val outcome = session.await()) {
                is LoginOutcome.SignedIn -> signedIn(outcome.spDc)
                LoginOutcome.Closed -> cancelled()
                is LoginOutcome.Failed -> failure = outcome.reason
            }
        }
        Page(stringResource(Res.string.ytm_account), onBack = onCancel) {
            val why = failure
            if (why != null) Text(why, color = Color(0xFFE57373), fontSize = 13.sp)
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Accent, strokeWidth = 2.5.dp)
                Text(stringResource(Res.string.ytm_account_window), color = Color.White, fontSize = 17.sp)
            }
            Button(onClick = onCancel) { Text(stringResource(Res.string.cancel)) }
        }
    }

    // Nothing to clear: every Spotify window starts with an empty cookie jar of its own.
    override fun onLoginFailed() = Unit

    // The phone's check for an update on launch; the release page instead of an install.
    @Composable
    override fun StartupEffects(host: ShellHost) {
        DesktopStartupUpdateCheck(host, onQuit = onQuit)
        com.varuna.rustify.ui.screens.DriveAutoSync(host.spotifyRepo, host.ytmRepo)
    }

    @Composable
    override fun SystemBars(landscape: Boolean) = Unit

    override suspend fun resolveMapsLink(url: String): Screen.TravelWithDestination? = null

    @Composable
    override fun PlatformScreen(screen: Screen, host: ShellHost) {
        if (screen is Screen.CustomDownload) {
            com.varuna.rustify.ui.screens.CustomDownloadScreen(LocalAppServices.current.customDownloads!!, onBack = host.back)
            return
        }
        if (screen is Screen.AudioLab) {
            com.varuna.rustify.ui.screens.AudioLabScreen(onBack = host.back)
            return
        }
        Page("", onBack = host.back) {
            Text(stringResource(Res.string.desktop_screen_not_here), color = Color.LightGray)
        }
    }

    // What only the desktop has, beside what it shares with the other players of the engine.
    @Composable
    override fun SettingsSections(slot: SettingsSlot, host: ShellHost) {
        com.varuna.rustify.ui.screens.EngineSettings(slot)
        when (slot) {
            SettingsSlot.LOOK -> DesktopWindowSection()
            SettingsSlot.DOWNLOADS -> {
                com.varuna.rustify.ui.screens.DownloadFolderSection { com.varuna.rustify.bridge.DesktopMp3.Switch() }
                com.varuna.rustify.ui.screens.CustomDownloadSection(LocalAppServices.current.customDownloads!!) { host.navigate(Screen.CustomDownload) }
            }
            SettingsSlot.DEVICES -> {
                com.varuna.rustify.ui.screens.CastingSection()
                DesktopWebPlayerSection()
                DesktopMcpSection()
            }
            SettingsSlot.ADVANCED -> {
                DesktopUpdatesSection(onQuit = onQuit)
                com.varuna.rustify.ui.screens.DiagnosticsSection(onViewLogs = { host.navigate(Screen.LogViewer) })
                com.varuna.rustify.ui.screens.SpotifyHashInspectorSection()
            }
            else -> Unit
        }
    }

    @Composable
    override fun settingsIndex(): List<Pair<String, SettingsSlot>> = listOf(
        stringResource(Res.string.desktop_window_section) to SettingsSlot.LOOK,
        stringResource(Res.string.settings_shortcuts) to SettingsSlot.LOOK,
        stringResource(Res.string.global_shortcuts) to SettingsSlot.LOOK,
        stringResource(Res.string.start_with_system) to SettingsSlot.LOOK,
        stringResource(Res.string.taskbar_progress) to SettingsSlot.LOOK,
        stringResource(Res.string.desktop_mcp_section) to SettingsSlot.DEVICES,
        stringResource(Res.string.update_check) to SettingsSlot.ADVANCED,
    )

    @Composable
    override fun EasterEggPage(url: String, onClose: () -> Unit) {
        val platform = LocalAppPlatform.current
        LaunchedEffect(url) {
            platform.openUrl(url)
            onClose()
        }
    }

    // The phone's refresh button in Settings' top bar: check for an update now.
    @Composable
    override fun SettingsActions(host: ShellHost) = DesktopUpdateAction(onQuit = onQuit)

    override fun applyLanguage(code: String) = onLanguage(code)

    @Composable
    private fun Page(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Background).padding(16.dp)) {
            Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White)
                }
                if (title.isNotEmpty()) Text(title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                content()
            }
        }
    }
}
