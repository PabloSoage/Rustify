package com.varuna.rustify.player

import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.varuna.rustify.webplayer.WebPlayerController

/**
 * Session player facade for the experimental web-player mode.
 *
 * The MediaSession derives the notification (and the lockscreen / Android Auto transport) from the
 * player it was given — not from [AudioPlayerService]'s own state. In web mode the audio comes from a
 * WebView while ExoPlayer sits idle, so the session used to advertise "paused" no matter what the page
 * was doing: the buttons worked, but the play/pause icon and the progress were wrong.
 *
 * [ForwardingSimpleBasePlayer] is media3's supported way to fix that: it decorates the real player and
 * lets a subclass rewrite the reported [State] and intercept commands, while [invalidateState] pushes
 * the change out so the session refreshes itself.
 *
 * Outside web mode every call falls straight through to the wrapped player, so normal playback is
 * completely untouched.
 */
@UnstableApi
class WebSessionPlayer(
    delegate: Player,
    private val isWebMode: () -> Boolean,
    /** The song the page has. Asked of the queue: the phone's own player may hold nothing at all, and then nothing was shown (6.3). */
    private val item: () -> MediaItem?
) : ForwardingSimpleBasePlayer(delegate) {

    override fun getState(): State {
        val base = super.getState()
        if (!isWebMode()) return base
        val item = item() ?: return base

        val web = WebPlayerController.state.value
        // Loading the next song it is still playing. Told otherwise, the service leaves the foreground between two songs, and
        // with the screen off Android does not let it back.
        val starting = !web.available
        // The phone's player never prepares this item, so it knows neither its length nor that it can be sought in.
        val shown = MediaItemData.Builder(item.mediaId)
            .setMediaItem(item)
            .setDurationUs(if (web.durationMs > 0) web.durationMs * 1000 else C.TIME_UNSET)
            .setIsSeekable(true)
            .build()

        return base.buildUpon()
            .setPlaylist(listOf(shown))
            .setCurrentMediaItemIndex(0)
            .setAvailableCommands(
                base.availableCommands.buildUpon().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS
                ).build()
            )
            .setPlayWhenReady(starting || web.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (starting) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlayerError(null)
            .setContentPositionMs(web.positionMs)
            .setIsLoading(starting)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (!isWebMode()) return super.handleSetPlayWhenReady(playWhenReady)
        if (playWhenReady) WebPlayerController.play() else WebPlayerController.pause()
        // No invalidateState() here: SimpleBasePlayer already invalidates once the returned future
        // completes, and calling it mid-command would re-enter the state machine. The next poll
        // (≤1s) confirms what the page actually did.
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int
    ): ListenableFuture<*> {
        if (!isWebMode()) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        // Next/previous go to Rustify's queue, not to the page's own buttons: opening a track URL
        // leaves Spotify's context holding that single song, so its skip buttons have nowhere to go.
        // The service then opens whatever comes next in the page.
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> AudioPlayerService.instance?.skipToNext()

            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> AudioPlayerService.instance?.skipToPrevious()

            else -> WebPlayerController.seekTo(positionMs)
        }
        return Futures.immediateVoidFuture()
    }

    /**
     * Re-reads the state and notifies the session. Must run on the application thread; the web state
     * poll already delivers on the main thread.
     */
    fun refresh() = invalidateState()
}
