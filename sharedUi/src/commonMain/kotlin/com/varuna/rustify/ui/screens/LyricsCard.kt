// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/LyricsCard.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.rememberShareImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.shareFile
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toPngBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private val CARD_COLOURS = listOf(0xFF1E5C3A, 0xFF7A2E3A, 0xFF27468C, 0xFF8A5A12, 0xFF55307D, 0xFF2B2B2B).map { Color(it) }

/** At most this many lines on a card: a verse, not the song. */
internal const val LYRICS_CARD_LINES = 6

/**
 * What tapping line [tapped] leaves chosen: lines in a row, no more than a card holds. Next to the chosen
 * ones it joins them, on either end it leaves, anywhere else it starts over.
 */
internal fun chooseLine(chosen: IntRange, tapped: Int): IntRange = when {
    tapped == chosen.first && tapped == chosen.last -> chosen
    tapped == chosen.first -> chosen.first + 1..chosen.last
    tapped == chosen.last -> chosen.first..chosen.last - 1
    chosen.count() < LYRICS_CARD_LINES && tapped == chosen.first - 1 -> tapped..chosen.last
    chosen.count() < LYRICS_CARD_LINES && tapped == chosen.last + 1 -> chosen.first..tapped
    else -> tapped..tapped
}

/** Some lines of a song as a picture to share: choose them, choose the colour, share. */
@Composable
fun LyricsCardDialog(track: FullTrack, lines: List<String>, startAt: Int, onDismiss: () -> Unit) {
    val shown = remember(lines) { lines.filter { it.isNotBlank() } }
    if (shown.isEmpty()) return
    val first = remember(lines, startAt) { lines.take(startAt.coerceIn(0, lines.size)).count { it.isNotBlank() }.coerceAtMost(shown.lastIndex) }
    var chosen by remember(shown) { mutableStateOf(first..minOf(first + 1, shown.lastIndex)) }
    var colour by remember { mutableIntStateOf(0) }
    val platform = LocalAppPlatform.current
    val share = rememberShareImage()
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 420.dp).clip(rounded(16.dp)).background(tone(0x1E)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }
            ) { LyricsCard(track, shown.slice(chosen), CARD_COLOURS[colour]) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CARD_COLOURS.forEachIndexed { i, c ->
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(if (i == colour) Color.White else Color.Transparent)
                            .padding(3.dp).clip(CircleShape).background(c).clickable { colour = i }
                    )
                }
            }
            Text(stringResource(Res.string.lyrics_card_choose), color = Color.Gray, fontSize = 12.sp)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp), state = rememberLazyListState((first - 1).coerceAtLeast(0))) {
                itemsIndexed(shown) { i, line ->
                    Text(
                        line, color = if (i in chosen) Color.White else Color.Gray, fontSize = 14.sp,
                        fontWeight = if (i in chosen) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth().clickable { chosen = chooseLine(chosen, i) }.padding(vertical = 6.dp),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel), color = Color.LightGray) }
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black),
                    onClick = {
                        scope.launch {
                            val picture = layer.toImageBitmap()
                            val file = withContext(Dispatchers.IO) { platform.shareFile("rustify_lyrics.png", picture.toPngBytes()) }
                            share(file, "", "image/png")
                            onDismiss()
                        }
                    },
                ) { Text(stringResource(Res.string.lyrics_card_share)) }
            }
        }
    }
}

@Composable
private fun LyricsCard(track: FullTrack, lines: List<String>, colour: Color) {
    Column(
        Modifier.fillMaxWidth().background(colour).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AsyncImage(
                model = track.effectiveCoverUrl(), contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(rounded(4.dp)).background(Color.Black.copy(alpha = 0.3f)),
            )
            Column {
                Text(track.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    track.artists.joinToString(", ") { it.name }, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(lines.joinToString("\n"), color = Color.White, fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
        Text("Rustify", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
