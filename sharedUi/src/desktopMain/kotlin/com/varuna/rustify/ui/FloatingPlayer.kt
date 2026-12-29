// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/ui/FloatingPlayer.kt
package com.varuna.rustify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
    private enum class Size(val scale: Float, val height: Int, val before: Int, val after: Int) {
        SMALL(1f, 112, 0, 0), MEDIUM(1.25f, 156, 0, 1), LARGE(1.6f, 206, 1, 2);
        val awt get() = Dimension((400 * scale).toInt(), (height * scale).toInt())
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

    /** Growing in a corner does not put half of it outside. */
    private fun ComposeWindow.resizeTo(new: Dimension) {
        if (size == new) return
        val screen = graphicsConfiguration.bounds
        val edge = toolkit.getScreenInsets(graphicsConfiguration)
        setBounds(
            x.coerceIn(screen.x + edge.left, maxOf(screen.x + edge.left, screen.x + screen.width - edge.right - new.width)),
            y.coerceIn(screen.y + edge.top, maxOf(screen.y + edge.top, screen.y + screen.height - edge.bottom - new.height)),
            new.width, new.height,
        )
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
                    Player(player, size, onRaise, onSize = {
                        size = Size.entries[(size.ordinal + 1) % Size.entries.size]
                        prefs.putInt(SIZE, size.ordinal)
                    }) { show(prefs, false) }
                }
            }
        }
    }

    @Composable
    private fun Player(player: PlayerController, size: Size, onRaise: () -> Unit, onSize: () -> Unit, onClose: () -> Unit) {
        val state = player.shownState()
        val track by remember { derivedStateOf { state.value.currentTrack } }
        val playing by remember { derivedStateOf { state.value.isPlaying } }
        val seek = remember(track?.id) { MiniSeek() }
        val lines = lyrics(track)
        val sung by remember(lines) { derivedStateOf { lines.indexOfLast { it.timeMs <= state.value.positionMs } } }
        // Its own rows for the lyrics, when it is big enough and the song has them; without them the cover takes the room.
        val apart = size != Size.SMALL && lines.isNotEmpty()
        Column(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(AppBackground)) {
            Row(Modifier.then(if (apart) Modifier.height(92.dp) else Modifier.weight(1f)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = track?.effectiveCoverUrl(), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxHeight().aspectRatio(1f).clip(RoundedCornerShape(6.dp)).background(Color.DarkGray).clickable(onClick = onRaise),
                )
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    val keys = @Composable {
                        Key(Icons.Default.SkipPrevious, stringResource(Res.string.widget_previous), track != null) { player.skipToPrevious() }
                        Key(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, stringResource(if (playing) Res.string.tile_pause else Res.string.tile_play), track != null) { player.togglePlayPause() }
                        Key(Icons.Default.SkipNext, stringResource(Res.string.widget_next), track != null) { player.skipToNext() }
                        Key(Icons.Default.AspectRatio, stringResource(Res.string.floating_size), true, onSize)
                        Key(Icons.Default.Close, stringResource(Res.string.floating_close), true, onClose)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Line(track?.name ?: "Rustify", Color.White, FontWeight.Bold)
                            Line(track?.artists.orEmpty().joinToString(", ") { it.name }, Color.LightGray)
                        }
                        if (size == Size.SMALL) keys()
                    }
                    // The names have the whole width where there is height for the buttons under them.
                    if (size != Size.SMALL) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { keys() }
                    if (!apart) Text(lines.getOrNull(sung)?.text.orEmpty(), color = AccentColor, fontSize = 13.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(32.dp).padding(top = 2.dp))
                }
            }
            if (apart) Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                for (i in sung - size.before..sung + size.after) {
                    Text(
                        lines.getOrNull(i)?.text.orEmpty(), color = if (i == sung) AccentColor else Color.Gray, fontSize = if (i == sung) 16.sp else 13.sp,
                        lineHeight = 19.sp, fontWeight = FontWeight.Bold.takeIf { i == sung }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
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
    private fun Key(icon: ImageVector, name: String, enabled: Boolean, onClick: () -> Unit) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(28.dp)) { Icon(icon, contentDescription = name, tint = Color.White, modifier = Modifier.size(20.dp)) }
    }
}
