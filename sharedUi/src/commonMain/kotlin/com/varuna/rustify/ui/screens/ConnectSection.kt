package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.devices.ConnectDevice
import com.varuna.rustify.devices.ConnectSongs
import com.varuna.rustify.devices.NativeConnectCore
import com.varuna.rustify.devices.SpotifyConnect
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.PlaybackContext
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.playPauseLabel
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.resources.stringResource

/** [SpotifyConnect] over the app's repository, for as long as [scope] lives. */
internal suspend fun startConnect(scope: CoroutineScope, platform: AppPlatform, player: PlayerController, spotify: SpotifyRepository, name: String?) {
    val songs = object : ConnectSongs {
        override suspend fun song(id: String): FullTrack? = spotify.getTrack(id).takeIf { it.id != null }

        override suspend fun list(uri: String): Pair<PlaybackContext, List<FullTrack>>? {
            val id = uri.substringAfterLast(':')
            return when {
                uri.endsWith(":collection") -> PlaybackContext(PlaybackContext.LIKED_SONGS_ID, "") to spotify.getAllLikedTracks()
                uri.startsWith("spotify:playlist:") -> PlaybackContext("playlist:$id", "") to spotify.playlistToPlay(id)
                uri.startsWith("spotify:album:") -> PlaybackContext("album:$id", "") to spotify.albumToPlay(id)
                uri.startsWith("spotify:artist:") -> PlaybackContext("artist:$id", "") to spotify.getArtistTopTracks(id, 50).items
                else -> null
            }
        }
    }
    val kind = when {
        platform.isTelevision -> "TV"
        platform.kind == AppPlatform.Kind.ANDROID || platform.kind == AppPlatform.Kind.IOS -> "SMARTPHONE"
        else -> "COMPUTER"
    }
    val connect = SpotifyConnect(scope, NativeConnectCore, platform.prefs(), player, songs, "Rustify" + name?.let { " · $it" }.orEmpty(), kind)
    connect.start()
    SpotifyConnect.here.value = connect
    try {
        awaitCancellation()
    } finally {
        SpotifyConnect.here.value = null
    }
}

/** The two switches: looking at the account's devices, and being one of them. */
@Composable
internal fun ConnectSwitches() {
    val connect = SpotifyConnect.here.collectAsState().value ?: return
    val ui by connect.ui.collectAsState()
    SettingSwitchRow(stringResource(Res.string.connect_title), stringResource(Res.string.connect_desc), ui.on, connect::setOn)
    if (ui.on) SettingSwitchRow(stringResource(Res.string.connect_receive), stringResource(Res.string.connect_receive_desc), ui.receive, connect::setReceive)
}

/** The account's devices and what plays in them. */
@Composable
internal fun ConnectDevices() {
    val connect = SpotifyConnect.here.collectAsState().value ?: return
    DisposableEffect(connect) {
        connect.watch(true)
        onDispose { connect.watch(false) }
    }
    val ui by connect.ui.collectAsState()
    if (!ui.on) return
    val others = ui.view.devices.filter { !it.me }
    when {
        ui.failed -> Hint(stringResource(Res.string.connect_failed))
        !ui.connected -> Hint(stringResource(Res.string.my_devices_connecting))
        others.isEmpty() -> Hint(stringResource(Res.string.connect_none))
    }
    others.forEach { OneConnectDevice(connect, ui, it) }
}

@Composable
private fun OneConnectDevice(connect: SpotifyConnect, ui: SpotifyConnect.Ui, device: ConnectDevice) {
    val here by LocalPlayer.current.shownState()
    val playing = ui.view.playing?.takeIf { device.active }
    Card(
        colors = CardDefaults.cardColors(containerColor = solid(0x24)), shape = rounded(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val icon = when (device.kind) {
                    "SMARTPHONE", "TABLET" -> Icons.Default.Smartphone
                    "TV", "STB", "CAST_VIDEO", "GAME_CONSOLE" -> Icons.Default.Tv
                    "COMPUTER", "CHROMEBOOK" -> Icons.Default.Computer
                    else -> Icons.Default.Speaker
                }
                Icon(icon, null, Modifier.size(22.dp), if (device.active) AccentColor else Color.Gray)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(device.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (playing != null) Text(
                        listOf(playing.title, playing.artist).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Color.Gray, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (playing != null) {
                if (playing.durationMs > 0) {
                    val position by produceState(SpotifyConnect.positionOf(ui), ui) {
                        while (!playing.paused) {
                            value = SpotifyConnect.positionOf(ui)
                            delay(500)
                        }
                    }
                    Held(position.toFloat() / playing.durationMs, ui.at) { connect.control(device.id, "seek", JsonPrimitive((it * playing.durationMs).toLong())) }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                    IconButton({ connect.control(device.id, "previous") }) { Icon(Icons.Default.SkipPrevious, stringResource(Res.string.my_devices_previous), tint = Color.White) }
                    IconButton({ connect.control(device.id, if (playing.paused) "resume" else "pause") }) {
                        Icon(if (playing.paused) Icons.Default.PlayArrow else Icons.Default.Pause, playPauseLabel(!playing.paused), Modifier.size(32.dp), Color.White)
                    }
                    IconButton({ connect.control(device.id, "next") }) { Icon(Icons.Default.SkipNext, stringResource(Res.string.my_devices_next_song), tint = Color.White) }
                }
                device.volume?.let { volume ->
                    Text(stringResource(Res.string.volume), color = Color.Gray, fontSize = 12.sp)
                    Held(volume, ui.at) { connect.control(device.id, "volume", JsonPrimitive(it)) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playing != null) OutlinedButton(connect::bringHere) { Text(stringResource(Res.string.my_devices_bring), color = Color.White) }
                else if (device.canPlay && ui.view.playing != null) OutlinedButton({ connect.passTo(device.id) }) { Text(stringResource(Res.string.connect_pass), color = Color.White) }
                if (device.canPlay && TrackRef.isSpotify(here.currentTrack?.id)) OutlinedButton({ connect.sendTo(device.id) }) { Text(stringResource(Res.string.my_devices_send), color = Color.White) }
            }
        }
    }
}

/** A slider that is the finger's while one is on it, and after that until the other device has [answered]. */
@Composable
private fun Held(value: Float, answered: Long, onChange: (Float) -> Unit) {
    var held by remember(answered) { mutableStateOf<Float?>(null) }
    Slider((held ?: value).coerceIn(0f, 1f), { held = it }, onValueChangeFinished = { held?.let(onChange) })
}
