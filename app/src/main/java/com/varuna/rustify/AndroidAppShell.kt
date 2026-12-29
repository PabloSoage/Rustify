// app/src/main/java/com/varuna/rustify/AndroidAppShell.kt
package com.varuna.rustify

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.varuna.rustify.player.AudioPlayerService
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.AppShell
import com.varuna.rustify.ui.SettingsSlot
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.SpotifyLoginWebView
import com.varuna.rustify.ui.screens.AndroidSettingsActions
import com.varuna.rustify.ui.screens.AndroidSettingsSections

/**
 * [AppShell] on the phone: the WebView sign-in, the start-up chores (updates, Drive, the web player
 * mode), full screen in landscape, and the screens that have not moved to :sharedUi yet, drawn here
 * exactly as RustifyApp drew them.
 */
class AndroidAppShell(context: Context) : AppShell {
    private val app = context.applicationContext

    @Composable
    override fun SignIn(onLogin: (String) -> Unit, onCancel: () -> Unit) =
        SpotifyLoginWebView(onLoginSuccess = onLogin, onCancel = onCancel)

    override val ytmSignIn: @Composable (onCookie: (String) -> Unit, onCancel: () -> Unit) -> Unit =
        { onCookie, onCancel -> com.varuna.rustify.ui.YtmLoginWebView(onCookie, onCancel) }

    // A stale `sp_dc` that persists in the WebView (from closing the app mid-login) can auto-trigger
    // the login and fail repeatedly; cleared, the next attempt shows a clean form.
    override fun onLoginFailed() {
        runCatching { android.webkit.CookieManager.getInstance().removeAllCookies(null) }
    }

    override fun onSignedOut() = onLoginFailed()

    override suspend fun resolveMapsLink(url: String): Screen.TravelWithDestination? =
        resolveMapsRedirect(url)?.let { Screen.TravelWithDestination(it.lat, it.lon, it.label.ifBlank { null }) }

    @Composable
    override fun SystemBars(landscape: Boolean) {
        val view = LocalView.current
        DisposableEffect(landscape) {
            val window = (view.context as? ComponentActivity)?.window
            val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
            if (insetsController != null) {
                if (landscape) {
                    insetsController.hide(WindowInsetsCompat.Type.systemBars())
                    insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    insetsController.show(WindowInsetsCompat.Type.systemBars())
                }
            }
            onDispose { }
        }
    }

    @Composable
    override fun StartupEffects(host: ShellHost) {
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()
        val audioPlayerService = remember { AudioPlayerService.getInstance(context) }
        val spotifyRepo = host.spotifyRepo
        val ytmRepo = host.ytmRepo
        // In-app updater: the startup check leaves the new release here (if any) and the
        // changelog+download dialog is rendered as an overlay (visible both in the app and on the
        // standby screen). The manual check from Settings reuses the same dialog.
        var pendingUpdate by remember { mutableStateOf<com.varuna.rustify.update.AppUpdate.UpdateInfo?>(null) }
        // Restore the experimental web-player mode so the transport controls keep driving the page across
        // restarts. The WebView itself is created lazily, when the screen is first opened.
        LaunchedEffect(Unit) {
            val prefs = context.getSharedPreferences("rustify_settings", android.content.Context.MODE_PRIVATE)
            if (prefs.getBoolean("web_player_backend", false)) {
                audioPlayerService.setWebPlayerMode(true)
            }
        }

        // Check for updates on startup (if the toggle is enabled, which it is by default).
        // Silent: if the network fails or you're already up to date, it stays out of the way; it only
        // opens the dialog when a new version exists.
        LaunchedEffect(Unit) {
            val prefs = context.getSharedPreferences("rustify_settings", android.content.Context.MODE_PRIVATE)
            if (prefs.getBoolean("check_updates_on_start", true)) {
                runCatching { com.varuna.rustify.update.AppUpdate.check(context) }
                    .getOrNull()?.let { pendingUpdate = it }
            }
        }

        // Silent Drive sync on app open (shared since 5.x: DriveAutoSync says when).
        com.varuna.rustify.ui.screens.DriveAutoSync(spotifyRepo, ytmRepo)

        // Updater overlay: shown over any screen (app or standby), but not over the sign-in, which
        // stands in place of the app; it waits there until the sign-in closes. Read live: the root
        // decides while this keeps running.
        pendingUpdate?.let { info ->
            if (!host.isSigningIn) {
                com.varuna.rustify.update.UpdateAvailableDialog(info = info, onDismiss = { pendingUpdate = null })
            }
        }
    }

    @Composable
    override fun SettingsSections(slot: SettingsSlot, host: ShellHost) = AndroidSettingsSections(slot, host)

    @Composable
    override fun settingsIndex() = com.varuna.rustify.ui.screens.androidSettingsIndex()

    @Composable
    override fun SettingsActions(host: ShellHost) = AndroidSettingsActions()

    @Composable
    override fun EasterEggPage(url: String, onClose: () -> Unit) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { ctx ->
                        android.webkit.WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            // Nothing of this device's is for a page to open; until Android 11 the default says it is.
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            webViewClient = object : android.webkit.WebViewClient() {
                                // A dead renderer closes the page instead of the app.
                                override fun onRenderProcessGone(
                                    view: android.webkit.WebView?,
                                    detail: android.webkit.RenderProcessGoneDetail?
                                ): Boolean {
                                    onClose()
                                    return true
                                }
                            }
                            AndroidProxy.forPages { loadUrl(url) }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                TextButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = 8.dp)) {
                    Text("✕", color = Color.White, fontSize = 20.sp)
                }
            }
        }
    }

    // The core answers Spotify's titles in this language; AppCompat recreates the activity in it.
    override fun applyLanguage(code: String) {
        val langCode = if (code == "system") android.content.res.Resources.getSystem().configuration.locales[0].language else code
        com.varuna.rustify.bridge.NativeEngine.setLanguageNative(langCode)
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
            if (code == "system") androidx.core.os.LocaleListCompat.getEmptyLocaleList()
            else androidx.core.os.LocaleListCompat.forLanguageTags(code)
        )
    }

    @Composable
    override fun PlatformScreen(screen: Screen, host: ShellHost) {
        val context = LocalContext.current
        val audioPlayerService = remember { AudioPlayerService.getInstance(context) }
        val playerState by audioPlayerService.shownState()
        val currentTrack = playerState.currentTrack
        when (screen) {
            is Screen.WebPlayer -> {
                com.varuna.rustify.webplayer.WebPlayerScreen(
                    onBackClick = { host.back() },
                    // Silence Rustify's own engine so two sources never overlap — but not when
                    // web mode is on, where pause() is forwarded to the page and would stop the
                    // very thing this screen is showing.
                    onEnter = {
                        if (!audioPlayerService.isWebPlayerMode) audioPlayerService.pause()
                    }
                )
            }
            is Screen.CustomDownload -> {
                com.varuna.rustify.ui.screens.CustomDownloadScreen(
                    downloads = com.varuna.rustify.ui.LocalAppServices.current.customDownloads!!,
                    onBack = { host.back() }
                )
            }
            is Screen.AudioLab -> {
                com.varuna.rustify.ui.screens.AudioLabScreen(onBack = { host.back() })
            }
            else -> Unit
        }
    }
}
