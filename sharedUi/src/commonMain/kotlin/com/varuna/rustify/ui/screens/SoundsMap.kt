package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.MapSong
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SoundsMap
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.player.LibraryEar
import com.varuna.rustify.player.MapPaths
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.PlatformBackHandler
import com.varuna.rustify.ui.components.soundWord
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Each region's colour; its name is written over it, so the colour is never the only thing that tells it. */
private val COLOURS = listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF, 0xFFEB6263).map { Color(it) }

private fun colourOf(region: Int) = COLOURS[region % COLOURS.size]

private const val ALONG = 60
private const val FEWEST = 12
private const val REDRAWN_EACH = 50

/** More covers than these at once tell nothing, and cost. */
private const val COVERS = 110
private const val COVERS_DEEP = 60

/** A cover on the map, and the least and the most it is seen at. */
private val COVER = 56.dp
private val SMALLEST = 32.dp
private val WIDEST = 120.dp

/**
 * Every song listened to as a point, those that sound alike together, from above or to turn around. Into a region one goes by touching it,
 * where the points are covers, joined to those they go with; and a song that is touched gathers its own around it. A line drawn over the map plays.
 */
@Composable
internal fun SoundsMapView(player: PlayerController, modifier: Modifier = Modifier) {
    var map by remember { mutableStateOf<SoundsMap?>(null) }
    // While songs are being listened to it is drawn again now and then; each time it is another map.
    val listening by LibraryEar.progress.collectAsState()
    LaunchedEffect(listening.running, listening.done / REDRAWN_EACH) { map = SongInsights.asked("soundsMap") { CoreRequests.soundsMap() } ?: SoundsMap() }
    val drawn = map
    when {
        drawn == null -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = AccentColor) }
        drawn.songs.size < FEWEST -> Text(stringResource(Res.string.sounds_map_few, FEWEST), color = Color.LightGray, modifier = modifier.padding(16.dp))
        else -> key(drawn) { DrawnMap(drawn, player, modifier) }
    }
}

