// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/FollowedOnSpotify.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FollowedListening
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.relativeTimeSpan
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** How often it is asked while it is open and on screen, and never otherwise. */
private const val AGAIN_MS = 90_000L
/** Longer ago than the longest of songs: they stopped. */
private const val NOW_MS = 12 * 60_000L

internal fun FollowedListening.toFullTrack() = FullTrack(
    id = trackId, name = title, externalUri = "https://open.spotify.com/track/$trackId",
    artists = listOf(SimpleArtist(artistId, artist, "", null)),
    album = SimpleAlbum(
        id = albumId, name = album, externalUri = "", releaseDate = null, releaseDatePrecision = null,
        images = if (cover.isBlank()) emptyList() else listOf(SpotifyImage(cover, 640, 640)), artists = emptyList(), albumType = null,
    ),
)

/** What the people followed on Spotify play. Folded until it is wanted: only open does it ask. */
@Composable
internal fun FollowedOnSpotify(player: PlayerController, spotify: SpotifyRepository) {
    SettingsFold(stringResource(Res.string.followed)) {
        val scope = rememberCoroutineScope()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var all by remember { mutableStateOf<List<FollowedListening>?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val answer = SongInsights.asked("followed on Spotify") { CoreRequests.followedListening() }
                    failed = answer == null
                    if (answer != null) all = answer
                    delay(AGAIN_MS)
                }
            }
        }
        Hint(stringResource(Res.string.followed_hint))
        val people = all
        when {
            people == null && failed -> Hint(stringResource(Res.string.common_something_wrong))
            people == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp), color = AccentColor)
            people.isEmpty() -> Hint(stringResource(Res.string.followed_none))
            else -> people.forEach { who ->
                val now = currentTimeMillis() - who.at < NOW_MS
                Row(
                    Modifier.fillMaxWidth().clickable {
                        // What they are told of lacks how long it is, which finding its audio goes by.
                        scope.launch { player.loadPlaylist(listOf(SongInsights.asked("their song") { spotify.getTrack(who.trackId) } ?: who.toFullTrack()), 0) }
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(who.image.ifBlank { who.cover }, null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(who.name.ifBlank { who.userId }, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${who.title} · ${who.artist}", color = if (now) AccentColor else Color.LightGray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val under = listOf(who.from, if (now) stringResource(Res.string.friends_plays_now) else relativeTimeSpan(who.at)).filter { it.isNotBlank() }
                        Text(under.joinToString(" · "), color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
