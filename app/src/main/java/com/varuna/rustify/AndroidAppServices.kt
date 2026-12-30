package com.varuna.rustify

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.varuna.rustify.audio.BpmAnalyzer
import com.varuna.rustify.audio.YouTubeVideoResolver
import com.varuna.rustify.bridge.DownloadManager
import com.varuna.rustify.bridge.DownloadTask
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsChain
import com.varuna.rustify.bridge.LyricsRepository
import com.varuna.rustify.bridge.LyricsTranslator
import com.varuna.rustify.dj.DjAutoController
import com.varuna.rustify.player.AudioPlayerService
import com.varuna.rustify.player.Jam
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.ui.LyricsTranslation
import com.varuna.rustify.ui.screens.CanvasVideoPlayer
import com.varuna.rustify.ui.screens.YouTubeVideoPlayer
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.StateFlow

/** [AppServices] over the objects the phone always had; everything is available here. */
class AndroidAppServices(context: Context) : AppServices {
    private val app = context.applicationContext

    override fun can(feature: AppServices.Feature): Boolean = true

    private val noise by lazy { com.varuna.rustify.audio.NoiseLoop(app) }
    override suspend fun noise(sound: com.varuna.rustify.studio.NoiseSound?, level: Float) = noise.play(sound, level)

    override val pulse: ((Boolean) -> Unit)? by lazy {
        @Suppress("DEPRECATION") // VibratorManager is Android 12's.
        val motor = app.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        motor?.takeIf { it.hasVibrator() }?.let { vibrator ->
            { strong: Boolean ->
                val effect = if (android.os.Build.VERSION.SDK_INT >= 26) android.os.VibrationEffect.createOneShot(if (strong) 38 else 22, if (vibrator.hasAmplitudeControl()) (if (strong) 230 else 110) else android.os.VibrationEffect.DEFAULT_AMPLITUDE) else null
                @Suppress("DEPRECATION")
                if (effect != null) vibrator.vibrate(effect) else vibrator.vibrate(if (strong) 38L else 22L)
            }
        }
    }

    override val motion: kotlinx.coroutines.flow.Flow<Float>? by lazy {
        val sensors = app.getSystemService(Context.SENSOR_SERVICE) as? android.hardware.SensorManager
        val one = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
        one?.let {
            kotlinx.coroutines.flow.callbackFlow {
                val listener = object : android.hardware.SensorEventListener {
                    override fun onSensorChanged(event: android.hardware.SensorEvent) {
                        val (x, y, z) = event.values
                        trySend(kotlin.math.sqrt(x * x + y * y + z * z) / android.hardware.SensorManager.GRAVITY_EARTH)
                    }
                    override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
                }
                sensors.registerListener(listener, it, 20_000)
                awaitClose { sensors.unregisterListener(listener) }
            }
        }
    }

    override fun systemAccent(): androidx.compose.ui.graphics.Color? =
        if (android.os.Build.VERSION.SDK_INT >= 31) androidx.compose.ui.graphics.Color(app.getColor(android.R.color.system_accent1_200)) else null

    private val deviceLights by lazy { com.varuna.rustify.player.DeviceLights(app) }
    override fun lights(choice: com.varuna.rustify.ui.Lights.Choice, playing: Boolean) = deviceLights.show(choice, playing)

    override suspend fun withLocalFile(trackId: String, writes: Boolean, block: suspend (path: String) -> Unit) =
        com.varuna.rustify.bridge.LocalFiles.with(app, trackId, writes, block)

