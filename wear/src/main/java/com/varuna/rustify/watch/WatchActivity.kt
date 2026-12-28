package com.varuna.rustify.watch

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.PagerState
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SwipeToDismissBox
import com.varuna.rustify.bridge.LyricsResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class WatchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = WatchApplication.of(this)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { app.phone.look() } }
        app.own.follow()
        // Only the notice of the songs that come and of what plays: nothing stops without it.
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent {
            MaterialTheme(colorScheme = Colors) {
                Root(onClose = ::finish)
            }
        }
    }
}

internal val Green = Color(0xFF1DB954)

/** The phone's own. */
private val Colors = ColorScheme(
    primary = Green, primaryDim = Color(0xFF17843C), primaryContainer = Color(0xFF123A20), onPrimary = Color.Black, onPrimaryContainer = Color.White,
    surfaceContainerLow = Color(0xFF1A1A1A), surfaceContainer = Color(0xFF262626), surfaceContainerHigh = Color(0xFF333333),
    onSurface = Color.White, onSurfaceVariant = Color(0xFFB3B3B3), onBackground = Color.White,
)

/** What is on the player's page, wherever it sounds. */
internal data class Sounding(
    val here: Boolean, val id: String, val title: String, val artist: String, val playing: Boolean, val loading: Boolean,
    private val positionMs: Long, private val at: Long, val durationMs: Long, val liked: Boolean?, val shuffle: Boolean, val repeat: Boolean,
    val cover: ImageBitmap?, val lyrics: LyricsResult?, val lyricsAsked: Boolean,
) {
    fun positionNow(): Long = (positionMs + if (playing && !loading) SystemClock.elapsedRealtime() - at else 0).coerceIn(0, durationMs.coerceAtLeast(0))
}

/** The page of a folder, over the ones of the start. */
internal sealed interface Place {
    data class Shelf(val id: String, val title: String) : Place
    data class Kept(val id: String) : Place
}

@Composable
private fun Root(onClose: () -> Unit) {
    val stack = remember { mutableStateListOf<Place>() }
    // Here, so that coming back from a folder is to the page it was opened from.
    val pages = rememberPagerState { 3 }
    BackHandler(stack.isNotEmpty()) { stack.removeAt(stack.lastIndex) }
    AppScaffold {
        SwipeToDismissBox(
            onDismissed = { if (stack.isEmpty()) onClose() else stack.removeAt(stack.lastIndex) },
            backgroundKey = stack.getOrNull(stack.lastIndex - 1) ?: if (stack.isEmpty()) "outside" else "start",
            contentKey = stack.lastOrNull() ?: "start",
        ) { background ->
            if (background && stack.isEmpty()) {
                Box(Modifier.fillMaxSize().background(Color.Black))
                return@SwipeToDismissBox
            }
            when (val place = stack.getOrNull(if (background) stack.lastIndex - 1 else stack.lastIndex)) {
                is Place.Shelf -> ShelfPage(place) { stack.add(it) }
                is Place.Kept -> KeptPage(place) { stack.remove(place) }
                null -> Start(pages) { stack.add(it) }
            }
        }
    }
}

@Composable
private fun Start(pages: PagerState, open: (Place) -> Unit) {
    val sounding = rememberSounding()
    HorizontalPagerScaffold(pages) {
        HorizontalPager(pages) { page ->
            when (page) {
                0 -> PlayerPage(sounding.value, sounding.both, sounding.swap, active = pages.currentPage == 0)
                1 -> LyricsPage(sounding.value)
                else -> MusicPage(open)
            }
        }
    }
}

private class Chosen(val value: Sounding?, val both: Boolean, val swap: () -> Unit)

/** The watch's player while it is the one that sounds or the phone has nothing; the phone's otherwise. [Chosen.swap] changes it by hand. */
@Composable
private fun rememberSounding(): Chosen {
    val app = WatchApplication.of(androidx.compose.ui.platform.LocalContext.current)
    val own by app.own.state.collectAsStateWithLifecycle()
    val heard by app.phone.heard.collectAsStateWithLifecycle()
    val near by app.phone.near.collectAsStateWithLifecycle()
    val cover by app.phone.cover.collectAsStateWithLifecycle()
    val lyrics by app.phone.lyrics.collectAsStateWithLifecycle()
    var byHand by remember { mutableStateOf<Boolean?>(null) }

    val phone = heard?.takeIf { near != false && it.now.id.isNotEmpty() }
    // Started here: that is what is looked at from then on.
    LaunchedEffect(own?.playing) { if (own?.playing == true) byHand = null }
    val here = own != null && (phone == null || (byHand ?: (own!!.playing || !phone.now.playing)))
    val value = if (here) own!!.let { o ->
        val image = remember(o.song.trackId) {
            app.music.coverOf(o.song.trackId)?.let { android.graphics.BitmapFactory.decodeFile(it.path)?.asImageBitmap() }
        }
        val words = remember(o.song.trackId) { app.music.lyricsOf(o.song.trackId) }
        Sounding(
            true, o.song.trackId, o.song.trackName, o.song.artistNames.joinToString(", "), o.playing, false, o.positionMs, o.at, o.durationMs,
            null, o.shuffle, o.repeat, image, words, true,
        )
    } else phone?.let { (n, at) ->
        val image = remember(cover, n.id) { cover?.takeIf { it.first == n.id }?.second?.asImageBitmap() }
        val said = lyrics?.takeIf { it.id == n.id }
        Sounding(false, n.id, n.title, n.artist, n.playing, n.loading, n.positionMs, at, n.durationMs, n.liked, n.shuffle, n.repeat, image, said?.lyrics, said != null)
    }
    return Chosen(value, own != null && phone != null) { byHand = !here }
}

/** The song's position, four times a second while it plays. */
@Composable
internal fun rememberPosition(s: Sounding?): Long {
    var position by remember(s) { mutableLongStateOf(s?.positionNow() ?: 0) }
    LaunchedEffect(s) {
        while (s?.playing == true) {
            position = s.positionNow()
            delay(250)
        }
    }
    return position
}
