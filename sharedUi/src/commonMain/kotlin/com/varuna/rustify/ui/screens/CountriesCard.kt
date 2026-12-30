// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/CountriesCard.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.TopCountries
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.countryName
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.metrics.TopRow
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource

private const val ON = "metrics_countries"
private const val SHOWN = 15

/** Where the period's most played [artists] are from. Off until switched on, as the genres are: MusicBrainz is asked by their names. */
@Composable
fun CountriesCard(artists: List<TopRow>) {
    val prefs = LocalAppPlatform.current.prefs()
    var on by remember { mutableStateOf(prefs.getBoolean(ON, false)) }
    var found by remember { mutableStateOf<TopCountries?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(on, artists) {
        if (!on) return@LaunchedEffect
        failed = false
        val wanted = artists.map { it.name to it.plays }
        try {
            // First what is known, at once.
            var ask = 0
            do {
                val answer = CoreRequests.topCountries(wanted, ask)
                found = answer
                ask = 2
            } while (answer.pending > 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CountriesCard", "the countries could not be read", e)
            failed = true
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = tone(0x1E)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.metrics_countries), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(end = 8.dp))
                Switch(on, { on = it; prefs.putBoolean(ON, it) }, colors = SwitchDefaults.colors(checkedTrackColor = AccentColor))
            }
            if (!on) {
                Text(stringResource(Res.string.metrics_countries_desc), color = Color.Gray, fontSize = 12.sp)
                return@Column
            }
            val now = found
            val most = now?.countries?.firstOrNull()?.plays ?: 0
            now?.countries?.take(SHOWN)?.forEach { country ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(countryName(country.code), color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text("${country.plays}", color = Color.LightGray, fontSize = 13.sp)
                }
                Text(country.artists.joinToString(", "), color = Color.Gray, fontSize = 11.sp)
                Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(tone(0x33))) {
                    Box(Modifier.fillMaxWidth((country.plays.toFloat() / most).coerceIn(0.02f, 1f)).height(5.dp).background(AccentColor))
                }
            }
            val note = when {
                failed -> stringResource(Res.string.metrics_genres_failed)
                now == null || now.pending > 0 -> stringResource(Res.string.metrics_genres_pending, now?.pending ?: artists.size)
                now.countries.isEmpty() -> stringResource(Res.string.metrics_countries_none)
                else -> null
            }
            if (note != null) Text(note, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}
