package com.varuna.rustify.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.Look
import com.varuna.rustify.ui.theme.RustifySwitch
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

/** How big everything is. Applied when the slider is let go: while it moves, it would move from under the pointer. */
@Composable
internal fun SizeSettings() {
    val prefs = LocalAppPlatform.current.prefs()
    var at by remember(Look.size) { mutableFloatStateOf(Look.size.toFloat()) }
    val percent = (at / 5).roundToInt() * 5
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$percent %", color = Color.White, modifier = Modifier.weight(1f))
        TextButton(onClick = { Look.setSize(prefs, 100) }, enabled = Look.size != 100) { Text(stringResource(Res.string.playback_speed_reset)) }
    }
    Slider(at, { at = it }, onValueChangeFinished = { Look.setSize(prefs, percent) }, valueRange = Look.SIZES.first.toFloat()..Look.SIZES.last.toFloat())
    Text(stringResource(Res.string.look_size_desc), color = Color.Gray, fontSize = 12.sp)
}

/** The accent colour (one of a few, the cover's or the system's) and a black background. */
@Composable
internal fun AppearanceSettings() {
    val prefs = LocalAppPlatform.current.prefs()
    val system = LocalAppServices.current.systemAccent()
    Text(stringResource(Res.string.look_colour), color = Color.White)
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Look.COLOURS.forEach { colour ->
            val name = if (colour == Look.GREEN) "" else Look.named(colour)
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(colour)
                    .then(if (Look.choice == name) Modifier.border(3.dp, Color.White, CircleShape) else Modifier)
                    .clickable { Look.choose(prefs, name, system) },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = Look.choice == Look.COVER, onClick = { Look.choose(prefs, Look.COVER, system) }, label = { Text(stringResource(Res.string.look_cover)) })
        if (system != null) FilterChip(selected = Look.choice == Look.SYSTEM, onClick = { Look.choose(prefs, Look.SYSTEM, system) }, label = { Text(stringResource(Res.string.look_system)) })
    }
    Row(Modifier.fillMaxWidth().clickable { Look.setBlack(prefs, !Look.black) }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.look_black), color = Color.White, modifier = Modifier.weight(1f))
        Switch(checked = Look.black, onCheckedChange = { Look.setBlack(prefs, it) }, colors = RustifySwitch.colors())
    }
}
