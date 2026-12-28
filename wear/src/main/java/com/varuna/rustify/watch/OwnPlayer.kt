package com.varuna.rustify.watch

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.metrics.creditedListenMs
import com.varuna.rustify.metrics.playEventOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/** The watch's own player: the songs of [WatchMusic], with the phone anywhere. */
class PlayerService : MediaSessionService() {
    private val app get() = WatchApplication.of(this)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var session: MediaSession? = null
    private var heard: Hearing? = null

    private class Hearing(val song: PlayEvent, val startedAt: Long = System.currentTimeMillis()) {
        var listenedMs = 0L
        var position = 0L
        var at = SystemClock.elapsedRealtime()
        var ended = false
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) heard?.ended = true
                begin(item)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { heard?.ended = true; flush() }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // A file that cannot be read does not stop the run.
                if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare(); player.play() }
            }
        })
        session = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            /** The interface sends ids; where each song is, is known here. */
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(items.mapNotNull { itemOf(it.mediaId) }.toMutableList())
        }).setSessionActivity(
            android.app.PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        ).build()
        scope.launch {
            while (true) {
                delay(1_000)
                heard?.let { h ->
                    val now = SystemClock.elapsedRealtime()
                    if (player.isPlaying) h.listenedMs += creditedListenMs(player.currentPosition - h.position, now - h.at)
                    h.position = player.currentPosition
                    h.at = now
                }
            }
        }
    }

    private fun songOf(id: String): PlayEvent? = app.music.kept.value.lists.firstNotNullOfOrNull { l -> l.songs.firstOrNull { it.trackId == id } }

    private fun itemOf(id: String): MediaItem? {
        val file = app.music.fileOf(id) ?: return null
        val song = songOf(id) ?: return null
        val about = MediaMetadata.Builder().setTitle(song.trackName).setArtist(song.artistNames.joinToString(", ")).setAlbumTitle(song.albumName)
            .setArtworkUri(app.music.coverOf(id)?.let(android.net.Uri::fromFile)).build()
        return MediaItem.Builder().setMediaId(id).setUri(android.net.Uri.fromFile(file)).setMediaMetadata(about).build()
    }

    private fun begin(item: MediaItem?) {
        flush()
        heard = item?.let { songOf(it.mediaId) }?.let { Hearing(it) }
    }

    /** The play that ends, for the phone's history: by the phone's own rule of what counts. */
    private fun flush() {
        val h = heard ?: return
        heard = null
        if (h.listenedMs < 1_000) return
        playEventOf(h.song.toFullTrack(), h.startedAt, h.listenedMs, h.ended, errored = false)?.let(app.phone::played)
    }

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (session?.player?.isPlaying != true) stopSelf()
    }

    override fun onDestroy() {
        flush()
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}

/** [PlayerService] as the interface sees it. */
class OwnPlayer(private val app: Context) {
    data class Own(val song: PlayEvent, val playing: Boolean, val positionMs: Long, val at: Long, val durationMs: Long, val shuffle: Boolean, val repeat: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow<Own?>(null)
    val state: StateFlow<Own?> = _state.asStateFlow()
    private var controller: MediaController? = null
    private var askedForHeadphones = false

    private suspend fun controller(): MediaController {
        controller?.takeIf { it.isConnected }?.let { return it }
        val made = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlayerService::class.java))).buildAsync().await()
        controller = made
        made.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = show(player)
        })
        show(made)
        return made
    }

    private fun show(player: Player) {
        val id = player.currentMediaItem?.mediaId
        val song = id?.let { WatchApplication.of(app).music.kept.value.lists.firstNotNullOfOrNull { l -> l.songs.firstOrNull { s -> s.trackId == id } } }
        _state.value = song?.let {
            Own(
                it, player.isPlaying, player.currentPosition, SystemClock.elapsedRealtime(),
                player.duration.takeIf { d -> d > 0 } ?: it.durationMs, player.shuffleModeEnabled, player.repeatMode != Player.REPEAT_MODE_OFF,
            )
        }
    }

    /** What the service plays, if it was left playing. */
    fun follow() { scope.launch { runCatching { controller() } } }

    private fun with(block: (MediaController) -> Unit) { scope.launch { runCatching { block(controller()) } } }

    fun play(songs: List<PlayEvent>, from: Int, shuffle: Boolean = false) {
        if (songs.isEmpty() || !canBeHeard()) return
        with {
            it.shuffleModeEnabled = shuffle
            it.setMediaItems(songs.map { s -> MediaItem.Builder().setMediaId(s.trackId).build() }, if (shuffle) songs.indices.random() else from, 0)
            it.prepare()
            it.play()
        }
    }

    fun toggle() = with { if (it.isPlaying) it.pause() else if (canBeHeard()) { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
    fun pause() = with { it.pause() }
    fun next() = with { it.seekToNext() }
    fun previous() = with { it.seekToPrevious() }
    fun seek(ms: Long) = with { it.seekTo(ms) }

    /** In turn: in order, shuffled, repeating; as on the phone. */
    fun mode() = with {
        when {
            it.repeatMode != Player.REPEAT_MODE_OFF -> it.repeatMode = Player.REPEAT_MODE_OFF
            it.shuffleModeEnabled -> { it.shuffleModeEnabled = false; it.repeatMode = Player.REPEAT_MODE_ALL }
            else -> it.shuffleModeEnabled = true
        }
    }

    fun volume(louder: Boolean): Int {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (louder) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        return 100 * audio.getStreamVolume(AudioManager.STREAM_MUSIC) / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }

    /** Offers to connect headphones when there are none; a watch with a speaker plays by it the second time it is asked. */
    private fun canBeHeard(): Boolean {
        val outputs = app.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        if (outputs.any { it in HEADPHONES }) return true
        if (askedForHeadphones && AudioDeviceInfo.TYPE_BUILTIN_SPEAKER in outputs) return true
        askedForHeadphones = true
        runCatching {
            app.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("EXTRA_CONNECTION_ONLY", true).putExtra("EXTRA_CLOSE_ON_CONNECT", true)
                    .putExtra("android.bluetooth.devicepicker.extra.FILTER_TYPE", 1)
            )
        }
        return false
    }

    private companion object {
        val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}
