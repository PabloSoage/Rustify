package com.varuna.rustify.audio

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.ui.AppFile

/**
 * Audio backend abstraction.
 *
 * Information about a stream playable by ExoPlayer, produced by an
 * [AudioSourceProvider]. [uri] is the only thing ExoPlayer consumes; the rest is
 * advisory metadata (expiry, mime) so the engine can decide when to re-resolve.
 */
data class StreamInfo(
    val uri: String,                  // http(s):// | file:// | content://
    val expiresAtMs: Long? = null,    // googlevideo ~6h; null = unknown
    val mimeType: String? = null,     // "audio/webm", "audio/mp4"... optional
    val requiresProxy: Boolean = false, // e.g. encrypted Deezer -> custom datasource
    /** What to put in the stream cache, if anything. See [CacheHint]. */
    val cache: CacheHint? = null,
    /** How much louder than its source's reference this recording is, in dB, when known (YouTube says). */
    val loudnessDb: Double? = null
)

/**
 * What the local streaming server should store for this track, so the next play is a file read.
 *
 * Separate from [StreamInfo.uri] because they are genuinely different things and guessing one from
 * the other is how this goes wrong: yt-dlp's `uri` is a googlevideo URL that dies in six hours, and
 * an add-on's may be anything at all. A provider that wants its audio cached says so on purpose; one
 * that says nothing is not cached, which is the safe default — and Deezer is now the example of the
 * latter, because its bytes are written to the cache by the server as they play.
 *
 * @param upstreamUrl the plain `http(s)` URL the bytes actually come from.
 * @param deezerSngId set only by Deezer: the bytes arrive Blowfish-striped and are decrypted on the
 *   way into the cache, so what is stored — and what the server later serves — is ordinary audio.
 */
data class CacheHint(
    val upstreamUrl: String,
    val deezerSngId: String? = null
)

/**
 * Capabilities declared by a provider: filters the chain (only canStream providers
 * take part in resolveStreamUrl; only canDownload in downloadTo) and feeds the
 * settings UI (name, requirements, quality).
 */
data class AudioSourceCapabilities(
    val id: String,                   // stable key: "ytdlp" | "invidious" | "deezer"
    // An Android string resource, from when the settings lived in the app. The settings name a
    // source by its [id] (`sourceName` in :sharedUi's SettingsAudioSourcesSections.kt), so the
    // sources in :shared leave it 0.
    val displayNameRes: Int = 0,
    val canStream: Boolean,
    val canDownload: Boolean,
    val requiresToken: Boolean = false,
    val maxQualityKbps: Int? = null,
    /**
     * How long this provider may take to resolve, when the generic ceiling is wrong for it.
     *
     * Null means "use the chain's default". It exists because the default has to be short enough
     * that a dead provider does not hold up the fallback, and yt-dlp is genuinely not that fast: it
     * runs a Python extractor whose first invocation after a cold start is slow on its own, and it
     * does so **after** a network round trip that matched the song. Judging it by the same stopwatch
     * as "did this HTTP endpoint answer" is what produced a timeout on tracks that would have
     * resolved.
     */
    val resolveTimeoutMs: Long? = null,
    /**
     * Can this provider play a *specific* YouTube video, rather than whatever it finds for the
     * track?
     *
     * The `hint` of [AudioSourceProvider.resolveStreamUrl] is a YouTube video id — the alternative
     * the user picked — and only a provider that fetches from YouTube can honour one. Deezer and an
     * add-on cannot: they resolve from the track's own metadata, so handed a hint they return the
     * recording the user was trying to replace.
     *
     * That is not a hypothetical. It is why previewing an alternative played the current song back:
     * the chain asked every provider, the first one in the user's order could not use the hint, and
     * it answered successfully — so every candidate sounded identical. A provider that cannot honour
     * a hint is now not asked when there is one. See [AudioSourceChain.resolveStreamUrl].
     */
    val honoursYoutubeHint: Boolean = false
)

/**
 * The single contract consumed by the player ([com.varuna.rustify.player.AudioPlayerService])
 * and by downloads ([com.varuna.rustify.bridge.DownloadManager]). Decouples fetching the
 * URL/bytes from any specific backend, allowing multiple chained providers with fallback.
 *
 * The [hint] of [resolveStreamUrl] is an explicit `youtubeId` (a manually chosen
 * alternative): when provided, the YouTube provider uses it directly without re-resolving
 * from metadata (parity with `NativeEngine.resolveYouTubeId(id, hint)`).
 */
interface AudioSourceProvider {
    val capabilities: AudioSourceCapabilities

    /** Lazy bootstrap (yt-dlp init/update, Invidious health-check, Deezer token validation). Non-blocking. */
    fun initialize() {}

    /** Is it ready to serve this track right now? (valid token, healthy instance...). */
    suspend fun isAvailableFor(track: FullTrack): Boolean = capabilities.canStream

    /**
     * The CDN refused a stream this provider resolved, while its URL was still valid. Drop whatever
     * cached state could have caused it; the provider then gets one more try before the chain skips
     * it (see [StreamRefusals]). Returns false when there is nothing to drop.
     */
    suspend fun refreshAfterRefusal(): Boolean = false

    /** Resolves a playable URL/URI. Cancelable (coroutine) and respects an external timeout. */
    suspend fun resolveStreamUrl(track: FullTrack, hint: String? = null): Result<StreamInfo>

    /** Downloads to a temporary file (the caller copies it to SAF). onProgress 0..100. */
    suspend fun downloadTo(
        track: FullTrack,
        dst: AppFile,
        onProgress: (Int) -> Unit = {}
    ): Result<AppFile>
}

/**
 * Thrown by [AudioSourceChain] when ALL providers in the chain fail.
 * Carries the per-provider error list for diagnostics.
 */
class AudioSourceChainException(val errors: List<Throwable>) : Exception(
    "All audio providers failed: " + reasonsOf(errors)
) {
    /** What each one said. */
    val reasons: String get() = reasonsOf(errors)

    private companion object {
        fun reasonsOf(errors: List<Throwable>) = errors.joinToString { it.message ?: it::class.simpleName.orEmpty() }
    }
}