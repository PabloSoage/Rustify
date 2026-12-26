// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/components/PlayingBars.kt
package com.varuna.rustify.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.delay
import kotlin.math.sin

/** The mark of the song that is on: four bars that move while it plays and rest while it is paused. */
@Composable
fun PlayingBars(modifier: Modifier = Modifier) {
    val player = LocalPlayer.current
    val playing = player.shownState().value.isPlaying
    var step by remember { mutableIntStateOf(0) }
    // Seven steps a second and not every frame: it is on for as long as the list is, and costs battery.
    LaunchedEffect(playing) {
        while (playing) {
            delay(140)
            withFrameNanos { step++ }
        }
    }
    val color = AccentColor
    Canvas(modifier) {
        val wide = size.width / 7f
        for (bar in 0..3) {
            val high = if (playing) 0.3f + 0.7f * ((sin(step * (0.9f + bar * 0.37f) + bar * 1.7f) + 1f) / 2f) else 0.25f
            drawRoundRect(color, Offset(bar * wide * 2f, size.height * (1f - high)), Size(wide, size.height * high), CornerRadius(wide / 2f))
        }
    }
}