    private val downloadFolder: String?
        get() = app.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).getString("download_directory", null)?.takeIf { it.isNotBlank() }

    // The core writes files, and the user's folder is not one: they are made here first.
    override fun writeFolder(name: String): String? =
        downloadFolder?.let { java.io.File(app.cacheDir, "cut/$name").also { dir -> dir.deleteRecursively() }.path }

    override suspend fun moveIn(files: List<String>): Boolean = withContext(Dispatchers.IO) {
        val from = files.map { java.io.File(it) }
        val moved = runCatching {
            val tree = checkNotNull(DocumentFile.fromTreeUri(app, checkNotNull(downloadFolder).toUri()))
            val name = checkNotNull(from.first().parentFile).name
            val into = checkNotNull(tree.findFile(name)?.takeIf { it.isDirectory } ?: tree.createDirectory(name))
            for (file in from) {
                val out = checkNotNull(into.createFile("audio/flac", file.name))
                checkNotNull(app.contentResolver.openOutputStream(out.uri)).use { to -> file.inputStream().use { it.copyTo(to) } }
                file.delete()
            }
        }.onFailure { android.util.Log.w("AndroidAppServices", "the songs could not be put in the folder", it) }
        from.firstOrNull()?.parentFile?.deleteRecursively()
        moved.isSuccess
    }

    override fun hasAlarm() = true
    override fun alarmSetsVolume() = true
    override fun setAlarm(at: Long?) = com.varuna.rustify.player.AlarmReceiver.schedule(app, at)

    override fun wakeForRules(at: Long?) = com.varuna.rustify.player.RuleReceiver.schedule(app, at)

    @Composable
    override fun rememberRuleDevices() = com.varuna.rustify.player.rememberBluetoothDevices()

    @Composable
    override fun rememberTagWriter() = rememberAndroidTagWriter()

    override fun fmRadio(): (() -> Unit)? = FmRadio.launcher(app)?.let { intent -> { app.startActivity(intent) } }

    override val audioLab: com.varuna.rustify.ui.AudioLabTap = object : com.varuna.rustify.ui.AudioLabTap {
        override val sampleRate: Int
            get() = com.varuna.rustify.player.AudioTap.sampleRate

        override fun latestSamples(n: Int): FloatArray =
            com.varuna.rustify.player.AudioTap.latest(n)

        override fun onVisibilityChanged(visible: Boolean) {
            com.varuna.rustify.player.AudioOffload.labOpen = visible
            com.varuna.rustify.player.AudioTap.listening = visible
            AudioPlayerService.getInstance(app).applyAudioOffload()
        }
    }

    override val customDownloads: com.varuna.rustify.audio.CustomDownloads = com.varuna.rustify.audio.AndroidCustomDownloads(app)

    override val travel: com.varuna.rustify.travel.TravelPlatform = com.varuna.rustify.travel.AndroidTravelPlatform(app)

    override val driveAuth: com.varuna.rustify.sync.DriveAuth = com.varuna.rustify.sync.AndroidDriveAuth(app)

    override fun keepSpotifyPlaysInBackground(on: Boolean) = com.varuna.rustify.metrics.SpotifyPlaysJob.schedule(app, on)

    override fun bpmCached(trackId: String): Float? = BpmAnalyzer.cached(app, trackId)
    override fun bpmScale(trackId: String, factor: Float): Float? = BpmAnalyzer.scale(app, trackId, factor)
    override suspend fun bpmAnalyze(trackId: String, durationMs: Long): Float? =
        BpmAnalyzer.analyze(app, trackId, durationMs)

    override val downloads: StateFlow<List<DownloadTask>> get() = DownloadManager.downloads(app)
    override val activeDownloadCount: StateFlow<Int> get() = DownloadManager.active(app)

    override fun enqueueDownload(trackId: String, trackName: String, trackArtist: String, downloadUriStr: String, track: FullTrack?) =
        DownloadManager.enqueue(app, com.varuna.rustify.bridge.DownloadOrder(trackId, trackName, trackArtist, downloadUriStr, track))

    override fun clearCompleted() = DownloadManager.clearEnded(app)
    override fun cancelDownload(trackId: String) = DownloadManager.cancel(app, trackId)
    override fun resumeDownloads() = DownloadManager.resume(app)

    override val lyrics: LyricsChain get() = LyricsRepository.chain(app)

    override val audioSettings = com.varuna.rustify.player.AndroidAudioSettings(app)

    override suspend fun translateLyrics(key: String, lines: List<String>, from: Int, onProgress: (LyricsTranslation) -> Unit): LyricsTranslation =
        LyricsTranslator.translate(key, lines, from = from, onProgress = onProgress)

    override fun translationTarget(): String = LyricsTranslator.targetLanguage()

    override suspend fun resolveVideo(youtubeId: String, maxQuality: Boolean): Pair<String, String?>? =
        YouTubeVideoResolver.resolve(youtubeId, maxQuality)

    @Composable
    override fun CanvasVideo(url: String, fitWidth: Boolean) = CanvasVideoPlayer(url, fitWidth)

    @Composable
    override fun PlayerVideo(video: Pair<String, String?>) {
        YouTubeVideoPlayer(video, AudioPlayerService.getInstance(app))
    }

    override val jam: com.varuna.rustify.jam.JamSession = Jam.of(app)

    @Composable
    override fun djActive(): Boolean = DjAutoController.state.collectAsState().value != null

    override fun djNext() = DjAutoController.next()

    override val djVoice: com.varuna.rustify.dj.DjVoiceOutput = com.varuna.rustify.dj.AndroidDjVoice(app)

    override fun localDjProvider(): com.varuna.rustify.dj.DjProvider = com.varuna.rustify.dj.LocalDjProvider()

    // Gemini Nano, loaded while the user is still choosing: 12.5 s cold against 6.9 s warm, measured on
    // a POCO F8 Ultra.
    override suspend fun warmUpLocalDj() {
        com.varuna.rustify.dj.OnDeviceModel.init(app)
        if (com.varuna.rustify.dj.OnDeviceModel.refresh() == com.varuna.rustify.dj.OnDeviceModel.Status.READY) {
            com.varuna.rustify.dj.OnDeviceModel.warmup()
        }
    }

    @Composable
    override fun rememberDjListener(): com.varuna.rustify.dj.DjListener = com.varuna.rustify.dj.rememberAndroidDjListener()

    override val codeCamera: com.varuna.rustify.ui.CodeCamera? =
        if (app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) { { text, refused, modifier -> AndroidCodeCamera(text, refused, modifier) } } else null

    @Composable
    override fun rememberMicrophone(): com.varuna.rustify.ui.Microphone = rememberAndroidMicrophone()

    @Composable
    override fun LocalDjSettings() = com.varuna.rustify.ui.screens.NanoModelPanel()

    // Gemini Nano, the same model the DJ's local mode uses.
    private val chat by lazy { com.varuna.rustify.dj.NanoChatModel(app) }
    override fun chatModel(): com.varuna.rustify.dj.ChatModel = chat

    override suspend fun clearAudioCache() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        // Through the player, which has it open: its folder pulled from under it would leave it reading what is not there.
        val cache = com.varuna.rustify.player.AudioPlayerService.getCache(app)
        cache.keys.toList().forEach(cache::removeResource)
        listOf("noise", "tools", "cut", "WebView").forEach { java.io.File(app.cacheDir, it).deleteRecursively() }
    }

    override val logs: com.varuna.rustify.util.LogBook get() = com.varuna.rustify.util.LogCapture
}
