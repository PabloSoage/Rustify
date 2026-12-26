// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/GuessScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.GuessRound
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource

private const val BEST = "guess_best"

private fun GuessRound.song() = choices[right].toFullTrack()

/** Guess the song: ten of the ones played most, a few seconds of each, four names. */
@Composable
fun GuessScreen(onBack: () -> Unit) {
    val player = LocalPlayer.current
    val prefs = LocalAppPlatform.current.prefs()
    var game by remember { mutableStateOf<List<GuessRound>?>(null) }
    var played by remember { mutableIntStateOf(0) }
    var at by remember { mutableIntStateOf(0) }
    var right by remember { mutableIntStateOf(0) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    var best by remember { mutableIntStateOf(prefs.getInt(BEST, 0)) }

    LaunchedEffect(played) {
        game = null; at = 0; right = 0; chosen = null
        val rounds = try {
            CoreRequests.guessGame()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Guess", "no songs to guess", e)
            emptyList()
        }
        player.prepareSamples(rounds.map { it.song() to it.startMs })
        game = rounds
    }
    DisposableEffect(Unit) { onDispose { player.endSample() } }
    val round = game?.getOrNull(at)
    LaunchedEffect(round) { if (round != null) player.playSample(round.song(), round.startMs) }

    Column(
        Modifier.fillMaxSize().background(AppBackground).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White) }
            Text(stringResource(Res.string.guess_title), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(stringResource(Res.string.guess_best, best), color = Color.Gray, fontSize = 13.sp)
        }
        val rounds = game
        when {
            rounds == null -> CircularProgressIndicator(color = AccentColor, modifier = Modifier.padding(48.dp))
            rounds.isEmpty() -> Text(stringResource(Res.string.guess_too_few), color = Color.Gray, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
            round == null -> {
                Text("$right / ${rounds.size}", color = AccentColor, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                Button(onClick = { played++ }, colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) {
                    Text(stringResource(Res.string.guess_again))
                }
            }
            else -> {
                Text("${at + 1} / ${rounds.size}", color = Color.Gray)
                // The cover would give it away: it comes with the answer.
                AsyncImage(
                    model = if (chosen != null) round.choices[round.right].imageUrl.ifBlank { null } else null, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(200.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A2A2A)),
                )
                round.choices.forEachIndexed { i, choice ->
                    val colour = when {
                        chosen == null -> Color(0xFF2A2A2A)
                        i == round.right -> Color(0xFF1B7A3D)
                        i == chosen -> Color(0xFF8C2F2F)
                        else -> Color(0xFF2A2A2A)
                    }
                    Column(
                        Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colour)
                            .clickable(enabled = chosen == null) {
                                chosen = i
                                if (i == round.right) right++
                                if (right > best) {
                                    best = right
                                    prefs.putInt(BEST, best)
                                }
                            }.padding(14.dp)
                    ) {
                        Text(choice.trackName, color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text(choice.artistNames.joinToString(", "), color = Color.LightGray, fontSize = 12.sp)
                    }
                }
                if (chosen != null) Button(
                    onClick = { chosen = null; at++; if (at >= rounds.size) player.endSample() },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black),
                ) { Text(stringResource(Res.string.guess_next)) }
            }
        }
    }
}
