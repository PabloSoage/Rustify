package com.varuna.rustify.watch

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay

/** How far the crown turns for one step of the volume. */
private const val CROWN_STEP = 60f

@Composable
internal fun PlayerPage(s: Sounding?, both: Boolean, swap: () -> Unit, active: Boolean) {
    val app = WatchApplication.of(LocalContext.current)
    val heard by app.phone.heard.collectAsStateWithLifecycle()
    val crown = remember { FocusRequester() }
    var turned by remember { mutableFloatStateOf(0f) }
    var volume by remember { mutableIntStateOf(0) }
    var turnedAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(active) { if (active) runCatching { crown.requestFocus() } }
    LaunchedEffect(turnedAt) { if (turnedAt != null) { delay(1_200); turnedAt = null } }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onRotaryScrollEvent { e ->
            turned += e.verticalScrollPixels
            while (kotlin.math.abs(turned) >= CROWN_STEP) {
                val louder = turned > 0
                turned -= if (louder) CROWN_STEP else -CROWN_STEP
                if (s?.here == true) volume = app.own.volume(louder) else app.phone.tell(if (louder) WatchDo.LOUDER else WatchDo.QUIETER)
                turnedAt = System.nanoTime()
            }
            true
        }.focusRequester(crown).focusable(),
        contentAlignment = Alignment.Center,
    ) {
        if (s == null) { Nothing(app); return@Box }
        s.cover?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.38f) }
        val position = rememberPosition(s)
        CircularProgressIndicator(
            progress = { if (s.durationMs > 0) position.toFloat() / s.durationMs else 0f }, modifier = Modifier.fillMaxSize().padding(2.dp),
            strokeWidth = 4.dp, colors = ProgressIndicatorDefaults.colors(indicatorColor = Green, trackColor = Color.White.copy(alpha = 0.15f)),
        )
        Column(Modifier.padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(18.dp))
            if (turnedAt != null) {
                Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = stringResource(R.string.volume), tint = Green)
                    Text("  ${if (s.here) volume else heard?.now?.volume ?: 0} %", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Text(s.title, Modifier.basicMarquee(), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, textAlign = TextAlign.Center)
                Text(s.artist, color = Color(0xFFCCCCCC), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Key(Icons.Default.SkipPrevious, R.string.previous, 44.dp) { if (s.here) app.own.previous() else app.phone.tell(WatchDo.PREVIOUS) }
                FilledIconButton({ if (s.here) app.own.toggle() else app.phone.tell(if (s.playing) WatchDo.PAUSE else WatchDo.PLAY) }, Modifier.size(56.dp)) {
                    Icon(if (s.playing) Icons.Default.Pause else Icons.Default.PlayArrow, stringResource(if (s.playing) R.string.pause else R.string.play), Modifier.size(32.dp))
                }
                Key(Icons.Default.SkipNext, R.string.next, 44.dp) { if (s.here) app.own.next() else app.phone.tell(WatchDo.NEXT) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                s.liked?.let { liked ->
                    Key(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (liked) R.string.unlike else R.string.like, 36.dp, on = liked) {
                        app.phone.tell(WatchDo.LIKE)
                    }
                }
                Key(if (s.repeat) Icons.Default.Repeat else Icons.Default.Shuffle, R.string.mode, 36.dp, on = s.repeat || s.shuffle) {
                    if (s.here) app.own.mode() else app.phone.tell(WatchDo.MODE)
                }
                if (both) Key(if (s.here) Icons.Default.Watch else Icons.Default.Smartphone, if (s.here) R.string.see_phone else R.string.see_watch, 36.dp, onClick = swap)
            }
        }
    }
}

@Composable
private fun Key(icon: ImageVector, name: Int, size: Dp, on: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(size)) {
        Icon(icon, stringResource(name), Modifier.size(size * 0.62f), tint = if (on) Green else Color.White)
    }
}

@Composable
private fun Nothing(app: WatchApplication) {
    val near by app.phone.near.collectAsStateWithLifecycle()
    Column(Modifier.padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(when (near) { null -> R.string.looking; true -> R.string.nothing_plays; false -> R.string.phone_far }),
            color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center,
        )
        if (near == true) FilledIconButton({ app.phone.tell(WatchDo.PLAY) }) { Icon(Icons.Default.PlayArrow, stringResource(R.string.play)) }
        else if (near == false) Text(stringResource(R.string.phone_far_more), color = Color.Gray, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}
