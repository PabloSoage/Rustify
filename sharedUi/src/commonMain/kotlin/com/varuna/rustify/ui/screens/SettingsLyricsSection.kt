// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsLyricsSection.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.Plugins
import androidx.compose.runtime.collectAsState
import com.varuna.rustify.bridge.LyricsSettings
import com.varuna.rustify.bridge.lyricsProviderNameRes
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.settings_lyrics_providers
import com.varuna.rustify.ui.resources.settings_lyrics_providers_hint
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource

// Audio's lyrics providers: their order and which are on, over the process's LyricsChain, so what is
// set here is what the lyrics tab asks next (docs serie-4.x/27, phase E).
@Composable
fun LyricsProvidersSection() {
    val chain = LocalAppServices.current.lyrics
    val plugins by Plugins.all.collectAsState()
    var entries by remember(plugins) { mutableStateOf(chain.settings()) }
    // One taken away keeps its place in the list, unseen, in case it comes back.
    val gone = entries.filter { Plugins.isOne(it.id) && Plugins.of(it.id)?.does(Plugins.LYRICS) != true }
    SettingsTitle(stringResource(Res.string.settings_lyrics_providers))
    SettingsCard {
        ReorderableLyricsList(entries - gone.toSet()) { newOrder ->
            entries = newOrder + gone
            chain.saveSettings(entries)
        }
        Spacer(Modifier.height(12.dp))
        Hint(stringResource(Res.string.settings_lyrics_providers_hint))
    }
}

@Composable
private fun ReorderableLyricsList(
    entries: List<LyricsSettings.ProviderEntry>,
    onOrderChanged: (List<LyricsSettings.ProviderEntry>) -> Unit
) {
    val density = LocalDensity.current
    val rowHeightPx = with(density) { 56.dp.toPx() }
    var order by remember(entries) { mutableStateOf(entries) }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    Column {
        order.forEachIndexed { index, entry ->
            key(entry.id) {
                val currentIndex by rememberUpdatedState(index)
                val currentOrder by rememberUpdatedState(order)
                val isDragging = draggingIndex == currentIndex
                Row(
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                        .graphicsLayer { translationY = if (isDragging) dragOffset else 0f }
                        .background(if (isDragging) tone(0x2A) else Color.Transparent)
                        .pointerInput(entry.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { draggingIndex = currentIndex; dragOffset = 0f },
                                onDragEnd = { if (draggingIndex != null) onOrderChanged(order); draggingIndex = null; dragOffset = 0f },
                                onDragCancel = { draggingIndex = null; dragOffset = 0f },
                                onDrag = { change, dragAmount ->
                                    change.consume(); dragOffset += dragAmount.y
                                    val moved = draggingIndex ?: return@detectDragGesturesAfterLongPress
                                    val targetDelta = (dragOffset / rowHeightPx).toInt()
                                    if (targetDelta != 0) {
                                        val target = (moved + targetDelta).coerceIn(0, currentOrder.lastIndex)
                                        if (target != moved) {
                                            val mutable = currentOrder.toMutableList(); mutable.add(target, mutable.removeAt(moved))
                                            order = mutable; dragOffset -= (target - moved) * rowHeightPx; draggingIndex = target; onOrderChanged(order)
                                        }
                                    }
                                }
                            )
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.DragHandle, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    val nameRes = lyricsProviderNameRes(entry.id)
                    Text(
                        if (nameRes != null) stringResource(nameRes) else Plugins.of(entry.id)?.manifest?.name ?: entry.id,
                        color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)
                    )
                    Switch(checked = entry.enabled, onCheckedChange = { checked ->
                        val mutable = order.toMutableList(); mutable[currentIndex] = entry.copy(enabled = checked); order = mutable; onOrderChanged(order)
                    }, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentColor))
                }
            }
        }
    }
}
