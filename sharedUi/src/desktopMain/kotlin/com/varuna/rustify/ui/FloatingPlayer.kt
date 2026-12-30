// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/ui/FloatingPlayer.kt
package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.ui.text.style.TextAlign
import com.varuna.rustify.ui.components.SpotifyLikeButton
import com.varuna.rustify.ui.components.formatDuration
import com.varuna.rustify.ui.components.rememberHearts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/**
 * A small player over every other window, with the line of the lyrics being sung. Opened from the
 * tray or from Settings, and back on the next start if it was left open.
 */
object FloatingPlayer {
    private const val OPEN = "floating_open"
    private const val X = "floating_x"
    private const val Y = "floating_y"
    private const val SIZE = "floating_size"

    /** How much bigger everything is drawn, the height before that, and how many lines of the lyrics around the one sung. */
    internal enum class Size(val scale: Float, val height: Int, val before: Int, val after: Int) {
        SMALL(1f, 116, 0, 0), MEDIUM(1.25f, 140, 0, 1), LARGE(1.6f, 172, 1, 1);
        val awt get() = Dimension((420 * scale).toInt(), (height * scale).toInt())
    }

    var open by mutableStateOf(false)
        private set

    fun load(prefs: KeyValueStore) { open = prefs.getBoolean(OPEN, false) }

    fun show(prefs: KeyValueStore, on: Boolean) {
        prefs.putBoolean(OPEN, on)
        open = on
    }

    /** Where it was left, if a screen still shows that place; if not, the corner over the taskbar. */
    private fun place(prefs: KeyValueStore, size: Dimension): Point {
        val x = prefs.getFloat(X, Float.NaN)
        val y = prefs.getFloat(Y, Float.NaN)
        val screens = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val seen = !x.isNaN() && !y.isNaN() && screens.screenDevices.any { it.defaultConfiguration.bounds.contains(Rectangle(x.toInt() + 20, y.toInt() + 20, 100, 40)) }
        val room = screens.maximumWindowBounds
        return if (seen) Point(x.toInt(), y.toInt()) else Point(room.x + room.width - size.width, room.y + room.height - size.height)
    }

    /** Where a window at [now] goes when it becomes [new]: the corner nearest to one of [room]'s stays where it is, all of it inside. */
    internal fun resized(now: Rectangle, new: Dimension, room: Rectangle): Rectangle {
        val right = now.centerX > room.centerX
        val low = now.centerY > room.centerY
        val x = if (right) now.x + now.width - new.width else now.x
        val y = if (low) now.y + now.height - new.height else now.y
        return Rectangle(
            x.coerceIn(room.x, maxOf(room.x, room.x + room.width - new.width)),
            y.coerceIn(room.y, maxOf(room.y, room.y + room.height - new.height)),
            new.width, new.height,
        )
    }

    private fun ComposeWindow.resizeTo(new: Dimension) {
        if (size == new) return
        val screen = graphicsConfiguration.bounds
        val edge = toolkit.getScreenInsets(graphicsConfiguration)
        bounds = resized(bounds, new, Rectangle(screen.x + edge.left, screen.y + edge.top, screen.width - edge.left - edge.right, screen.height - edge.top - edge.bottom))
    }

