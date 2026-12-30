// desktopApp/src/jvmMain/kotlin/com/varuna/rustify/desktop/Main.kt
package com.varuna.rustify.desktop

import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.ui.theme.RustifyTheme
import com.varuna.rustify.engine.CorePlayerBackend
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.jam.NativeJamCore
import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.platform.FileStore
import com.varuna.rustify.platform.DesktopStores
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.defaultLanguage
import com.varuna.rustify.ui.DesktopLinks
import com.varuna.rustify.ui.DesktopSettings
import com.varuna.rustify.ui.DesktopTray
import com.varuna.rustify.ui.DropHere
import com.varuna.rustify.ui.SingleInstance
import com.varuna.rustify.ui.downloadToFolder
import com.varuna.rustify.ui.UrlScheme
import java.io.File
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

// The computer's locale, before Settings' language replaces the JVM's default.
private val systemLocale: java.util.Locale = java.util.Locale.getDefault()

private fun applyLocale(code: String) {
    java.util.Locale.setDefault(if (code == "system") systemLocale else java.util.Locale.forLanguageTag(code))
}

// The app itself, started by the MCP relay when it was not running: its own process, not holding the
// agent's pipes, outliving the relay. Only from an installed launcher; a Gradle run has none.
private fun launchDetached() {
    val launcher = System.getProperty("jpackage.app-path") ?: return
    ProcessBuilder(launcher)
        .redirectInput(ProcessBuilder.Redirect.from(File(if (System.getProperty("os.name").startsWith("Windows")) "NUL" else "/dev/null")))
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
}

/** What the MCP tools act on: the window's own player and repository (docs serie-4.x/34). */
private class DesktopMcpHost(
    override val player: com.varuna.rustify.player.PlayerController,
    private val queuePlayer: QueuePlayer,
) : com.varuna.rustify.mcp.McpHost {
    val repo = java.util.concurrent.atomic.AtomicReference<com.varuna.rustify.bridge.SpotifyRepository?>(null)
    override fun repository() = repo.get()
    override val filesDir: java.io.File get() = AppDirs.data
    override fun openLink(url: String): Boolean = DesktopLinks.offer(url).also { if (it) DesktopLinks.raise() }
    override val volume: Float get() = queuePlayer.ui.value.volume
    override fun setVolume(level: Float): Boolean {
        queuePlayer.setVolume(level)
        return true
    }

    /** Once the window has its services. */
    @Volatile var downloads: ((List<com.varuna.rustify.bridge.FullTrack>) -> Boolean)? = null
    override fun download(tracks: List<com.varuna.rustify.bridge.FullTrack>) = downloads?.invoke(tracks) == true
}