@Composable
private fun DrawnMap(map: SoundsMap, player: PlayerController, modifier: Modifier) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val scene = remember { SoundsScene(map) }
    val widest = with(LocalDensity.current) { WIDEST.toPx() }
    val finger = with(LocalDensity.current) { 32.dp.toPx() }
    val state by player.state.collectAsState()
    val here = remember(state.currentTrack?.id) { map.songs.indexOfFirst { it.song.trackId == state.currentTrack?.id }.takeIf { it >= 0 } }

    var deep by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    var drawing by remember { mutableStateOf(false) }
    var line by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var touched by remember { mutableStateOf(false) }
    var flight by remember { mutableStateOf<Job?>(null) }

    fun fly(to: MapEye) {
        flight?.cancel()
        flight = scope.launch { scene.fly(to, deep) }
    }
    fun enter(region: Int?) {
        line = emptyList()
        if (region != null) scene.open = region
        fly(scene.eyeOn(region, deep, widest))
    }
    fun choose(song: Int?) {
        if (song == chosen) return
        chosen = song
        scope.launch { scene.gather(song) }
    }
    fun back() = if (chosen != null) choose(null) else enter(null)
    // Out of a region once it is seen from afar, with the fingers too.
    val whole by remember { derivedStateOf { scene.eye.scale < 1.02f } }
    LaunchedEffect(whole, flight?.isActive) { if (whole && flight?.isActive != true) scene.open = null }
    PlatformBackHandler(enabled = chosen != null || !whole) { back() }

    LaunchedEffect(deep, touched, chosen) {
        // Turning a little by itself says that it can be turned; for a while, and not for whoever wants nothing to move.
        if (!deep || touched || chosen != null || currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        var last = withFrameNanos { it }
        val until = last + 20_000_000_000
        while (last < until) withFrameNanos { now -> if (flight?.isActive != true) scene.spin((now - last) / 1e9f * 0.12f); last = now }
    }

    fun play(songs: List<MapSong>) {
        if (songs.isEmpty()) return
        player.loadPlaylist(songs.map { it.song.toFullTrack() }, 0)
        platform.toast(Res.string.sounds_map_playing, songs.size)
    }
    val playAlong by rememberUpdatedState<(List<Pair<Float, Float>>) -> Unit> { path ->
        val songs = MapPaths.along(map.songs, path, ALONG)
        if (songs.isEmpty()) platform.toast(Res.string.sounds_map_nothing) else play(songs)
    }

    val names = map.regions.map { region -> region.words.map { soundWord(it) }.joinToString(", ") }
    val told = stringResource(Res.string.sounds_map_told, map.songs.size, names.filter { it.isNotEmpty() }.joinToString("; "))

    Column(modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(12.dp).clip(rounded(18.dp)).background(Color(0xFF101010))
                .onSizeChanged { scene.size = it }
                .semantics { contentDescription = told }
                .pointerInput(drawing) {
                    if (drawing) detectDragGestures(
                        onDragStart = { line = listOf(scene.placeOf(it)) },
                        onDragEnd = { drawing = false; playAlong(line) },
                        onDragCancel = { line = emptyList() },
                    ) { change, _ -> line = line + scene.placeOf(change.position) }
                    else detectTransformGestures { centre, pan, zoom, _ ->
                        flight?.cancel()
                        touched = true
                        if (chosen == null || deep) scene.move(pan, if (chosen == null) zoom else 1f, centre, widest)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        flight?.cancel()
                        if (chosen == null) scene.move(Offset.Zero, 2f, it, widest)
                    }) {
                        line = emptyList()
                        touched = true
                        val song = scene.songAt(it, if (scene.closeness() < 0.5f && chosen == null) finger * 2 else finger)
                        when {
                            chosen != null -> choose(song)
                            song == null -> {}
                            // From afar the finger is on a region, and close by on a song.
                            scene.closeness() < 0.5f || map.songs[song].region != (scene.open ?: map.songs[song].region) -> enter(map.songs[song].region)
                            else -> choose(song)
                        }
                    }
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Scroll || chosen != null) continue
                            val change = event.changes.first()
                            flight?.cancel()
                            scene.move(Offset.Zero, if (change.scrollDelta.y < 0) 1.2f else 1 / 1.2f, change.position, widest)
                            change.consume()
                        }
                    }
                }
        ) {
            val covers by remember { derivedStateOf { coversOf(scene, SMALLEST.value * widest / WIDEST.value) } }
            Points(scene, names, covers, line)
            covers.forEach { i -> key(i) { Cover(scene, i, middle = i == chosen, named = i != chosen && !deep && chosen?.let { i in map.songs[it].near } == true) } }
            here?.let { Here(scene, it, state.isPlaying) }
            Row(Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color(0x99101010), CircleShape), verticalAlignment = Alignment.CenterVertically) {
                if (chosen != null || !whole) IconButton({ if (chosen != null) choose(null); enter(null) }) {
                    Icon(Icons.Default.CenterFocusStrong, contentDescription = stringResource(Res.string.sounds_map_whole), tint = Color.White)
                }
                if (!deep && chosen == null) IconButton({ drawing = !drawing; line = emptyList() }) {
                    Icon(Icons.Default.Gesture, contentDescription = stringResource(Res.string.sounds_map_draw), tint = if (drawing) AccentColor else Color.White)
                }
                val other = stringResource(if (deep) Res.string.sounds_map_flat else Res.string.sounds_map_deep)
                TextButton({
                    deep = !deep
                    drawing = false
                    touched = false
                    line = emptyList()
                    fly(scene.eyeOn(scene.open, deep, widest))
                }, Modifier.semantics { contentDescription = other }) {
                    Text(if (deep) "2D" else "3D", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
        // Always as high, or the map would jump with every touch.
        Column(Modifier.fillMaxWidth().padding(bottom = 96.dp).heightIn(min = 104.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val one = chosen?.let { map.songs[it] }
            if (one != null) SongCard(one, onClose = { choose(null) }) {
                // The song, those around it and those beyond, as they are drawn.
                play(scene.around?.songs?.map { map.songs[it] } ?: listOf(one))
            } else {
                Regions(map, names, scene.open) { enter(if (it == scene.open) null else it) }
                val open = scene.open
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            drawing -> stringResource(Res.string.sounds_map_drawing)
                            open != null -> stringResource(Res.string.sounds_map_songs, map.regions[open].songs)
                            else -> stringResource(Res.string.sounds_map_desc)
                        },
                        color = Color.Gray, fontSize = 13.sp, modifier = Modifier.weight(1f),
                    )
                    if (open != null && !drawing) Button({
                        val middle = map.regions[open].at
                        play(MapPaths.around(map.songs.filter { it.region == open }, middle[0], middle[1], Int.MAX_VALUE))
                    }) { Text(stringResource(Res.string.sounds_play)) }
                }
            }
        }
    }
}

