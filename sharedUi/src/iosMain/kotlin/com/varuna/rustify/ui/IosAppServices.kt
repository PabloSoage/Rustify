// sharedUi/src/iosMain/kotlin/com/varuna/rustify/ui/IosAppServices.kt
package com.varuna.rustify.ui

import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_async
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UIImpactFeedbackGenerator
import platform.Foundation.NSOperationQueue
import platform.CoreMotion.CMMotionManager
import kotlinx.cinterop.useContents
import kotlinx.coroutines.channels.awaitClose
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import com.varuna.rustify.audio.IosAudioSources
import com.varuna.rustify.bridge.DownloadTask
import com.varuna.rustify.bridge.EngineDownloads
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalFileLyrics
import com.varuna.rustify.bridge.LyricsChain
import com.varuna.rustify.dj.ChatModel
import com.varuna.rustify.dj.DjAutoController
import com.varuna.rustify.dj.DjListener
import com.varuna.rustify.dj.DjProvider
import com.varuna.rustify.dj.DjVoiceOutput
import com.varuna.rustify.dj.HeuristicDjProvider
import com.varuna.rustify.dj.IosDjListener
import com.varuna.rustify.dj.IosDjVoice
import com.varuna.rustify.engine.CorePlayerBackend
import com.varuna.rustify.engine.StreamResolver
import com.varuna.rustify.platform.UserDefaultsStore
import com.varuna.rustify.player.AudioSettings
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.feature_not_on_platform
import com.varuna.rustify.ui.screens.JamSection
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.util.IosLogBook
import com.varuna.rustify.util.LogBook
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.currentRoute
import platform.Foundation.NSUserDefaults

/** The output the system plays through now, which AutoEq keeps its profile under. */
object IosOutput {
    private val _name = MutableStateFlow<String?>(null)
    val name: StateFlow<String?> = _name

    fun refresh() {
        val port = AVAudioSession.sharedInstance().currentRoute.outputs.firstOrNull() as? AVAudioSessionPortDescription
        _name.value = port?.portName
    }
}

private class IosAudioSettings(platform: AppPlatform) : AudioSettings(platform.prefs()) {
    override suspend fun refreshOutput() = IosOutput.refresh()

    override fun currentOutput(): Output? = IosOutput.name.value?.let { Output(it, it) }
}

/**
 * [AppServices] on iOS. Lyrics, the DJ and the audio settings are the shared ones; the DJ speaks with
 * the system's voice, and with no model on the phone its "local" mode is the heuristic. What is not
 * here ([can] says so, and the screens with it): a model on the phone, so the chat and the translation ask the service set for the DJ. Downloads stop if
 * the system suspends the app, which only keeps playing audio in the background.
 */
