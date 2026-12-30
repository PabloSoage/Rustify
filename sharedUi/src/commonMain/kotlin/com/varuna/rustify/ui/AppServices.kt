// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/AppServices.kt
package com.varuna.rustify.ui

import com.varuna.rustify.ui.resources.alarm_note
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.varuna.rustify.bridge.DownloadTask
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsChain
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's features that each platform does its own way, for the shared screens (docs
 * serie-4.x/26): Android's are the objects it always had (`BpmAnalyzer` over MediaCodec,
 * `DownloadManager` over the Storage Access Framework), handed in by the app; the desktop answers
 * what it can and says, through [can], what it cannot, so a screen explains a missing feature
 * instead of losing the button.
 */
interface AppServices {
    fun can(feature: Feature): Boolean

    // Tempo, measured from the audio (Android decodes a window of the track with MediaCodec).
    /** Where the core can write a folder called [name] for whoever uses this; null while there is nowhere (the web, or no folder chosen). */
    fun writeFolder(name: String): String? = null

    /** What was written in [writeFolder] goes where they will find it. */
    suspend fun moveIn(files: List<String>): Boolean = true

    /** [sound] under the music, or alone, at [level] (0 to 1); null stops it. Where the core plays, it plays it. */
    suspend fun noise(sound: com.varuna.rustify.studio.NoiseSound?, level: Float) = com.varuna.rustify.bridge.CoreRequests.noisePlay(sound, level)

    /** Opens or ends a party on the server and says what plays; null where there is no server to hold it. */
    suspend fun party(open: Boolean?, took: List<String>, now: String?): PartyState? = null

    /** The motor of the device, once, harder when it is [strong]; null where there is none. */
    val pulse: ((strong: Boolean) -> Unit)? get() = null

    /** How hard the device is being moved, in g, some fifty times a second, for as long as it is collected; null where it does not know. */
    val motion: kotlinx.coroutines.flow.Flow<Float>? get() = null

    /** Audio tap for the audio lab screen (live PCM samples and rate); null where unavailable. */
    val audioLab: AudioLabTap? get() = null

    /** Downloads from any URL with their qualities listed; null where there is no yt-dlp to ask. */
    val customDownloads: com.varuna.rustify.audio.CustomDownloads? get() = null

    fun bpmCached(trackId: String): Float?
    fun bpmScale(trackId: String, factor: Float): Float?
    suspend fun bpmAnalyze(trackId: String, durationMs: Long): Float?

    // Downloads to the user's folder.
    val downloads: StateFlow<List<DownloadTask>>
    val activeDownloadCount: StateFlow<Int>
    fun enqueueDownload(trackId: String, trackName: String, trackArtist: String, downloadUriStr: String, track: FullTrack?)
    fun clearCompleted()
    fun cancelDownload(trackId: String)

    /** Starts again the downloads that the closing of the app cut short. */
    fun resumeDownloads() {}

    /**
     * The lyrics providers, their order and the per-song choice: the shared [LyricsChain] over this
     * platform's settings, one for the process so its caches outlive a screen.
     */
    val lyrics: LyricsChain

    /** What Settings' audio sections read and change. */
    val audioSettings: com.varuna.rustify.player.AudioSettings

    /**
     * Translates lyrics [lines], or any others, into the language [into] (Android: ML Kit, on the device).
     * Those from the one numbered [from], which is being sung, come first. [onProgress] gets partial outcomes (a model downloading, the lines done so far). Without
     * [Feature.TRANSLATION] it answers [LyricsTranslation.Failed] with [LyricsTranslation.UNAVAILABLE].
     */
    suspend fun translateLyrics(
        key: String, lines: List<String>, from: Int, into: String = translationTarget(), onProgress: (LyricsTranslation) -> Unit,
    ): LyricsTranslation

    /** The language [translateLyrics] translates into when not told another, as a language code. */
    fun translationTarget(): String

    /** A YouTube recording's video and, when separate, its audio stream; null when there is none. */
    suspend fun resolveVideo(youtubeId: String, maxQuality: Boolean): Pair<String, String?>?

    /** A Spotify Canvas: the short looping clip behind the cover art, muted. */
    @Composable
    fun CanvasVideo(url: String, fitWidth: Boolean)

    /** The playing song's video ([resolveVideo]), with its own audio in place of the player's. */
    @Composable
    fun PlayerVideo(video: Pair<String, String?>)

    /** Listening together: the dialog's, the settings' and "My devices"', which opens and enters rooms by itself. */
    val jam: com.varuna.rustify.jam.JamSession? get() = null

    /** Whether an autonomous DJ session is running (its button shows on the player). */
    @Composable
    fun djActive(): Boolean

    /** Asks the running DJ for the next mood. */
    fun djNext()

    /** The DJ's voice, one for the process (Android: TextToSpeech and the cloud voices). */
    val djVoice: com.varuna.rustify.dj.DjVoiceOutput

    /** The provider behind the DJ's "local" mode (Android: Gemini Nano, on the phone's NPU). */
    fun localDjProvider(): com.varuna.rustify.dj.DjProvider

    /** Gets the local mode's model ready while the DJ screen is open, so the first answer is not the slow one. */
    suspend fun warmUpLocalDj()

    /** The microphone, for a spoken request to the DJ; remembered by the screen that listens. */
    @Composable
    fun rememberDjListener(): com.varuna.rustify.dj.DjListener

    /** The system's accent colour, where it has one the person chose (Android 12 on). */
    fun systemAccent(): androidx.compose.ui.graphics.Color? = null