/** The songs shown by their covers: those there is room for, or those gathered. */
private fun coversOf(scene: SoundsScene, smallest: Float): List<Int> {
    val out = FloatArray(4)
    scene.around?.let { gathered -> return gathered.songs.toList().asReversed() }
    if (scene.closeness() <= 0f) return emptyList()
    val size = coverSize(scene.spacing, smallest) * 1.1f
    val wide = scene.side * scene.eye.scale
    val deep = scene.depth > 0.5f
    val shown = mutableListOf<Pair<Float, Int>>()
    for (i in scene.map.songs.indices) {
        if (scene.room(i) * wide < size || scene.open?.let { it != scene.map.songs[i].region } == true) continue
        scene.put(i, out)
        if (out[SoundsScene.X] !in -size..scene.size.width + size || out[SoundsScene.Y] !in -size..scene.size.height + size) continue
        shown += out[SoundsScene.NEAR] to i
    }
    // Turned around, the nearer ones hide those behind; from above, those with most room are the ones that stay.
    return if (deep) shown.sortedByDescending { it.first }.take(COVERS_DEEP).map { it.second }.asReversed()
    else shown.map { it.second }.sortedByDescending { scene.room(it) }.take(COVERS).sorted()
}

private fun coverSize(spacing: Float, smallest: Float) = (spacing * 0.62f).coerceIn(smallest, smallest * 1.9f)