fun main(args: Array<String>) {
    // `--mcp`: the stdio relay an AI agent starts (docs serie-4.x/34). It talks to the Rustify already
    // running — starting it if need be — and loads neither the core nor a window of its own.
    if ("--mcp" in args) {
        com.varuna.rustify.mcp.StdioBridge(AppDirs.data, launchApp = ::launchDetached)
            .run(System.`in`.bufferedReader(Charsets.UTF_8), java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, Charsets.UTF_8))
        exitProcess(0)
    }

    // `rustify pause`, `rustify search …`: an order to the one that is open, answered here.
    com.varuna.rustify.mcp.Commands.fromCommandLine(args.toList())?.let { exitProcess(it) }

    // One Rustify per data folder. A second launch (the browser opening a rustify:// link, a link on
    // the command line) hands its arguments to the first and leaves, before loading anything.
    val instance = SingleInstance.claim(AppDirs.data)
    if (instance == null && !SingleInstance.unlockable) {
        val forwarded = SingleInstance.forward(AppDirs.data, args.toList())
        if (!forwarded) System.err.println("Rustify is already running for ${AppDirs.data} and did not answer.")
        exitProcess(if (forwarded) 0 else 1)
    }

    // Before anything names NativeEngine: on the desktop the library is not on java.library.path.
    CoreLoader.install()
    // The name and the icon in Windows 11's media overlay, which otherwise says "Unknown app". They go
    // in the registry, so only for an installed copy: a portable one leaves nothing behind.
    val installed = !AppDirs.portable && System.getProperty("jpackage.app-path") != null
    if (installed && System.getProperty("os.name").orEmpty().startsWith("Windows")) {
        val iconFile = File(AppDirs.data, "app_icon.png")
        runCatching {
            if (!iconFile.isFile || iconFile.length() == 0L) {
                object {}.javaClass.classLoader.getResourceAsStream("rustify.png")?.use { input ->
                    iconFile.parentFile?.mkdirs()
                    iconFile.outputStream().use { input.copyTo(it) }
                }
            }
        }
        com.varuna.rustify.engine.WindowStyle.registerAppIdentity(
            aumid = "com.varuna.rustify",
            displayName = "Rustify",
            iconPath = iconFile.takeIf { it.isFile }?.absolutePath,
        )
    }
    // The log viewer's buffer, from the first line on.
    com.varuna.rustify.util.DesktopLogBook.install()
    com.varuna.rustify.platform.CrashNote.install(AppDirs.data)
    // The macOS title bar in dark, as Windows' (WindowStyle): AWT reads it before the first window.
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    com.varuna.rustify.ui.DesktopSettings.chooseCard(DesktopStores.named(com.varuna.rustify.ui.AppPlatform.SETTINGS))
    // Before anything is asked of the network.
    com.varuna.rustify.platform.NetworkProxy.load(com.varuna.rustify.ui.DesktopAppPlatform(systemCountry = "").prefs(), System.getenv("RUSTIFY_PROXY"))

    coil3.SingletonImageLoader.setSafe {
        com.varuna.rustify.ui.newRustifyImageLoader(
            coil3.PlatformContext.INSTANCE,
            AppDirs.cache,
            DesktopStores.named(com.varuna.rustify.ui.AppPlatform.SETTINGS),
        )
    }

    // The links this launch was for, and the ones later launches and macOS hand over, in the
    // phone's `intentFlow`: the root opens them once it is up (DesktopLinks).
    DesktopLinks.installSystemHandlers()
    args.forEach { DesktopLinks.offer(it) }
    instance?.let {
        runCatching {
            it.listen(onCommand = com.varuna.rustify.mcp.Commands::answer) { forwarded ->
                forwarded.forEach { link -> DesktopLinks.offer(link) }
                DesktopLinks.raise()
            }
        }.onFailure { e -> Log.w("Main", "a second launch will not reach this one", e) }
    }
    // rustify:// for this user where the installer could not register it (Windows, Linux).
    thread(name = "rustify-url-scheme", isDaemon = true) { UrlScheme.registerIfNeeded() }

    application {
        val scope = rememberCoroutineScope()
        // What the shared screens (docs serie-4.x/26) take from the platform: the phone has these
        // over Android; here they are over the desktop's folders, preferences and the core's engine.
        val appPlatform = remember {
            com.varuna.rustify.ui.DesktopAppPlatform(systemCountry = systemLocale.country).also { DesktopLinks.toasts = it }
        }
        val player = remember {
            val backend = com.varuna.rustify.player.SpotifyWindow(CorePlayerBackend, scope, appPlatform.prefs())
            com.varuna.rustify.player.SpotifyWindow.current = backend
            QueuePlayer(scope, backend, FileStore(File(AppDirs.data, "player"))).also { it.restore() }
        }
        val controller = remember { com.varuna.rustify.player.DesktopPlayerController(player, scope, appPlatform) }
        // AI agents' tools over the same player (off until Settings turns the endpoint on).
        val mcpHost = remember {
            DesktopMcpHost(controller, player).also { host ->
                com.varuna.rustify.mcp.Orders.host = host
                com.varuna.rustify.mcp.DesktopMcp.install(AppDirs.data) {
                    com.varuna.rustify.mcp.rustifyMcpServer(host, appPlatform.appVersion)
                }
            }
        }

        // The language picked in Settings ("system" = the computer's), the phone's `app_language`.
        // Applied as the JVM's default locale, which is what Compose's resources read; the window's
        // content is recomposed under it, as Android recreates the activity.
        var language by remember {
            mutableStateOf(appPlatform.prefs().getString("app_language") ?: "system").also { applyLocale(it.value) }
        }
        val quitRef = remember { java.util.concurrent.atomic.AtomicReference<() -> Unit>({}) }
        val shell = remember {
            com.varuna.rustify.ui.DesktopAppShell(
                onLanguage = { code ->
                    applyLocale(code)
                    NativeEngine.setLanguageNative(defaultLanguage())
                    language = code
                },
                onQuit = { quitRef.get().invoke() },
            )
        }

        // The computer's name is what the others in a Jam see, unless one is set in the Jam tab. From
        // the environment, not InetAddress.getLocalHost(): that can wait on a reverse DNS lookup, and
        // this runs on the UI thread.
        val jam = remember {
            val host = System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME")
            JamSession(scope, NativeJamCore, com.varuna.rustify.player.RoomPlayer { controller }, DesktopStores.named(null), host?.takeIf { it.isNotBlank() } ?: "Rustify desktop")
        }
        val appServices = remember {
            // While the DJ speaks the music goes down to about a fifth, as on the phone, and back.
            com.varuna.rustify.ui.DesktopAppServices(platform = appPlatform, onVoice = { speaking ->
                player.setFade(if (speaking) 0.22f else 1f)
            }, jam = jam).also { services -> mcpHost.downloads = { services.downloadToFolder(it, appPlatform) } }
        }

        // Size, place and maximised as the last run left them (WindowMemory).
        val savedWindow = remember { WindowMemory.load() }
        val windowState = rememberWindowState(
            placement = savedWindow.placement,
            position = savedWindow.position,
            size = savedWindow.size,
        )
        // Hidden, not closed, when closing keeps the music playing: the tray brings it back.
        val traySupported = remember { DesktopSettings.traySupported }
        // Started with the system and told to wait in the tray, unless it was for a link.
        var windowVisible by remember { mutableStateOf(!(traySupported && com.varuna.rustify.ui.StartWithSystem.HIDDEN in args && args.size == 1)) }

        // Closing waits, briefly, for the last listen to be stored and scrobbled and the Jam room to
        // be told: launched and then exited, all three were lost.
        fun quit() {
            runCatching { WindowMemory.save(windowState) }
            // The next launch is the first again.
            instance?.close()
            com.varuna.rustify.mcp.DesktopMcp.stop()
            // The DJ's model server is a child process: it goes with the window.
            appServices.close()
            runBlocking {
                withTimeoutOrNull(3_000) {
                    com.varuna.rustify.ui.Lights.stop()
                    jam.leaveNow()
                    player.close()
                    controller.awaitScrobbles()
                }
            }
            exitApplication()
        }
        quitRef.set(::quit)

        // The screens wait for the core's start-up: restoring the Spotify session before the client
        // knows its cache folder would work, and then forget what it learned.
        var ready by remember { mutableStateOf(false) }
        // Opened to be watched starting, and closed again (tools/desktop/class-archive.sh).
        System.getProperty("rustify.archive")?.toLongOrNull()?.let { seconds ->
            LaunchedEffect(seconds) {
                delay(seconds * 1000)
                exitApplication()
            }
        }
        LaunchedEffect(Unit) {
            // The same start-up the Android app does, with the desktop's folders.
            NativeEngine.initCacheDir(AppDirs.data.absolutePath)
            NativeEngine.initSpotifyCacheDir(AppDirs.cache.absolutePath)
            NativeEngine.setLanguageNative(defaultLanguage())
            player.start()
            ready = true
            // The alarm, for as long as Rustify is open. By the clock and not one long wait: a computer
            // that slept wakes up late, and an alarm more than a few minutes old is not one any more.
            launch {
                val prefs = appPlatform.prefs()
                val alarms = com.varuna.rustify.player.AlarmClock
                alarms.set(prefs, appServices, alarms.load(prefs))
                while (true) {
                    delay(5_000)
                    val late = System.currentTimeMillis() - (appServices.alarmAt.value ?: continue)
                    if (late < 0) continue
                    val alarm = alarms.alarm
                    alarms.again(prefs, appServices)
                    if (late < 5 * 60_000) alarms.ring(controller, alarm)
                }
            }
            // And the rules, the same way. What the music goes to is asked only while a rule waits for it.
            launch {
                val prefs = appPlatform.prefs()
                val rules = com.varuna.rustify.player.Rules
                rules.set(prefs, appServices, rules.load(prefs))
                val outputs = com.varuna.rustify.player.DesktopOutput
                var before: String? = null
                while (true) {
                    delay(5_000)
                    try {
                        if ((appServices.rulesAt.value ?: Long.MAX_VALUE) <= System.currentTimeMillis()) rules.wake(prefs, appServices, controller)
                        if (rules.list.none { it.on && it.device != null }) { before = null; continue }
                        outputs.refresh()
                        val now = outputs.name.value ?: continue
                        if (before != null && now != before) rules.connected(prefs, controller, now)
                        before = now
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.varuna.rustify.platform.Log.w("Rules", "a rule could not be done", e)
                    }
                }
            }
            com.varuna.rustify.mcp.DesktopMcp.apply(appPlatform.prefs().getBoolean(com.varuna.rustify.mcp.DesktopMcp.ENABLED, false))
        }

        // Closing quits, as it always did, unless Settings says to keep playing (and there is a tray
        // to come back from).
        fun closeRequested() {
            if (traySupported && appPlatform.prefs().getBoolean(DesktopSettings.CLOSE_TO_TRAY, false)) {
                runCatching { WindowMemory.save(windowState) }
                windowVisible = false
            } else {
                quit()
            }
        }

        // The phone's launcher icon, in the title bar, the taskbar and the tray.
        val icon = androidx.compose.ui.res.painterResource("rustify.png")

        // The phone's widget, as a tray icon (docs serie-4.x/27 §2.11), in the interface's language.
        if (traySupported) {
            key(language) {
                DesktopTray(icon = icon, player = controller, onShow = DesktopLinks::raise, onFloat = { com.varuna.rustify.ui.FloatingPlayer.run { show(appPlatform.prefs(), !open) } }, onQuit = ::quit)
            }
        }

        remember { com.varuna.rustify.ui.FloatingPlayer.load(appPlatform.prefs()) }
        val floatingIcon = remember { runCatching { javax.imageio.ImageIO.read(object {}.javaClass.classLoader.getResource("rustify.png")) }.getOrNull() }
        // The small player takes the big one's place, which waits in the tray and comes back when the small one is closed,
        // unless it was not there before. Without a tray both stay. At start both are shown, as they were left.
        LaunchedEffect(Unit) {
            var hidden = false
            snapshotFlow { com.varuna.rustify.ui.FloatingPlayer.open }.drop(1).collect { small ->
                if (small && traySupported && windowVisible) {
                    runCatching { WindowMemory.save(windowState) }
                    hidden = true
                    windowVisible = false
                } else if (!small && hidden) {
                    hidden = false
                    if (!windowVisible) DesktopLinks.raise()
                }
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            com.varuna.rustify.ui.LocalAppPlatform provides appPlatform,
            com.varuna.rustify.ui.LocalAppServices provides appServices,
        ) {
            key(language) { RustifyTheme { com.varuna.rustify.ui.FloatingPlayer.Show(controller, floatingIcon, DesktopLinks::raise) } }
        }

        // The keys that work with the window hidden, if Settings has them on.
        LaunchedEffect(ready) {
            if (!ready) return@LaunchedEffect
            launch { com.varuna.rustify.engine.GlobalShortcuts.apply(appPlatform.prefs()) }
            com.varuna.rustify.engine.GlobalShortcuts.pressed.collect { action ->
                val louder = { by: Float -> player.setVolume((player.ui.value.volume + by).coerceIn(0f, 1f)) }
                when (action) {
                    com.varuna.rustify.engine.GlobalShortcuts.Action.PLAY -> controller.togglePlayPause()
                    com.varuna.rustify.engine.GlobalShortcuts.Action.NEXT -> controller.skipToNext()
                    com.varuna.rustify.engine.GlobalShortcuts.Action.PREVIOUS -> controller.skipToPrevious()
                    com.varuna.rustify.engine.GlobalShortcuts.Action.LOUDER -> louder(0.05f)
                    com.varuna.rustify.engine.GlobalShortcuts.Action.QUIETER -> louder(-0.05f)
                    com.varuna.rustify.engine.GlobalShortcuts.Action.LIKE -> controller.state.value.currentTrack?.let { track ->
                        val saved = com.varuna.rustify.bridge.TrackFavorites
                        // Only ever adds: pressed twice by mistake, nothing is lost.
                        if (saved.canSave(track) && !saved.isSaved(AppDirs.data, track)) saved.toggle(AppDirs.data, track)
                    }
                    com.varuna.rustify.engine.GlobalShortcuts.Action.SHOW -> DesktopLinks.raise()
                }
            }
        }

        // In the tray, or minimised, the music goes on and nobody sees the covers.
        LaunchedEffect(Unit) {
            snapshotFlow { windowVisible && !windowState.isMinimized }.collectLatest { seen ->
                if (seen) return@collectLatest
                delay(10_000)
                coil3.SingletonImageLoader.get(coil3.PlatformContext.INSTANCE).memoryCache?.clear()
                System.gc()
                runCatching { com.varuna.rustify.bridge.CoreRequests.giveMemoryBack() }
            }
        }

        val shortcuts = remember { Shortcuts(controller, { player.ui.value.volume }, player::setVolume) { com.varuna.rustify.ui.theme.Look.setSize(appPlatform.prefs(), it) } }
        Window(
            onCloseRequest = ::closeRequested,
            title = "Rustify",
            icon = icon,
            state = windowState,
            visible = windowVisible,
            onPreviewKeyEvent = shortcuts::handleFirst,
            onKeyEvent = shortcuts::handle,
        ) {
            // Narrower or shorter than this and the tablet layout gives way to the phone's.
            LaunchedEffect(Unit) {
                val least = java.awt.Dimension(
                    WindowMemory.MIN_SIZE.width.value.toInt(),
                    WindowMemory.MIN_SIZE.height.value.toInt(),
                )
                // Told before the window has its own size, Java gives it this one, and it would be the one remembered.
                withTimeoutOrNull(2_000) { while (window.width < least.width || window.height < least.height) delay(20) }
                window.minimumSize = least
            }
            // Kept as the user leaves it, a moment after they stop moving it.
            LaunchedEffect(windowState) {
                snapshotFlow { listOf(windowState.placement, windowState.position, windowState.size, windowState.isMinimized) }
                    .collectLatest {
                        delay(500)
                        runCatching { WindowMemory.save(windowState) }
                    }
            }
            // Up and in front: a second launch, a link, the tray, the Dock, the media overlay.
            LaunchedEffect(Unit) {
                DesktopLinks.raiseRequests.collect {
                    windowVisible = true
                    window.isVisible = true
                    windowState.isMinimized = false
                    window.toFront()
                    // Windows keeps a window from taking the foreground on its own; a moment on top
                    // is what lets it come up over the browser that opened the link.
                    window.isAlwaysOnTop = true
                    window.isAlwaysOnTop = false
                    window.requestFocus()
                }
            }
            // The window's native handle is what Windows attaches the media overlay to.
            val handle = window.windowHandle
            LaunchedEffect(handle) {
                snapshotFlow { com.varuna.rustify.ui.theme.Look.top ?: com.varuna.rustify.ui.theme.AppBackground }.collect {
                    com.varuna.rustify.engine.WindowStyle.frame(handle, it.toArgb())
                }
            }
            LaunchedEffect(Unit) {
                com.varuna.rustify.ui.TaskbarProgress.load(appPlatform.prefs())
                launch { snapshotFlow { com.varuna.rustify.ui.TaskbarProgress.on }.collect { com.varuna.rustify.ui.TaskbarProgress.show(window, controller.state.value) } }
                controller.state.collect { com.varuna.rustify.ui.TaskbarProgress.show(window, it) }
            }
            LaunchedEffect(handle) {
                MediaKeys.run(
                    player = player,
                    windowHandle = handle,
                    onRaise = DesktopLinks::raise,
                    onQuit = ::quit,
                )
            }
            androidx.compose.runtime.CompositionLocalProvider(
                com.varuna.rustify.ui.LocalAppPlatform provides appPlatform,
                com.varuna.rustify.ui.LocalAppServices provides appServices,
                com.varuna.rustify.player.LocalPlayer provides controller,
            ) {
                // The repository the phone's screens read, created once the core knows its folders.
                val repo = remember(ready) {
                    if (ready) com.varuna.rustify.bridge.SpotifyRepository(appPlatform, com.varuna.rustify.ui.DesktopLocalMusicScanner()) else null
                }
                androidx.compose.runtime.SideEffect { mcpHost.repo.set(repo) }
                androidx.compose.runtime.key(language) {
                    com.varuna.rustify.ui.RememberStringEnvironment()
                    RustifyTheme {
                        androidx.compose.foundation.layout.Box {
                            // The phone's app, as the tablet lays it out (docs serie-4.x/26).
                            if (repo != null) {
                                com.varuna.rustify.ui.RustifyApp(
                                    spotifyRepo = repo,
                                    shell = shell,
                                    intentFlow = DesktopLinks.intents,
                                )
                            }
                            if (repo != null) DropHere(repo, controller)
                            com.varuna.rustify.ui.Toasts(appPlatform.toasts, androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
    }
}
