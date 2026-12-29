// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ChapterBar.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.Chapter
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** What an episode or an audiobook is divided in, or the songs found in a recording (`chapters.rs` in the core). */
internal suspend fun chaptersOf(track: FullTrack, player: PlayerController): List<Chapter> {
    val id = track.id ?: return emptyList()
    val kept = SongInsights.asked("chapters") { CoreRequests.chapters(id) }.orEmpty()
    if (kept.isNotEmpty()) return kept
    return SongInsights.asked("chaptersFind") {
        when (val ref = TrackRef.parse(id)) {
            is TrackRef.Episode -> CoreRequests.chaptersFind(id, ref.url)
            is TrackRef.Local -> player.urlOf(track)?.let { url -> SongInsights.ears.readable(id, url) { CoreRequests.chaptersFind(id, it) } }
            else -> null
        }
    }.orEmpty()
}

/** Two seconds into a chapter, going back is to the one before; later, to its own start: as with songs. */
internal fun chapterBefore(chapters: List<Chapter>, positionMs: Long): Chapter? =
    chapters.lastOrNull { it.startMs < positionMs - 2_000 } ?: chapters.firstOrNull()

/** The chapter that sounds, between the one before and the next. Nothing for what has none. */
@Composable
internal fun ChapterBar(track: FullTrack, player: PlayerController, positionMs: Long, onSeek: (Long) -> Unit) {
    if (!isLongRecording(track)) return
    var chapters by remember(track.id) { mutableStateOf<List<Chapter>>(emptyList()) }
    // The sheet may have just changed them.
    LaunchedEffect(track.id, Overlays.session == null) { chapters = chaptersOf(track, player) }
    if (chapters.isEmpty()) return
    val at = chapters.indexOfLast { it.startMs <= positionMs }
    val next = chapters.getOrNull(at + 1)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ chapterBefore(chapters, positionMs)?.let { onSeek(it.startMs) } }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(Res.string.chapter_previous), tint = Color.White)
        }
        val now = chapters.getOrNull(at)
        Text(
            now?.let { listOf(it.artist, it.title).filter(String::isNotBlank).joinToString(" – ") }?.ifEmpty { null } ?: stringResource(Res.string.chapters),
            Modifier.weight(1f).clickable(role = Role.Button) { Overlays.session = track }.padding(vertical = 12.dp),
            color = Color(0xFFD0D0D0), fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        IconButton({ next?.let { onSeek(it.startMs) } }, enabled = next != null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(Res.string.chapter_next), tint = Color.White.copy(alpha = if (next == null) 0.3f else 1f))
        }
    }
}
