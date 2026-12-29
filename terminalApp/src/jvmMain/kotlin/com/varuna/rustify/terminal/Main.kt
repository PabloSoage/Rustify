// terminalApp/src/jvmMain/kotlin/com/varuna/rustify/terminal/Main.kt
package com.varuna.rustify.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.desktop.CoreLoader
import com.varuna.rustify.desktop.MediaKeys
import com.varuna.rustify.engine.CorePlayerBackend
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.mcp.Commands
import com.varuna.rustify.mcp.McpHost
import com.varuna.rustify.mcp.Orders
import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.platform.CrashNote
import com.varuna.rustify.platform.FileStore
import com.varuna.rustify.player.DesktopPlayerController
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.DesktopAppPlatform
import com.varuna.rustify.ui.DesktopAppServices
import com.varuna.rustify.ui.DesktopLocalMusicScanner
import com.varuna.rustify.ui.SingleInstance
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.ui.downloadToFolder
import com.varuna.rustify.ui.theme.Look
import com.varuna.rustify.util.DesktopLogBook
import com.varuna.rustify.util.LinkTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.util.Locale
import kotlin.system.exitProcess

private val systemLocale: Locale = Locale.getDefault()

private const val USAGE = "rustify-tui               the player, on this terminal\n" +
    "rustify-tui --background  the player with nothing drawn, for a service; it takes the orders below\n" +
    "rustify-tui <order>       to the Rustify that is running, window or terminal:\n"

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val out = PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8)
    val version = System.getProperty("rustify.version").orEmpty()
    Commands.fromCommandLine(args.toList())?.let { exitProcess(it) }
    if ("--version" in args) return out.println("rustify-tui $version")
    val background = "--background" in args
    if (args.any { it != "--background" }) {
        out.println(USAGE + Orders.HELP.prependIndent("  "))
        exitProcess(if ("--help" in args || "-h" in args) 0 else 64)
    }
    val instance = SingleInstance.claim(AppDirs.data)
    if (instance == null && !SingleInstance.unlockable) {
        out.println("Rustify is already open. Close it, or give it orders: rustify-tui --help")
        exitProcess(1)
    }
    // Nothing else may write on the screen while it is drawn on: what does goes to the log.
    val log = PrintStream(File(AppDirs.data.apply { mkdirs() }, "terminal.log"), "UTF-8")
    CoreLoader.install()
    DesktopLogBook.install()
    CrashNote.install(AppDirs.data)
    if (!background) { System.setOut(log); System.setErr(log) }
    val failed = try {
        runBlocking { withContext(Dispatchers.Main) { run(instance, background, version) } }
    } catch (e: Throwable) {
        // Whatever it was, said: a program that only closes tells nobody what it lacks.
        e.stackTraceToString().lines().take(12).joinToString("\n")
    }
    if (failed != null) {
        // With a screen, standard error goes nowhere: see the launcher.
        val err = if (background) PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8) else out
        err.println(failed)
        if ("UnsatisfiedLinkError" in failed && System.getProperty("os.name") == "Linux") err.println("On Linux it needs libasound2 and libdbus-1-3.")
    }
    exitProcess(if (failed == null) 0 else 1)
}

private class TerminalHost(override val player: PlayerController, private val queue: QueuePlayer, private val repo: SpotifyRepository, private val open: (String) -> Boolean, private val save: (List<FullTrack>) -> Boolean) : McpHost {
    override fun repository() = repo
    override val filesDir get() = AppDirs.data
    override fun openLink(url: String) = open(url)
    override val volume get() = queue.ui.value.volume
    override fun setVolume(level: Float): Boolean { queue.setVolume(level); return true }
    override fun download(tracks: List<FullTrack>) = save(tracks)
}

/** What went wrong, for the person who started it; null when it was closed. */
private suspend fun run(instance: SingleInstance?, background: Boolean, version: String): String? {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val platform = DesktopAppPlatform(systemCountry = systemLocale.country)
    fun language(code: String) {
        Locale.setDefault(if (code == "system") systemLocale else Locale.forLanguageTag(code))
        TextsWithoutScreen.install()
    }
    language(platform.prefs().getString("app_language") ?: "system")
    Look.load(platform.prefs(), null)
    com.varuna.rustify.platform.NetworkProxy.load(platform.prefs(), System.getenv("RUSTIFY_PROXY"))
    val queue = QueuePlayer(scope, CorePlayerBackend, FileStore(File(AppDirs.data, "player"))).also { it.restore() }
    val player = DesktopPlayerController(queue, scope, platform)
    val services = DesktopAppServices(platform = platform)
    withContext(Dispatchers.IO) {
        NativeEngine.initCacheDir(AppDirs.data.absolutePath)
        NativeEngine.initSpotifyCacheDir(AppDirs.cache.absolutePath)
        NativeEngine.setLanguageNative(Locale.getDefault().language)
    }
    queue.start()
    val repo = SpotifyRepository(platform, DesktopLocalMusicScanner())
    YtmAccountSession.start(platform)
    val tui = Tui(platform, services, queue, player, repo, scope) { code -> language(code); NativeEngine.setLanguageNative(Locale.getDefault().language) }
    Orders.host = TerminalHost(player, queue, repo, { url -> LinkTarget.parse(url)?.let { tui.follow(it) } ?: false }) { services.downloadToFolder(it, platform) }
    instance?.listen(onCommand = Commands::answer) { links -> scope.launch { links.forEach { link -> LinkTarget.parse(link)?.let(tui::follow) } } }
    scope.launch { tui.spotify = runCatching { repo.restoreSession()?.success }.getOrNull() == true; if (tui.spotify) tui.again() }
    val over = CompletableDeferred<Unit>()
    // Windows gives them to a window, and there is none.
    if (!WINDOWS) scope.launch { runCatching { MediaKeys.run(queue, 0, onRaise = {}, onQuit = { over.complete(Unit); tui.quit = true }) } }

    var said: String? = null
    if (background) {
        Runtime.getRuntime().addShutdownHook(Thread { over.complete(Unit) })
        println("Rustify $version is running. rustify-tui --help says what it can be told.")
        over.await()
    } else {
        var pictures by mutableStateOf(false)
        var picture: Picture? = null
        val drawn = runOnTerminal(tui::on, { picture }, { tui.quit }, { pictures = it }) { width, height ->
            TuiScreen(tui, width, height, pictures) { picture = it }
        }
        if (!drawn) said = "This is not a terminal. For a service: rustify-tui --background"
    }
    instance?.close()
    services.close()
    withTimeoutOrNull(3_000) { queue.close(); player.awaitScrobbles() }
    scope.cancel()
    return said
}
