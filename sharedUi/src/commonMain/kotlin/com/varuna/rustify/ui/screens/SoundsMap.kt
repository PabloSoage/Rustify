package com.varuna.rustify.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.MapSong
import com.varuna.rustify.bridge.SoundsMap
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.player.LibraryEar
import com.varuna.rustify.player.MapPaths
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.components.soundWord
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import org.jetbrains.compose.resources.stringResource
import kotlin.math.hypot

/** Each region's colour; its name is written over it, so the colour is never the only thing that tells it. */
private val COLOURS = listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF, 0xFFEB6263).map { Color(it) }

private const val AROUND = 40
private const val ALONG = 60
private const val FEWEST = 12
private const val CLOSEST = 12f
private const val REDRAWN_EACH = 50

/** Every song listened to as a point, those that sound alike together: a tap plays what is there, and so does a line drawn over it. */
@Composable
internal fun SoundsMapView(player: PlayerController, modifier: Modifier = Modifier) {
    val platform = LocalAppPlatform.current
    var map by remember { mutableStateOf<SoundsMap?>(null) }
    // While songs are being listened to it is drawn again now and then; each time it is another map.
    val listening by LibraryEar.progress.collectAsState()
    LaunchedEffect(listening.running, listening.done / REDRAWN_EACH) { map = SongInsights.asked("soundsMap") { CoreRequests.soundsMap() } ?: SoundsMap() }
    val drawn = map
    if (drawn == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = AccentColor) }
        return
    }
    if (drawn.songs.size < FEWEST) {
        Text(stringResource(Res.string.sounds_map_few, FEWEST), color = Color.LightGray, modifier = modifier.padding(16.dp))
        return
    }

    var size by remember { mutableStateOf(IntSize(1, 1)) }
    var scale by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    var drawing by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var chosen by remember { mutableStateOf<MapSong?>(null) }
    val playing = player.state.collectAsState().value.currentTrack?.id
    val here = remember(playing, drawn) { drawn.songs.firstOrNull { it.song.trackId == playing } }

    /** Moves and grows the map, which never leaves the window. */
    fun move(by: Offset, zoom: Float, around: Offset) {
        val to = (scale * zoom).coerceIn(1f, CLOSEST)
        val next = (shift - around) * (to / scale) + around + by
        scale = to
        shift = Offset(next.x.coerceIn(size.width * (1 - to), 0f), next.y.coerceIn(size.height * (1 - to), 0f))
    }
    fun placeOf(at: Offset) = (at.x - shift.x) / (size.width * scale) to (at.y - shift.y) / (size.height * scale)

    fun play(songs: List<MapSong>) {
        if (songs.isEmpty()) return
        player.loadPlaylist(songs.map { it.song.toFullTrack() }, 0)
        platform.toast(Res.string.sounds_map_playing, songs.size)
    }
    val playAlong by rememberUpdatedState<(List<Pair<Float, Float>>) -> Unit> { path ->
        val songs = MapPaths.along(drawn.songs, path, ALONG)
        if (songs.isEmpty()) platform.toast(Res.string.sounds_map_nothing) else play(songs)
    }

    val names = drawn.regions.map { region -> region.words.map { soundWord(it) }.joinToString(", ") }
    val told = stringResource(Res.string.sounds_map_told, drawn.songs.size, names.filter { it.isNotEmpty() }.joinToString("; "))
    val points = remember(drawn) { drawn.songs.groupBy { it.region } }
    val measurer = rememberTextMeasurer()
    val pulse by rememberInfiniteTransition().animateFloat(0.6f, 1.4f, infiniteRepeatable(tween(900), RepeatMode.Reverse))

    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF141414))) {
            Canvas(
                Modifier.fillMaxSize().padding(18.dp).onSizeChanged { size = it }
                    .semantics { contentDescription = told }
                    .pointerInput(drawing, drawn) {
                        if (drawing) detectDragGestures(
                            onDragStart = { line = listOf(placeOf(it)) },
                            onDragEnd = { drawing = false; playAlong(line) },
                            onDragCancel = { line = emptyList() },
                        ) { change, _ -> line = line + placeOf(change.position) }
                        else detectTransformGestures { centre, pan, zoom, _ -> move(pan, zoom, centre) }
                    }
                    .pointerInput(drawn) {
                        detectTapGestures(onDoubleTap = { move(Offset.Zero, if (scale > 3f) 1f / scale else 2f, it) }) {
                            line = emptyList()
                            val (x, y) = placeOf(it)
                            chosen = MapPaths.nearest(drawn.songs, x, y)
                        }
                    }
                    .pointerInput(drawn) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type != PointerEventType.Scroll) continue
                                val change = event.changes.first()
                                move(Offset.Zero, if (change.scrollDelta.y < 0) 1.2f else 1 / 1.2f, change.position)
                                change.consume()
                            }
                        }
                    }
            ) {
                fun at(x: Float, y: Float) = Offset(x * this.size.width * scale + shift.x, y * this.size.height * scale + shift.y)
                val dot = (if (drawn.songs.size > 1500) 4.dp else 7.dp).toPx() * (1f + (scale - 1f) * 0.12f)
                // The songs that would play from the one chosen.
                chosen?.let { one ->
                    val around = MapPaths.around(drawn.songs, one.x, one.y, AROUND)
                    drawPoints(around.map { at(it.x, it.y) }, PointMode.Points, Color.White.copy(alpha = 0.35f), dot * 1.9f, StrokeCap.Round)
                }
                points.forEach { (region, songs) ->
                    val colour = COLOURS[region % COLOURS.size]
                    // The livelier, the brighter.
                    songs.groupBy { it.energy > 0.5f }.forEach { (lively, some) ->
                        drawPoints(some.map { at(it.x, it.y) }, PointMode.Points, colour.copy(alpha = if (lively) 1f else 0.6f), dot, StrokeCap.Round)
                    }
                }
                chosen?.let { drawCircle(Color.White, dot, at(it.x, it.y), style = Stroke(2.dp.toPx())) }
                here?.let {
                    drawCircle(Color.White, dot * 0.7f, at(it.x, it.y))
                    drawCircle(Color.White.copy(alpha = 0.6f), dot * 1.6f * pulse, at(it.x, it.y), style = Stroke(2.dp.toPx()))
                }
                if (line.size > 1) {
                    val path = Path().apply {
                        line.forEachIndexed { i, (x, y) -> at(x, y).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
                    }
                    drawPath(path, Color.White, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                val taken = mutableListOf<androidx.compose.ui.geometry.Rect>()
                drawn.regions.zip(names).sortedByDescending { it.first.songs }.forEach { (region, name) ->
                    if (name.isEmpty()) return@forEach
                    val text = measurer.measure(name, TextStyle(Color.White, 13.sp, FontWeight.Bold), maxLines = 1)
                    val centre = at(region.x, region.y)
                    val corner = Offset(
                        (centre.x - text.size.width / 2).coerceIn(0f, (this.size.width - text.size.width).coerceAtLeast(0f)), centre.y - text.size.height / 2,
                    )
                    val box = androidx.compose.ui.geometry.Rect(corner, androidx.compose.ui.geometry.Size(text.size.width.toFloat(), text.size.height.toFloat())).inflate(4.dp.toPx())
                    // One name over another could not be read: it shows when one gets closer.
                    if (taken.any { it.overlaps(box) } || hypot(corner.x - centre.x, 0f) > this.size.width) return@forEach
                    taken += box
                    drawRoundRect(Color.Black.copy(alpha = 0.6f), box.topLeft, box.size, androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
                    drawText(text, topLeft = corner)
                }
            }
            Row(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                if (scale > 1.01f) IconButton({ scale = 1f; shift = Offset.Zero }) {
                    Icon(Icons.Default.CenterFocusStrong, contentDescription = stringResource(Res.string.sounds_map_whole), tint = Color.White)
                }
                IconButton({ drawing = !drawing; line = emptyList(); chosen = null }) {
                    Icon(Icons.Default.Gesture, contentDescription = stringResource(Res.string.sounds_map_draw), tint = if (drawing) AccentColor else Color.White)
                }
            }
        }
        val one = chosen
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 96.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (one == null) Text(
                stringResource(if (drawing) Res.string.sounds_map_drawing else Res.string.sounds_map_desc), color = Color.Gray, fontSize = 13.sp,
            ) else {
                coil3.compose.AsyncImage(one.song.imageUrl, contentDescription = null, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF282828)))
                Column(Modifier.weight(1f)) {
                    Text(one.song.trackName, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(one.song.artistNames.joinToString(", "), color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button({ play(MapPaths.around(drawn.songs, one.x, one.y, AROUND)) }) { Text(stringResource(Res.string.sounds_play)) }
            }
        }
    }
}
