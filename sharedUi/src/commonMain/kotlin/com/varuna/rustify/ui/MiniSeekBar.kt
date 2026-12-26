package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Where the seek bar of one song is being taken. A new one per song. */
@Stable
class MiniSeek {
    /** Under the finger or the mouse, in milliseconds; null when nobody is dragging. */
    var dragMs by mutableStateOf<Long?>(null)
        internal set

    /** Let go here, and the player has not said so yet: drawn meanwhile, or the bar would jump back. */
    internal var askedMs by mutableStateOf<Long?>(null)
}

/** How long the bar waits for the player to reach where it was sent. */
private const val SEEK_SETTLES_MS = 3_000L

/** How near the player has to say it is for the bar to follow it again. */
private const val SEEK_NEAR_MS = 1_500L

/**
 * The miniplayer's seek bar. The mouse seeks with a click or a drag. A finger seeks by dragging: its
 * tap still opens the player, since the bar is thinner than a finger and a jump nobody asked for is
 * worse than none.
 *
 * What moves is read while drawing, as in the rest of the miniplayer: the clock lays nothing out.
 */
@Composable
internal fun MiniSeekBar(
    seek: MiniSeek,
    positionMs: () -> Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val position by rememberUpdatedState(positionMs)
    val seekTo by rememberUpdatedState(onSeek)
    fun go(ms: Long) {
        seek.askedMs = ms
        seekTo(ms)
    }

    val asked = seek.askedMs
    LaunchedEffect(seek, asked) {
        if (asked == null) return@LaunchedEffect
        withTimeoutOrNull(SEEK_SETTLES_MS) { snapshotFlow { position() }.first { abs(it - asked) < SEEK_NEAR_MS } }
        seek.askedMs = null
    }

    val gestures = if (durationMs <= 0) Modifier else Modifier
        .pointerInput(seek, durationMs) {
            fun at(x: Float) = seekTargetMs(x, size.width, durationMs)
            awaitEachGesture {
                val down = awaitFirstDown()
                val start = if (down.type == PointerType.Mouse) {
                    down.consume()
                    down
                } else {
                    awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        ?: return@awaitEachGesture
                }
                try {
                    seek.dragMs = at(start.position.x)
                    val finished = horizontalDrag(start.id) {
                        seek.dragMs = at(it.position.x)
                        it.consume()
                    }
                    if (finished) seek.dragMs?.let(::go)
                } finally {
                    seek.dragMs = null
                }
            }
        }
        .semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(position().toFloat().coerceIn(0f, durationMs.toFloat()), 0f..durationMs.toFloat())
            setProgress { go(it.toLong().coerceIn(0L, durationMs)); true }
        }

    Canvas(modifier.then(gestures)) {
        val dragging = seek.dragMs != null
        val shown = seek.dragMs ?: seek.askedMs ?: position()
        val x = if (durationMs > 0) size.width * (shown.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val thick = (if (dragging) 4.dp else 3.dp).toPx()
        val round = CornerRadius(thick / 2)
        drawRoundRect(Color.Gray.copy(alpha = 0.3f), size = Size(size.width, thick), cornerRadius = round)
        drawRoundRect(AccentColor, size = Size(x, thick), cornerRadius = round)
        if (dragging) {
            val r = 6.dp.toPx()
            drawCircle(Color.White, r, Offset(x.coerceIn(r, (size.width - r).coerceAtLeast(r)), r))
        }
    }
}

/** The place in the song [x] pixels along a bar [width] wide. */
internal fun seekTargetMs(x: Float, width: Int, durationMs: Long): Long =
    if (width <= 0) 0L else ((x / width).coerceIn(0f, 1f).toDouble() * durationMs).toLong()
