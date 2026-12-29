package com.varuna.rustify.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.Plugins
import androidx.compose.runtime.collectAsState
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.rememberSongInsight
import androidx.compose.ui.keepScreenOn
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The song drawn as it plays: its beats push, its loudness grows and its chords choose the colour, with chords
 * that sound close having colours that look close (the circle of fifths laid over the circle of hues). It
 * comes from what was heard of the song ([SongInsight]), not from the sound going out: the same on every
 * platform, in time whatever the delay of the headphones, and nothing measures while it draws.
 */
@Composable
internal fun Visualizer(player: PlayerController, onDismiss: () -> Unit) {
    val state by player.shownState()
    val track = state.currentTrack
    val insight = rememberSongInsight(track?.id)
    val position = rememberSmoothPosition(state.positionMs, state.isPlaying)
    // The halo, the tunnel, and then the plugins' own; a tap goes to the next.
    var shown by rememberSaveable { mutableStateOf(0) }
    val plugins = Plugins.all.collectAsState().value.filter { it.does(Plugins.VISUAL) }
    LaunchedEffect(Unit) { Plugins.ready() }
    val plugin = plugins.getOrNull(shown - 2)
    val tunnel = shown == 1
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).keepScreenOn().noRippleClickable { shown = (shown + 1) % (2 + plugins.size) }) {
            val look = remember(insight) { Look(insight ?: SongInsight()) }
            if (plugin != null) PluginPicture(plugin, look, position, insight)
            else Canvas(Modifier.fillMaxSize()) { if (tunnel) tunnel(look, position.value) else halo(look, position.value) }
            if (shown == 0) AsyncImage(
                model = track?.album?.images?.maxByOrNull { it.width ?: 0 }?.url,
                contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.align(Alignment.Center).size(COVER_DP.dp).graphicsLayer {
                    val s = 1f + 0.05f * look.push(position.value)
                    scaleX = s
                    scaleY = s
                }.clip(CircleShape),
            )
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track?.name.orEmpty(), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(track?.artists.orEmpty().joinToString(", ") { it.name }, color = Color.LightGray, fontSize = 14.sp, maxLines = 1)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.lyrics_close), tint = Color.White)
                    }
                }
                Box(Modifier.weight(1f))
                Text(
                    if (insight == null) stringResource(Res.string.visualizer_unheard) else factsOf(insight),
                    color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** [positionMs] between two of the player's reports, moving every frame while it plays. Read it when drawing. */
@Composable
internal fun rememberSmoothPosition(positionMs: Long, playing: Boolean): State<Long> {
    val shown = remember { mutableLongStateOf(positionMs) }
    LaunchedEffect(positionMs, playing) {
        shown.longValue = positionMs
        if (!playing) return@LaunchedEffect
        val start = withFrameMillis { it }
        do {
            val gone = withFrameMillis { it } - start
            shown.longValue = positionMs + gone
        } while (gone < CARRY_ON_MS)
    }
    return shown
}

/** How far the position is carried on from a report that is not followed by another. */
private const val CARRY_ON_MS = 1_500L

private const val COVER_DP = 168

/** What a moment of the song looks like. */
internal class Look(private val insight: SongInsight) {
    val wave: List<Int> = insight.wave

    /** 1 on the beat and falling after it; the first of the bar pushes more. */
    fun push(ms: Long): Float {
        val i = insight.beats.binarySearch(ms).let { if (it >= 0) it else -it - 2 }
        if (i < 0) return 0f
        val since = (ms - insight.beats[i]).toFloat()
        return exp(-since / 170f) * if (insight.beatAt(insight.beats[i]) == 0) 1f else 0.6f
    }

    /** How loud it is there, 0 to 1, without steps from one stretch to the next. */
    fun level(ms: Long): Float {
        if (wave.isEmpty() || insight.durationMs <= 0) return 0.35f
        val at = (ms.toFloat() / insight.durationMs * wave.size - 0.5f).coerceIn(0f, wave.size - 1f)
        val i = at.toInt()
        val next = wave[min(i + 1, wave.size - 1)]
        return (wave[i] + (next - wave[i]) * (at - i)) / 255f
    }

    /** The colour of the chord sounding, coming from the one before for a third of a second. */
    fun colour(ms: Long): Color {
        val i = insight.chords.indexOfLast { it[0] <= ms }
        if (i < 0) return AccentColor
        val now = of(insight.chords[i][1].toInt())
        val before = insight.chords.getOrNull(i - 1)?.let { of(it[1].toInt()) } ?: return now
        return lerp(before, now, ((ms - insight.chords[i][0]) / 330f).coerceIn(0f, 1f))
    }

    private fun of(chord: Int): Color {
        val root = SongInsight.rootOf(chord) ?: return Color(0xFF8A8A8A)
        val minor = SongInsight.isMinor(chord)
        // Fifth by fifth round the hues, a minor chord with its relative major and darker.
        val hue = (if (minor) (root + 3) % 12 else root) * 7 % 12 * 30f
        return Color.hsl(hue, 0.75f, if (minor) 0.5f else 0.62f)
    }
}

/** The whole song round its cover, what has played lit, breathing with the beat. */
internal fun DrawScope.halo(look: Look, ms: Long) {
    val push = look.push(ms)
    val level = look.level(ms)
    val colour = look.colour(ms)
    val room = min(size.width, size.height) / 2
    drawCircle(
        Brush.radialGradient(listOf(colour.copy(alpha = 0.20f + 0.25f * level), Color.Transparent), center, room * (1.1f + 0.35f * push)),
        room * (1.1f + 0.35f * push),
    )
    val inner = COVER_DP.dp.toPx() / 2 * (1.12f + 0.05f * push)
    // Rings left by the last beats, going out.
    for (n in 0..2) {
        val age = (1f - push + n).coerceAtLeast(0f) / 3f
        drawCircle(colour.copy(alpha = 0.30f * (1f - age) * level), inner + (room - inner) * age, style = Stroke(2.dp.toPx()))
    }
    val rays = 180
    val turn = ms / 60_000f * 2 * PI.toFloat()
    val far = (room - inner) * 0.55f
    for (i in 0 until rays) {
        val sample = if (look.wave.isEmpty()) 60 else look.wave[i * look.wave.size / rays]
        // A ripple that travels round, as high as the moment is loud.
        val ripple = 0.75f + 0.25f * sin(i * 0.35f + ms / 260f)
        val tall = far * (sample / 255f) * ripple * (0.45f + 0.55f * level + 0.35f * push)
        val angle = turn + i * 2 * PI.toFloat() / rays - PI.toFloat() / 2
        val way = Offset(cos(angle), sin(angle))
        drawLine(
            lerp(colour, Color.White, 0.25f * push).copy(alpha = 0.35f + 0.65f * sample / 255f),
            center + way * inner, center + way * (inner + tall.coerceAtLeast(2.dp.toPx())), 2.5.dp.toPx(), StrokeCap.Round,
        )
    }
}

/** Down the song: each ring is a stretch of what comes, in the colour it will have. */
internal fun DrawScope.tunnel(look: Look, ms: Long) {
    val push = look.push(ms)
    val room = size.maxDimension * 0.75f
    val apart = 260L
    val first = ms / apart + 1
    for (n in 26L downTo 0L) {
        val at = (first + n) * apart
        // Near 1 it is about to go by, near 0 it is far away.
        val near = 1f - (at - ms).toFloat() / (27 * apart)
        val radius = room * near.coerceIn(0f, 1f).pow(3.2f) * (1f + 0.06f * push)
        val level = look.level(at)
        val sway = Offset(sin(at / 2_300f), cos(at / 3_100f)) * ((1f - near) * size.minDimension * 0.16f)
        drawCircle(
            look.colour(at).copy(alpha = (near * near * (0.25f + 0.75f * level)).coerceIn(0f, 1f)), radius, center + sway,
            style = Stroke((1f + 16f * level * near * near + 6f * push * near).dp.toPx()),
        )
    }
}
