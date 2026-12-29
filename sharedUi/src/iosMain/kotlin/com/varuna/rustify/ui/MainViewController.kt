// sharedUi/src/iosMain/kotlin/com/varuna/rustify/ui/MainViewController.kt
package com.varuna.rustify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import com.varuna.rustify.audio.IosAudioSources
import com.varuna.rustify.bridge.FileTreeMusicScanner
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ios.IosController
import com.varuna.rustify.jam.NativeJamCore
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.player.BrowseTree
import com.varuna.rustify.player.EnginePlayerController
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.ui.theme.RustifyTheme
import com.varuna.rustify.util.AppLinksHosts
import com.varuna.rustify.util.IosLogBook
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.mcp.Orders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import platform.UIKit.UIDevice
import platform.UIKit.UIViewController

/**
 * The links the system hands the app (`onOpenURL`), as the tokens the root routes on (`track:ID`), for
 * it to open once it is up.
 */
object IosLinks {
    private val pending = Channel<String>(Channel.UNLIMITED)
    val intents = pending.receiveAsFlow()

    /** The user's own wrapper host, if one is set; the window's prefs, once it is up. */
    var ownHost: () -> String? = { null }

    fun offer(link: String) {
        val token = runCatching { LinkTarget.tokenOf(link.trim(), listOfNotNull(ownHost()) + AppLinksHosts.verifiedHosts) }
            .onFailure { Log.w("IosLinks", "could not read a link", it) }
            .getOrNull()
        if (token == null) {
            Log.w("IosLinks", "not a link Rustify opens: ${link.take(200)}")
            return
        }
        pending.trySend(token)
    }
}

/** The Shortcuts' and Siri's orders (`Orders.swift`): what was wrong with one, or null when it is done. */
object IosOrders {
    suspend fun run(order: String, value: String?): String? = withContext(Dispatchers.Main) {
        try {
            // The app may have been opened for this.
            withTimeoutOrNull(20_000) { while (Orders.host?.repository() == null) delay(200) }
            Orders.run(listOfNotNull(order, value))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: "?"
        }
    }

    /** The song playing, to answer with. */
    fun playing(): String? = Orders.host?.player?.state?.value?.currentTrack?.let { "${it.name} – ${it.artists.joinToString { a -> a.name }}" }
}

/** The library on a car's screen (CarPlay.swift): the tree Android Auto shows. */
object IosCar {
    private val ytm = MutableStateFlow<YtMusicRepository?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** What is under [id], "root" to begin with; null while the app on the phone has not been opened yet. */
    suspend fun children(id: String): List<BrowseTree.Node>? = withContext(Dispatchers.Main) {
        withTimeoutOrNull(10_000) { while (Orders.host?.repository() == null) delay(200) }
        val host = Orders.host?.takeIf { it.repository() != null } ?: return@withContext null
        val songs = ytm.value ?: YtMusicRepository(host.filesDir).also { ytm.value = it }
        BrowseTree.children(platform ?: return@withContext null, host.player, id, songs)
    }

    fun play(id: String) {
        val player = Orders.host?.player ?: return
        scope.launch {
            if (id.startsWith("queue:")) return@launch player.playSpecificTrackInQueue(id.removePrefix("queue:"))
            BrowseTree.contextOf(id)?.let { (tracks, at) -> player.loadPlaylist(tracks, at) }
        }
    }

    internal var platform: AppPlatform? = null
}

/**
 * The phone's app on iOS, the same [RustifyApp] the phone and the desktop draw. The Swift side makes
 * [controller], and keeps what is plain Swift over it: the audio session and the lock screen.
 */
fun MainViewController(controller: IosController): UIViewController = ComposeUIViewController {
    val platform = remember {
        IosLogBook.install()
        IosFolders.restore()
        IosAppPlatform(controller.secrets).also { app ->
            IosCar.platform = app
            IosFolders.seedDefaults(app.prefs())
            IosLinks.ownHost = { app.prefs().getString("rustify_wrapper_host")?.trim()?.takeIf { it.isNotEmpty() } }
            coil3.SingletonImageLoader.setSafe {
                newRustifyImageLoader(coil3.PlatformContext.INSTANCE, app.cacheDir, app.prefs())
            }
        }
    }
    val player = remember {
        EnginePlayerController(
            controller.player,
            controller.scope,
            platform,
            sources = IosAudioSources.install(platform.prefs()),
            output = IosOutput.name,
            refreshOutput = { IosOutput.refresh() },
        )
    }
    val jam = remember {
        JamSession(controller.scope, NativeJamCore, com.varuna.rustify.player.RoomPlayer { player }, platform.prefs(), UIDevice.currentDevice.name)
    }
    val services = remember {
        // While the DJ speaks the music goes down to about a fifth, as on the phone, and back.
        var volumeBeforeVoice = 1f
        IosAppServices(platform, jam, onVoice = { speaking ->
            if (speaking) {
                volumeBeforeVoice = controller.player.ui.value.volume
                controller.setVolume(volumeBeforeVoice * 0.22f)
            } else {
                controller.setVolume(volumeBeforeVoice)
            }
        })
    }
    // The language picked in Settings ("system" = the phone's), the phone's `app_language`.
    var language by remember {
        val code = platform.prefs().getString("app_language") ?: IosLocale.SYSTEM
        IosLocale.install(code)
        mutableStateOf(code)
    }
    val shell = remember {
        IosAppShell(onLanguage = { code ->
            IosLocale.apply(code)
            NativeEngine.setLanguageNative(IosLocale.languageCode)
            language = code
        })
    }
    val ready by controller.ready.collectAsState()

    CompositionLocalProvider(
        LocalAppPlatform provides platform,
        LocalAppServices provides services,
        LocalPlayer provides player,
    ) {
        // The repository the screens read, created once the core knows its folders.
        val repo = remember(ready) {
            if (ready) SpotifyRepository(platform, FileTreeMusicScanner(::scaledCover, IosFolders::folderOf)) else null
        }
        key(language) {
            RememberStringEnvironment()
            RustifyTheme {
                Box {
                    if (repo != null) RustifyApp(spotifyRepo = repo, shell = shell, intentFlow = IosLinks.intents)
                    Toasts(platform.toasts, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }
}
