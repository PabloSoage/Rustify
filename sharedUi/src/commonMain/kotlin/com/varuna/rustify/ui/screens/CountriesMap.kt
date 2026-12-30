// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/CountriesMap.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.bridge.TopCountries
import com.varuna.rustify.travel.CountryPlaces
import com.varuna.rustify.travel.MapSpot
import com.varuna.rustify.travel.TileMap
import com.varuna.rustify.travel.TravelCamera
import com.varuna.rustify.travel.TravelMarks
import com.varuna.rustify.travel.TravelSettings
import com.varuna.rustify.ui.countryName
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource
import kotlin.math.log2
import kotlin.math.sqrt

/** A circle for each of [countries], as large as it was played: the whole world in the card, and to move about in when touched. */
@Composable
internal fun CountriesMap(countries: List<TopCountries.Country>) {
    var open by remember { mutableStateOf(false) }
    val name = stringResource(Res.string.metrics_countries_map)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics { contentDescription = name }) {
        World(countries, maxWidth, Modifier.fillMaxWidth().height(minOf(maxWidth * 0.62f, 420.dp)).clip(rounded(8.dp)), null, moves = false) { open = true }
        Credits(Modifier.align(Alignment.BottomEnd))
    }
    if (open) Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        var picked by remember { mutableStateOf<String?>(null) }
        BoxWithConstraints(Modifier.fillMaxSize().background(tone(0x12))) {
            World(countries, maxWidth, Modifier.fillMaxSize(), picked, moves = true) { picked = it }
            IconButton({ open = false }, Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))) {
                Icon(Icons.Default.Close, stringResource(Res.string.settings_close), tint = Color.White)
            }
            countries.firstOrNull { it.code == picked }?.let { country ->
                Column(Modifier.align(Alignment.BottomCenter).padding(24.dp).widthIn(max = 480.dp).fillMaxWidth().clip(rounded(12.dp)).background(tone(0x1E)).padding(16.dp)) {
                    Row {
                        Text(countryName(country.code), color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text("${country.plays}", color = Color.LightGray)
                    }
                    Text(country.artists.joinToString(", "), color = Color.LightGray, fontSize = 13.sp)
                }
            }
            Credits(Modifier.align(Alignment.BottomEnd))
        }
    }
}

@Composable
private fun World(countries: List<TopCountries.Country>, width: Dp, modifier: Modifier, picked: String?, moves: Boolean, onTap: (String?) -> Unit) {
    // The whole world across, however wide that is.
    val whole = log2(width.value / 256f).toDouble()
    val most = countries.maxOf { it.plays }.coerceAtLeast(1)
    val spots = remember(countries, picked, width) {
        val largest = (width.value / 24).coerceIn(14f, 34f)
        countries.mapNotNull { one ->
            // Its surface, not its width, is what was played.
            CountryPlaces.of(one.code)?.let { MapSpot(one.code, it.lat, it.lon, (largest * sqrt(one.plays.toFloat() / most)).coerceAtLeast(4f), one.code == picked) }
        }
    }
    // A window made wider or narrower starts again, or the world would no longer fit.
    key(if (moves) 0 else width) {
        TileMap(
            modifier, TravelSettings.STYLE_DARK_INDEX, TravelMarks(), remember { TravelCamera() }, { _, _ -> }, {},
            start = TravelCamera.Move.To(if (moves) 28.0 else 22.0, 10.0, if (moves) maxOf(whole, 1.5) else whole, animate = false), minZoom = minOf(whole, 2.0),
            spots = spots, onTap = { onTap(it?.id) }, moves = moves,
        )
    }
}

@Composable
private fun Credits(modifier: Modifier) =
    Text("© OpenStreetMap", modifier.padding(4.dp).background(Color.Black.copy(alpha = 0.4f), rounded(3.dp)).padding(horizontal = 4.dp), color = Color.LightGray, fontSize = 9.sp)