@Composable
private fun Points(scene: SoundsScene, names: List<String>, covers: List<Int>, line: List<Pair<Float, Float>>) {
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val shown = remember(covers) { covers.toHashSet() }
    Canvas(Modifier.fillMaxSize()) {
        val out = FloatArray(4)
        val songs = scene.map.songs
        val close = scene.closeness()
        val gathered = scene.around != null
        // The ground each region stands on.
        if (!gathered) scene.map.regions.forEachIndexed { r, region ->
            scene.putRegion(r, out)
            val wide = sqrt(region.songs.toFloat()) * scene.spacing * out[SoundsScene.NEAR] * 0.75f
            if (region.songs == 0 || wide <= 0f) return@forEachIndexed
            val centre = Offset(out[SoundsScene.X], out[SoundsScene.Y])
            val strength = if (scene.open.let { it != null && it != r }) 0.14f * (1f - close) else 0.14f
            drawCircle(Brush.radialGradient(listOf(colourOf(r).copy(alpha = strength), Color.Transparent), centre, wide), wide, centre)
        }
        lines(scene, close)
        val dot = (scene.spacing * 0.5f).coerceIn(2.5.dp.toPx(), 11.dp.toPx())
        // Points of a colour, a brightness and a size go in one stroke.
        val strokes = HashMap<Int, MutableList<Offset>>()
        songs.forEachIndexed { i, song ->
            if (i in shown) return@forEachIndexed
            scene.put(i, out)
            val at = Offset(out[SoundsScene.X], out[SoundsScene.Y])
            if (at.x < -dot || at.y < -dot || at.x > size.width + dot || at.y > size.height + dot) return@forEachIndexed
            // The livelier, the brighter; and turned around, the nearer.
            val solid = out[SoundsScene.SOLID] * (if (song.energy > 0.5f) 1f else 0.65f) * (1f - scene.depth * 0.9f * (1.2f - out[SoundsScene.NEAR]).coerceIn(0f, 0.8f))
            val near = (out[SoundsScene.NEAR] * 8).roundToInt().coerceIn(1, 15)
            strokes.getOrPut(song.region * 256 + near * 16 + (solid * 15).roundToInt()) { mutableListOf() } += at
        }
        strokes.entries.sortedBy { it.key / 16 % 16 }.forEach { (kind, some) ->
            drawPoints(some, PointMode.Points, colourOf(kind / 256).copy(alpha = kind % 16 / 15f), dot * (kind / 16 % 16) / 8f, StrokeCap.Round)
        }
        if (line.size > 1) {
            val path = Path().apply {
                line.forEachIndexed { i, (x, y) ->
                    val at = scene.windowOf(x, y)
                    if (i == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
                }
            }
            drawPath(path, Color.White, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (gathered || close >= 1f) return@Canvas
        val taken = mutableListOf<Rect>()
        scene.map.regions.indices.sortedByDescending { scene.map.regions[it].songs }.forEach { r ->
            val text = measurer.measure(names[r].ifEmpty { return@forEach }, TextStyle(Color.White, 14.sp, FontWeight.Bold, textAlign = TextAlign.Center, shadow = Shadow(Color.Black, blurRadius = 6f)), maxLines = 1)
            scene.putRegion(r, out)
            val corner = Offset((out[SoundsScene.X] - text.size.width / 2).coerceIn(0f, (size.width - text.size.width).coerceAtLeast(0f)), out[SoundsScene.Y] - text.size.height / 2)
            val box = Rect(corner, Size(text.size.width.toFloat(), text.size.height.toFloat())).inflate(5.dp.toPx())
            // One name over another could not be read: the region is told below, too.
            if (taken.any { it.overlaps(box) }) return@forEach
            taken += box
            drawRoundRect(Color.Black.copy(alpha = 0.55f * (1f - close)), box.topLeft, box.size, androidx.compose.ui.geometry.CornerRadius(box.height / 2))
            drawText(text, topLeft = corner, alpha = 1f - close)
        }
    }
}

/** What goes with what: of the songs gathered, or of those in sight. */
private fun DrawScope.lines(scene: SoundsScene, close: Float) {
    val out = FloatArray(4)
    fun at(i: Int): Offset { scene.put(i, out); return Offset(out[SoundsScene.X], out[SoundsScene.Y]) }
    val gathered = scene.around
    if (gathered != null) {
        gathered.lines.sortedBy { it.first }.forEach {
            val colour = if (it.mixes) AccentColor.copy(alpha = if (it.first) 0.95f else 0.5f) else Color.White.copy(alpha = if (it.first) 0.45f else 0.16f)
            drawLine(colour, at(it.from), at(it.to), (if (it.first) 2.dp else 1.dp).toPx(), StrokeCap.Round)
        }
        return
    }
    if (close <= 0f) return
    val window = Rect(Offset.Zero, size).inflate(scene.spacing)
    val byRegion = HashMap<Int, MutableList<Offset>>()
    scene.map.songs.forEachIndexed { i, song ->
        if (scene.open?.let { it != song.region } == true) return@forEachIndexed
        val from = at(i)
        if (from !in window) return@forEachIndexed
        for (rank in 0 until minOf(2, song.near.size)) {
            val other = song.near[rank]
            // Both ways it is one line, and it stays in its region.
            if (scene.map.songs[other].region != song.region || other < i && i in scene.map.songs[other].near.take(2)) continue
            byRegion.getOrPut(song.region) { mutableListOf() }.let { it += from; it += at(other) }
        }
    }
    byRegion.forEach { (region, ends) -> drawPoints(ends, PointMode.Lines, colourOf(region).copy(alpha = 0.4f * close), 1.dp.toPx()) }
}

/** The song's cover where it is on the map; only its place changes as the map moves. */
@Composable
private fun Cover(scene: SoundsScene, i: Int, middle: Boolean, named: Boolean) {
    val song = scene.map.songs[i]
    val smallest = with(LocalDensity.current) { SMALLEST.toPx() }
    val appears = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appears.animateTo(1f, tween(220)) }
    val out = remember { FloatArray(4) }
    val shape = rounded(10.dp)
    Box(
        Modifier.size(COVER).graphicsLayer {
            scene.put(i, out)
            val gathered = scene.around
            val wide = if (gathered == null) coverSize(scene.spacing, smallest)
            else scene.side * (if (middle) 0.21f else if (gathered.slot[i] in 1..scene.map.songs[gathered.songs[0]].near.size) 0.13f else 0.085f)
            val scale = wide * out[SoundsScene.NEAR] / size.width * (0.6f + 0.4f * appears.value)
            scaleX = scale
            scaleY = scale
            translationX = out[SoundsScene.X] - size.width / 2
            translationY = out[SoundsScene.Y] - size.height / 2
            alpha = appears.value * out[SoundsScene.SOLID]
        },
    ) {
        Box(Modifier.fillMaxSize().clip(shape).background(tone(0x24)).border(1.5.dp, if (middle) Color.White else colourOf(song.region), shape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, contentDescription = null, tint = colourOf(song.region))
            coil3.compose.AsyncImage(song.song.imageUrl, contentDescription = song.song.trackName.takeIf { !named }, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (named) Text(
            song.song.trackName, color = Color.White, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            style = TextStyle(shadow = Shadow(Color.Black, blurRadius = 6f)),
            modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer { translationY = size.height + 2.dp.toPx() }.wrapContentSize(unbounded = true).requiredWidth(COVER * 1.35f),
        )
    }
}

/** Where the song that plays is. */
@Composable
private fun Here(scene: SoundsScene, song: Int, playing: Boolean) {
    // Nothing moves, and nothing is drawn again, while nothing sounds.
    val pulse = if (playing) rememberInfiniteTransition().animateFloat(0.7f, 1.3f, infiniteRepeatable(tween(1_100), RepeatMode.Reverse)) else null
    val out = remember { FloatArray(4) }
    Box(
        Modifier.size(20.dp).graphicsLayer {
            scene.put(song, out)
            translationX = out[SoundsScene.X] - size.width / 2
            translationY = out[SoundsScene.Y] - size.height / 2
            scaleX = pulse?.value ?: 1f
            scaleY = scaleX
            alpha = if (scene.around != null || scene.closeness() > 0.5f) 0f else out[SoundsScene.SOLID]
        }.border(2.dp, Color.White, CircleShape),
    )
}

/** The regions by name: whoever does not see the map goes in from here. */
@Composable
private fun Regions(map: SoundsMap, names: List<String>, open: Int?, onOpen: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        map.regions.indices.filter { map.regions[it].songs > 0 && names[it].isNotEmpty() }.sortedByDescending { map.regions[it].songs }.forEach { r ->
            val go = stringResource(Res.string.sounds_map_go, names[r])
            Row(
                Modifier.clip(CircleShape).background(if (r == open) colourOf(r).copy(alpha = 0.3f) else tone(0x1C))
                    .clickable(onClickLabel = go) { onOpen(r) }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(8.dp).background(colourOf(r), CircleShape))
                Text(names[r], color = Color.White, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SongCard(one: MapSong, onClose: () -> Unit, onPlay: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            coil3.compose.AsyncImage(one.song.imageUrl, contentDescription = null, modifier = Modifier.size(48.dp).clip(rounded(6.dp)).background(tone(0x28)))
            Column(Modifier.weight(1f)) {
                Text(one.song.trackName, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val more = listOfNotNull(
                    one.song.artistNames.joinToString(", ").ifEmpty { null }, one.bpm?.let { "${it.roundToInt()} BPM" }, one.key?.let(SongInsight::camelot),
                )
                Text(more.joinToString(" · "), color = Color.Gray, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Button(onPlay) { Text(stringResource(Res.string.sounds_play)) }
            IconButton(onClose) { Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.settings_back), tint = Color.White) }
        }
        if (one.mixes.isNotEmpty()) Text(stringResource(Res.string.sounds_map_mixes), color = AccentColor, fontSize = 12.sp)
    }
}
