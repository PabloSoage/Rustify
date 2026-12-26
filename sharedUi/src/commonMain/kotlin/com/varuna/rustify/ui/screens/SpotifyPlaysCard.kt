package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.metrics.SpotifyPlays
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.formatTemplate
import com.varuna.rustify.ui.relativeTimeSpan
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.spotify_plays_desc
import com.varuna.rustify.ui.resources.spotify_plays_done
import com.varuna.rustify.ui.resources.spotify_plays_failed
import com.varuna.rustify.ui.resources.spotify_plays_last
import com.varuna.rustify.ui.resources.spotify_plays_now
import com.varuna.rustify.ui.resources.spotify_plays_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The switch of [SpotifyPlays] on the stats screen, and what it last brought. */
@Composable
fun SpotifyPlaysCard(repo: SpotifyRepository, onNewPlays: () -> Unit) {
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(SpotifyPlays.enabled(prefs)) }
    var last by remember { mutableStateOf(SpotifyPlays.lastSync(prefs)) }
    var busy by remember { mutableStateOf(false) }
    val done = stringResource(Res.string.spotify_plays_done)
    val failed = stringResource(Res.string.spotify_plays_failed)

    fun syncNow() {
        busy = true
        scope.launch {
            try {
                val report = SpotifyPlays.sync(prefs, repo)
                last = SpotifyPlays.lastSync(prefs)
                platform.toast(formatTemplate(done, report.added))
                if (report.added > 0) onNewPlays()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                platform.toast(formatTemplate(failed, e.message.orEmpty()), long = true)
            } finally {
                busy = false
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(Res.string.spotify_plays_title), color = Color.White,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Switch(
                    checked = on,
                    onCheckedChange = {
                        on = it
                        prefs.putBoolean(SpotifyPlays.K_ENABLED, it)
                        services.keepSpotifyPlaysInBackground(it)
                        if (it) syncNow()
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = AccentColor),
                )
            }
            Text(stringResource(Res.string.spotify_plays_desc), color = Color.Gray, fontSize = 12.sp)
            if (on) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (last > 0) stringResource(Res.string.spotify_plays_last, relativeTimeSpan(last)) else "",
                    color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = ::syncNow, enabled = !busy) {
                    Text(stringResource(Res.string.spotify_plays_now), color = AccentColor)
                }
            }
        }
    }
}
