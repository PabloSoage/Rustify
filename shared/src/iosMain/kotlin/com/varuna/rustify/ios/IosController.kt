// shared/src/iosMain/kotlin/com/varuna/rustify/ios/IosController.kt
package com.varuna.rustify.ios

import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.engine.CorePlayerBackend
import com.varuna.rustify.engine.PlayerUi
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.platform.NetworkProxy
import com.varuna.rustify.platform.RememberedSecrets
import com.varuna.rustify.platform.SecretKeyValueStore
import com.varuna.rustify.platform.SecretStorage
import com.varuna.rustify.platform.UserDefaultsStore
import com.varuna.rustify.platform.defaultLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSUserDefaults

/**
 * What the Swift app talks to: one object, callbacks instead of coroutines, plain types.
 *
 * Swift cannot collect a Flow or call a suspend function without a wrapper, and the app does not need
 * either — it needs to play, to pause, and "tell me when the player changes". All
 * of it runs on the main queue ([MainScope]); the core calls themselves hop to an IO thread inside
 * [NativeEngine].
 *
 * [keychain] is implemented in Swift, and [everySecret] reads all it holds at once, or nothing when it cannot be read
 * yet: the Spotify cookie and token go there, the rest of the session stays in `NSUserDefaults` (see `SecretKeyValueStore`).
 */
class IosController(keychain: SecretStorage, everySecret: () -> Map<String, String>?) {
    val secrets: SecretStorage = RememberedSecrets(keychain, everySecret)

    /** What everything on the main queue runs in; the interface's player and Jam run in it too. */
    val scope = MainScope()

    /** The player, which the shared interface drives and Swift's lock screen and session watch. */
    val player = QueuePlayer(scope, CorePlayerBackend, UserDefaultsStore()).also { it.restore() }

    private val _ready = MutableStateFlow(false)

    /** True once the core knows its folders: restoring a session before that would forget what it learned. */
    val ready: StateFlow<Boolean> = _ready

    /** Call once at launch with the app's Application Support and Caches folders. */
    fun start(dataDir: String, cacheDir: String) {
        // Before anything is asked of the network. The store of the app's settings, as `IosAppPlatform` opens it.
        NetworkProxy.load(SecretKeyValueStore(SecretKeyValueStore.SETTINGS_SECRETS, secrets, UserDefaultsStore(NSUserDefaults(suiteName = "com.varuna.rustify.rustify_settings"))))
        // Read while the core starts: the first screen asks for them on the main queue.
        scope.launch(Dispatchers.IO) { secrets.secretFor("") }
        scope.launch {
            NativeEngine.initCacheDir(dataDir)
            NativeEngine.initSpotifyCacheDir(cacheDir)
            // Memory only, but off the main queue as it always was here.
            val language = defaultLanguage()
            withContext(Dispatchers.IO) { NativeEngine.setLanguageNative(language) }
            player.start()
            _ready.value = true
        }
    }

    fun togglePause() = player.togglePause()

    /** Plays if paused; for the lock screen's play button and the end of an interruption. */
    fun play() = player.play()

    /** Pauses if playing; for the lock screen's pause button, an interruption or unplugged headphones. */
    fun pause() = player.pause()

    /** After an interruption, or the media server restarting: the output they stopped stays stopped. */
    fun reopenOutput() = player.reopenOutput()

    /** Whether the player is playing now, for callers that ask rather than [observe]. */
    val isPlaying: Boolean get() = player.ui.value.playing

    fun next() = player.next()

    fun previous() = player.previous()

    fun seek(positionMs: Long) = player.seek(positionMs)

    fun setVolume(volume: Float) = player.setVolume(volume)

    /** [onChange] with the player's state now and on every change. Cancel the job to stop. */
    fun observe(onChange: (PlayerUi) -> Unit): Job = player.observe(onChange)

    fun close() {
        player.shutdown()
        scope.cancel()
    }
}
