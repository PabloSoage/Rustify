package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.TopGenres
import com.varuna.rustify.metrics.TopRow
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.metrics_genres
import com.varuna.rustify.ui.resources.metrics_genres_desc
import com.varuna.rustify.ui.resources.metrics_genres_failed
import com.varuna.rustify.ui.resources.metrics_genres_none
import com.varuna.rustify.ui.resources.metrics_genres_pending
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private const val K_GENRES = "metrics_genres"
private val GREEN get() = AccentColor

/**
 * Asks for what is known, and then for two more at a time until [answer], which says how many are left, has none. MusicBrainz is
 * busy at times: it is waited for, and false only when it says so several times running.
 */
internal suspend fun askInTurns(waitMs: Long = 8_000, answer: suspend (ask: Int) -> Int): Boolean {
    var ask = 0
    var failures = 0
    while (true) {
        try {
            if (answer(ask) <= 0) return true
            ask = 2
            failures = 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MusicBrainz", "not answered: ${e.message}")
            if (++failures > 4) return false
            delay(waitMs * failures)
        }
    }
}

/**
 * The genres of the period's most played [artists]. Off until switched on: MusicBrainz answers them, so
 * the artists' names go there. It takes a second per artist it was never asked about, and shows what it
 * has meanwhile.
 */
@Composable
fun GenresCard(artists: List<TopRow>) {
    val prefs = LocalAppPlatform.current.prefs()
    var on by remember { mutableStateOf(prefs.getBoolean(K_GENRES, false)) }
    var found by remember { mutableStateOf<TopGenres?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(on, artists) {
        if (!on) return@LaunchedEffect
        failed = false
        val wanted = artists.map { it.name to it.plays }
        // First what is known, at once.
        failed = !askInTurns { ask -> CoreRequests.topGenres(wanted, ask).also { found = it }.pending }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = solid(0x1E)),
        shape = rounded(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(Res.string.metrics_genres), color = Color.White,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Switch(
                    checked = on,
                    onCheckedChange = {
                        on = it
                        prefs.putBoolean(K_GENRES, it)
                    },
                    colors = com.varuna.rustify.ui.theme.RustifySwitch.colors(),
                )
            }
            if (!on) {
                Text(stringResource(Res.string.metrics_genres_desc), color = Color.Gray, fontSize = 12.sp)
                return@Column
            }
            val now = found
            val most = now?.genres?.firstOrNull()?.percent ?: 0.0
            now?.genres?.forEach { genre ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(
                        genre.name.replaceFirstChar { it.uppercase() },
                        color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f)
                    )
                    Text("${genre.percent.toInt().coerceAtLeast(1)}%", color = Color.LightGray, fontSize = 13.sp)
                }
                Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(5.dp).clip(rounded(3.dp)).background(tone(0x33))) {
                    Box(Modifier.fillMaxWidth((genre.percent / most).toFloat().coerceIn(0.02f, 1f)).height(5.dp).background(GREEN))
                }
            }
            val note = when {
                failed -> stringResource(Res.string.metrics_genres_failed)
                now == null || now.pending > 0 -> stringResource(Res.string.metrics_genres_pending, now?.pending ?: artists.size)
                now.genres.isEmpty() -> stringResource(Res.string.metrics_genres_none)
                else -> null
            }
            if (note != null) Text(note, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}
