package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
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
import com.varuna.rustify.ui.resources.ytm_plays_desc
import com.varuna.rustify.ui.resources.ytm_plays_done
import com.varuna.rustify.ui.resources.ytm_plays_failed
import com.varuna.rustify.ui.resources.ytm_plays_title
import com.varuna.rustify.metrics.AccountPlays
import com.varuna.rustify.metrics.YtmPlays
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The switch of [SpotifyPlays] on the stats screen, and what it last brought. */
@Composable
fun SpotifyPlaysCard(repo: SpotifyRepository, onNewPlays: () -> Unit) {
    val services = LocalAppServices.current
    PlaysCard(
        SpotifyPlays, repo, Res.string.spotify_plays_title, Res.string.spotify_plays_desc,
        Res.string.spotify_plays_done, Res.string.spotify_plays_failed, onNewPlays,
        onSwitch = services::keepSpotifyPlaysInBackground,
    )
}

/** The same for [YtmPlays]. */
@Composable
fun YtmPlaysCard(onNewPlays: () -> Unit) = PlaysCard(
    YtmPlays, Unit, Res.string.ytm_plays_title, Res.string.ytm_plays_desc,
    Res.string.ytm_plays_done, Res.string.ytm_plays_failed, onNewPlays,
)

@Composable
private fun <S> PlaysCard(
    plays: AccountPlays<S>,
    source: S,
    title: StringResource,
    description: StringResource,
    doneText: StringResource,
    failedText: StringResource,
    onNewPlays: () -> Unit,
    onSwitch: (Boolean) -> Unit = {},
) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(plays.enabled(prefs)) }
    var last by remember { mutableStateOf(plays.lastSync(prefs)) }
    var busy by remember { mutableStateOf(false) }
    val done = stringResource(doneText)
    val failed = stringResource(failedText)

    fun syncNow() {
        busy = true
        scope.launch {
            try {
                val report = plays.sync(prefs, source)
                last = plays.lastSync(prefs)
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
        colors = CardDefaults.cardColors(containerColor = solid(0x1E)),
        shape = rounded(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(title), color = Color.White,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Switch(
                    checked = on,
                    onCheckedChange = {
                        on = it
                        plays.enable(prefs, it)
                        onSwitch(it)
                        if (it) syncNow()
                    },
                    colors = com.varuna.rustify.ui.theme.RustifySwitch.colors(),
                )
            }
            Text(stringResource(description), color = Color.Gray, fontSize = 12.sp)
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