    /** Whether the app can wake with music here ([com.varuna.rustify.player.AlarmClock]). */
    fun hasAlarm(): Boolean = false

    /** Has the device ring at [at] (ms since the epoch), or not at all. */
    fun setAlarm(at: Long?) {}

    /** Whether ringing sets the volume. */
    fun alarmSetsVolume(): Boolean = false

    /** What the person should know before trusting it. */
    fun alarmNote(): org.jetbrains.compose.resources.StringResource = com.varuna.rustify.ui.resources.Res.string.alarm_note

    /** Whether [com.varuna.rustify.player.Rules] are kept here. */
    fun hasRules(): Boolean = hasAlarm()

    /** Has the device wake at [at] (ms since the epoch) for [com.varuna.rustify.player.Rules], or not at all. */
    fun wakeForRules(at: Long?) {}

    /** The outputs a rule can wait for, by name; asks for the permission first where there is one. Null where nothing tells. */
    @Composable
    fun rememberRuleDevices(): (suspend () -> List<String>)? = null

    /** Writes NFC tags; null where there is nothing to do it with. */
    @Composable
    fun rememberTagWriter(): TagWriter? = null

    /** Whether [withLocalFile] can write into this `local:` track; the web's songs are the server's, read only. */
    fun canEditTags(trackId: String): Boolean = true

    /** Runs [block] on a `local:` track's file, by a path the core opens. With [writes], what it changes stays in the song. */
    suspend fun withLocalFile(trackId: String, writes: Boolean, block: suspend (path: String) -> Unit) {
        val uri = com.varuna.rustify.bridge.TrackRef.localUriOf(trackId)
        block(uri?.let { com.varuna.rustify.ui.appFileOfUri(it) }?.fullPath ?: error("not a file here: $trackId"))
    }

    /** The platform's own part of [Lights]: devices only it can light, and the music for the core where it does not play it. */
    fun lights(choice: Lights.Choice, playing: Boolean) {}

    /** The microphone, for "what song is this?"; null where there is none. */
    @Composable
    fun rememberMicrophone(): Microphone? = null

    /** The camera reading QR codes; null where there is none to use, and then they are read from a picture. */
    val codeCamera: CodeCamera? get() = null

    /** What the DJ's settings show under the "local" mode (Android: Gemini Nano's panel). */
    @Composable
    fun LocalDjSettings()

    /**
     * The model the chat talks to (Android: Gemini Nano, on the phone), one for the process; null
     * where there is none, and the platform's shell draws the screen instead.
     */
    fun chatModel(): com.varuna.rustify.dj.ChatModel?

    /** The Travel screen's map, location and directions; MapLibre and GPS on Android, [com.varuna.rustify.travel.TileMap] elsewhere. */
    val travel: com.varuna.rustify.travel.TravelPlatform get() = com.varuna.rustify.travel.TravelPlatform.Default

    /** How this platform signs in to Google Drive for the backup; null where it cannot (no client, or the web). */
    val driveAuth: com.varuna.rustify.sync.DriveAuth? get() = null

    /** Asks for the account's last plays with the app closed too (Android); elsewhere only while it is open. */
    fun keepSpotifyPlaysInBackground(on: Boolean) {}

    /**
     * Opens the phone's own FM radio, or null where there is none. Android gives no app but the maker's the
     * tuner, so theirs is what is opened; it is the radio that still works with the network down.
     */
    fun fmRadio(): (() -> Unit)? = null

    /** Empties the player's cache, where there is one ([Feature.AUDIO_CACHE]). */
    suspend fun clearAudioCache() {}

    /** The app's own log, for the log viewer. */
    val logs: com.varuna.rustify.util.LogBook

    enum class Feature {
        BPM, DOWNLOADS, TRANSLATION, VIDEO, DJ,

        /** The DJ speaking through [djVoice]; a computer without a speech command has none. */
        DJ_VOICE,

        /** Disk cache for streaming audio (ExoPlayer SimpleCache on Android; desktop and iOS engines have none). */
        AUDIO_CACHE,

        /** Audio lab with effects and analysis (Android only; not implemented on iOS or desktop). */
        AUDIO_LAB,

        /** Cast / DLNA streaming over the local network. */
        CAST,
    }
}

/** What translating lyrics came to; see [AppServices.translateLyrics]. */
sealed class LyricsTranslation {
    data class Translated(val from: String, val lines: List<String>) : LyricsTranslation()

    /**
     * Nothing to translate: already in the target language, a language the translator cannot
     * translate, romanised text (`ja-Latn`: romaji is not what the Japanese model reads) or `und`.
     */
    data class NotNeeded(val language: String) : LyricsTranslation()
    data class Failed(val reason: String) : LyricsTranslation()

    /** Progress only: the language's model is being downloaded first (~30 MB, once). */
    data class Downloading(val language: String) : LyricsTranslation()

    companion object {
        /** [Failed.reason] when this platform has no translator. */
        const val UNAVAILABLE = "unavailable"
    }
}

val LocalAppServices = staticCompositionLocalOf<AppServices> { error("no AppServices provided") }

/**
 * Seam providing live audio samples and sample rate for the Audio Lab screen.
 * On Android, backed by AudioTap/AudioOffload.
 * On Desktop and iOS, backed by [EngineAudioLabTap].
 */
interface AudioLabTap {
    val sampleRate: Int
    fun latestSamples(n: Int): FloatArray
    fun onVisibilityChanged(visible: Boolean) {}
}