    /** [content]'s locals are the main window's: this is called inside them, with the theme. */
    @Composable
    fun Show(player: PlayerController, icon: java.awt.Image?, onRaise: () -> Unit) {
        if (!open) return
        val prefs = LocalAppPlatform.current.prefs()
        var size by remember { mutableStateOf(Size.entries.getOrElse(prefs.getInt(SIZE, 0)) { Size.SMALL }) }
        var at by remember { mutableStateOf<Point?>(null) }
        LaunchedEffect(at) {
            val to = at ?: return@LaunchedEffect
            delay(500)
            prefs.putFloat(X, to.x.toFloat()); prefs.putFloat(Y, to.y.toFloat())
        }
        Window(
            // Made by hand for its type, which is what leaves it out of the taskbar and cannot be changed later.
            create = {
                ComposeWindow().apply {
                    type = java.awt.Window.Type.UTILITY
                    title = "Rustify"
                    iconImage = icon
                    isUndecorated = true
                    isTransparent = true
                    isResizable = false
                    isAlwaysOnTop = true
                    focusableWindowState = false
                    this.size = size.awt
                    location = place(prefs, size.awt)
                    addComponentListener(object : ComponentAdapter() {
                        override fun componentMoved(e: ComponentEvent) { at = location }
                    })
                    addWindowListener(object : WindowAdapter() {
                        override fun windowClosing(e: WindowEvent) = show(prefs, false)
                    })
                }
            },
            dispose = ComposeWindow::dispose,
            update = { it.resizeTo(size.awt) },
        ) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density * size.scale, density.fontScale)) {
                WindowDraggableArea {
                    val state = player.shownState()
                    val track by remember { derivedStateOf { state.value.currentTrack } }
                    Player(player, size, onRaise, onSize = {
                        size = Size.entries[(size.ordinal + 1) % Size.entries.size]
                        prefs.putInt(SIZE, size.ordinal)
                    }, onClose = { show(prefs, false) }, lines = lyrics(track))
                }
            }
        }
    }

    @Composable
    internal fun Player(player: PlayerController, size: Size, onRaise: () -> Unit, onSize: () -> Unit, onClose: () -> Unit, lines: List<LyricLine>) {
        val state = player.shownState()
        val track by remember { derivedStateOf { state.value.currentTrack } }
        val playing by remember { derivedStateOf { state.value.isPlaying } }
        val shuffle by remember { derivedStateOf { state.value.isShuffle } }
        val repeat by remember { derivedStateOf { state.value.isRepeat } }
        val seconds by remember { derivedStateOf { state.value.positionMs / 1000 } }
        val seek = remember(track?.id) { MiniSeek() }
        val sung by remember(lines) { derivedStateOf { lines.indexOfLast { it.timeMs <= state.value.positionMs } } }
        val hearts = rememberHearts()
        Column(Modifier.fillMaxSize().clip(rounded(12.dp)).background(AppBackground)) {
            Row(Modifier.weight(1f)) {
                // Edge to edge: the corner is the window's own.
                AsyncImage(
                    model = track?.effectiveCoverUrl(), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxHeight().aspectRatio(1f).background(Color.DarkGray).clickable(onClick = onRaise),
                )
                Column(Modifier.weight(1f).fillMaxHeight().padding(start = 12.dp, end = 6.dp, top = 6.dp)) {
                    Row {
                        Column(Modifier.weight(1f).padding(top = 2.dp)) {
                            Line(track?.name ?: "Rustify", Color.White, FontWeight.Bold)
                            Line(track?.artists.orEmpty().joinToString(", ") { it.name }, Color.LightGray)
                        }
                        Key(Icons.Default.AspectRatio, stringResource(Res.string.floating_size), true, tint = Color.Gray, big = 24, onClick = onSize)
                        Key(Icons.Default.Close, stringResource(Res.string.floating_close), true, tint = Color.Gray, big = 24, onClick = onClose)
                    }
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                        if (lines.isNotEmpty()) for (i in sung - size.before..sung + size.after) {
                            Text(
                                lines.getOrNull(i)?.text.orEmpty(), color = if (i == sung) AccentColor else Color.Gray, fontSize = if (i == sung) 14.sp else 12.sp,
                                lineHeight = 17.sp, fontWeight = FontWeight.Bold.takeIf { i == sung }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
                        val some = track != null
                        Key(
                            if (repeat) Icons.Default.Repeat else Icons.Default.Shuffle, stringResource(Res.string.cd_playback_mode), some,
                            tint = if (shuffle || repeat) AccentColor else Color.White, icon = 18,
                        ) { player.cyclePlaybackMode() }
                        Key(Icons.Default.SkipPrevious, stringResource(Res.string.widget_previous), some) { player.skipToPrevious() }
                        // Not an IconButton: its background would be as big as a finger, whatever its size.
                        Box(
                            Modifier.padding(horizontal = 6.dp).size(30.dp).clip(CircleShape).background(if (some) Color.White else Color.Gray)
                                .clickable(enabled = some, role = Role.Button, onClick = player::togglePlayPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                stringResource(if (playing) Res.string.tile_pause else Res.string.tile_play), Modifier.size(20.dp), Color.Black,
                            )
                        }
                        Key(Icons.Default.SkipNext, stringResource(Res.string.widget_next), some) { player.skipToNext() }
                        val whole = track?.durationMs ?: 0
                        Text(
                            if (whole > 0) formatDuration((seconds * 1000).toInt()) + " / " + formatDuration(whole) else "",
                            color = Color.Gray, fontSize = 11.sp, maxLines = 1, softWrap = false, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        )
                        track?.takeIf(hearts::canSave)?.let { SpotifyLikeButton(hearts.isSaved(it), { hearts.toggle(it) }) }
                    }
                }
            }
            MiniSeekBar(seek, { state.value.positionMs }, track?.durationMs?.toLong() ?: 0L, player::seekTo, Modifier.fillMaxWidth().height(12.dp))
        }
    }

    /** The timed lyrics of [track], or none. */
    @Composable
    private fun lyrics(track: com.varuna.rustify.bridge.FullTrack?): List<LyricLine> {
        val chain = LocalAppServices.current.lyrics
        return produceState(emptyList<LyricLine>(), track?.id) {
            value = emptyList()
            val id = track?.id ?: return@produceState
            value = try {
                chain.getLyrics(trackId = id, artist = track.artists.firstOrNull()?.name.orEmpty(), title = track.name, durationSec = track.durationMs / 1000)?.synced.orEmpty()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        }.value
    }

    @Composable
    private fun Line(text: String, color: Color, weight: FontWeight? = null) =
        Text(text, color = color, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)

    @Composable
    private fun Key(image: ImageVector, name: String, enabled: Boolean, tint: Color = Color.White, big: Int = 30, icon: Int = big - 8, onClick: () -> Unit) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(big.dp)) { Icon(image, contentDescription = name, tint = tint, modifier = Modifier.size(icon.dp)) }
    }
}
