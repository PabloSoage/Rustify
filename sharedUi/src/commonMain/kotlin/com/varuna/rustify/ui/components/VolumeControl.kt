// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/components/VolumeControl.kt
package com.varuna.rustify.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.stringResource

/** The volume of Rustify alone, with a speaker that silences it; nothing where the device's own is the one. */
@Composable
fun VolumeControl(player: PlayerController, modifier: Modifier = Modifier) {
    val level by (player.volume ?: return).collectAsState()
    var before by remember { mutableFloatStateOf(1f) }
    val silent = level <= 0f
    // The wheel over it, a step a notch: up is louder.
    val wheel = Modifier.pointerInput(player) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                val turned = event.changes.sumOf { it.scrollDelta.y.toDouble() }.toFloat()
                event.changes.forEach { it.consume() }
                player.volume?.value?.let { player.setVolume((it - turned.coerceIn(-1f, 1f) * 0.05f).coerceIn(0f, 1f)) }
            }
        }
    }
    Row(modifier.then(wheel), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { if (silent) player.setVolume(before) else { before = level; player.setVolume(0f) } }) {
            Icon(
                when { silent -> Icons.AutoMirrored.Filled.VolumeOff; level < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown; else -> Icons.AutoMirrored.Filled.VolumeUp },
                contentDescription = stringResource(if (silent) Res.string.volume_unmute else Res.string.volume_mute), tint = Color.LightGray,
            )
        }
        val name = stringResource(Res.string.volume)
        Slider(
            level, { player.setVolume(it) }, Modifier.width(110.dp).height(24.dp).semantics { contentDescription = name },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = AccentColor, inactiveTrackColor = Color(0xFF555555)),
        )
        LocalAppPlatform.current.floatPlayer?.let { open ->
            IconButton(open) { Icon(Icons.Default.PictureInPictureAlt, stringResource(Res.string.floating_player), tint = Color.LightGray) }
        }
    }
}