class IosAppServices(
    private val platform: AppPlatform,
    private val jam: JamSession,
    onVoice: (speaking: Boolean) -> Unit,
) : AppServices {
    override val pulse: ((Boolean) -> Unit)? by lazy {
        val light = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleLight)
        val hard = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleHeavy);
        { strong: Boolean -> dispatch_async(dispatch_get_main_queue()) { (if (strong) hard else light).impactOccurred() } }
    }

    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
    override val motion: kotlinx.coroutines.flow.Flow<Float>? by lazy {
        val manager = CMMotionManager()
        if (!manager.accelerometerAvailable) null else kotlinx.coroutines.flow.callbackFlow {
            manager.accelerometerUpdateInterval = 0.02
            manager.startAccelerometerUpdatesToQueue(NSOperationQueue()) { data, _ ->
                data?.acceleration?.useContents { trySend(kotlin.math.sqrt(x * x + y * y + z * z).toFloat()) }
            }
            awaitClose { manager.stopAccelerometerUpdates() }
        }
    }

    override fun can(feature: AppServices.Feature): Boolean = when (feature) {
        AppServices.Feature.DJ, AppServices.Feature.DJ_VOICE, AppServices.Feature.DOWNLOADS, AppServices.Feature.VIDEO, AppServices.Feature.BPM, AppServices.Feature.TRANSLATION, AppServices.Feature.AUDIO_LAB -> true
        else -> false
    }

    override val audioLab: AudioLabTap = EngineAudioLabTap()

    private val bpm by lazy { com.varuna.rustify.bridge.EngineBpm(platform.filesDir) }

    override fun bpmCached(trackId: String): Float? = bpm.cached(trackId)
    override fun bpmScale(trackId: String, factor: Float): Float? = bpm.scale(trackId, factor)
    override suspend fun bpmAnalyze(trackId: String, durationMs: Long): Float? = bpm.analyze(trackId)

    // The player's sources, so the file is the recording that plays. Made here, on the main queue.
    override fun writeFolder(name: String): String? =
        platform.prefs().getString("download_directory")?.let(IosFolders::folderOf)?.child(name)?.fullPath

    private val downloader = EngineDownloads(
        platform,
        StreamResolver(CorePlayerBackend, IosAudioSources.install(platform.prefs())),
        IosFolders::folderOf,
    )

    override val downloads: StateFlow<List<DownloadTask>> get() = downloader.downloads
    override val activeDownloadCount: StateFlow<Int> get() = downloader.activeDownloadCount

    // downloadUriStr is the folder from Settings (download_directory): a kept folder, or the Documents.
    override fun enqueueDownload(trackId: String, trackName: String, trackArtist: String, downloadUriStr: String, track: FullTrack?) =
        downloader.enqueue(trackId, trackName, trackArtist, downloadUriStr, track)

    override fun clearCompleted() = downloader.clearCompleted()
    override fun cancelDownload(trackId: String) = downloader.cancel(trackId)
    override fun resumeDownloads() { downloader.resume() }

    // Defaults of its own: the per-song choice is a map that grows with the library.
    override val lyrics: LyricsChain by lazy {
        LyricsChain(
            UserDefaultsStore(NSUserDefaults(suiteName = "com.varuna.rustify.lyrics")),
            readLocal = { LocalFileLyrics.read(it) },
        )
    }

    override val audioSettings: AudioSettings = IosAudioSettings(platform)

    private val chat = com.varuna.rustify.dj.DjServiceChatModel(platform, device = "this phone")
    private val translator = ModelLyricsTranslator(client = { chat.client() })

    override suspend fun translateLyrics(key: String, lines: List<String>, from: Int, onProgress: (LyricsTranslation) -> Unit): LyricsTranslation =
        translator.translate(key, lines, translationTarget(), from, onProgress)

    override fun translationTarget(): String = IosLocale.languageCode

    override suspend fun resolveVideo(youtubeId: String, maxQuality: Boolean): Pair<String, String?>? =
        com.varuna.rustify.bridge.resolveVideoFromCore(youtubeId)

    @Composable
    override fun CanvasVideo(url: String, fitWidth: Boolean) = IosCanvasVideo(url, fitWidth)

    @Composable
    override fun PlayerVideo(video: Pair<String, String?>) = IosPlayerVideo(video.first)

    @Composable
    override fun JamDialog(onDismiss: () -> Unit) {
        androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
            androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
                JamSection(jam)
            }
        }
    }

    @Composable
    override fun inJam(): Boolean = jam.ui.collectAsState().value.role != JamSession.Role.NONE

    override val jamRoom: com.varuna.rustify.jam.JamRoom get() = jam

    @Composable
    override fun djActive(): Boolean = DjAutoController.state.collectAsState().value != null

    override fun djNext() = DjAutoController.next()

    override val djVoice: DjVoiceOutput = IosDjVoice(platform, onVoice)

    override fun localDjProvider(): DjProvider = HeuristicDjProvider()

    override suspend fun warmUpLocalDj() = Unit

    @Composable
    override fun rememberMicrophone(): Microphone? = remember { IosMicrophone() }

    @Composable
    override fun rememberDjListener(): DjListener = remember { IosDjListener() }

    @Composable
    override fun LocalDjSettings() {
        Text(stringResource(Res.string.feature_not_on_platform), color = androidx.compose.ui.graphics.Color.Gray)
    }

    override fun chatModel(): ChatModel = chat

    override val logs: LogBook get() = IosLogBook

    override val travel: com.varuna.rustify.travel.TravelPlatform get() = com.varuna.rustify.travel.IosTravelPlatform

    // Only with the OAuth client the build was given (generateDriveClient); without it, no Drive section.
    override val driveAuth: com.varuna.rustify.sync.DriveAuth? =
        com.varuna.rustify.sync.IosDriveAuth(platform).takeIf { it.isConfigured(com.varuna.rustify.sync.DriveAuth.BROWSER) }
}

/** No speech recognition here yet: the DJ screen says so when the microphone is pressed. */
private object NoMicrophone : DjListener {
    override fun isAvailable(): Boolean = false
    override fun listen(languageTag: String, onResult: (String) -> Unit, onError: () -> Unit) = onError()
    override fun stop() = Unit
}
