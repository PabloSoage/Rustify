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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.Role
import com.varuna.rustify.ui.rememberOpenTextFile
import com.varuna.rustify.ui.rememberSaveTextFile
import com.varuna.rustify.ui.theme.ColourTheme
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.launch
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
    ThemeSettings()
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

/** Whole palettes: the app's own, a file, and the ones people have sent. */
@Composable
private fun ThemeSettings() {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val system = LocalAppServices.current.systemAccent()
    val scope = rememberCoroutineScope()
    var others by remember { mutableStateOf<List<ColourTheme>>(emptyList()) }
    var asking by remember { mutableStateOf(false) }
    fun wear(theme: ColourTheme?) = Look.wear(prefs, theme, system)
    val open = rememberOpenTextFile(listOf("*/*")) { picked ->
        val text = picked?.getOrNull()?.text ?: return@rememberOpenTextFile
        ColourTheme.parse(text)?.let { wear(it) } ?: platform.toast(Res.string.look_theme_bad)
    }
    val save = rememberSaveTextFile("application/json") { done -> if (done != null) platform.toast(if (done.isSuccess) Res.string.m3u_exported else Res.string.m3u_export_failed) }

    Text(stringResource(Res.string.look_theme), color = Color.White)
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ThemeChip("Rustify", ColourTheme("Rustify", "", Look.GREEN, Color(0xFF121212), Color(0xFF1E1E1E)), Look.theme == null) { wear(null) }
        // One from a file is shown while it is worn.
        (ColourTheme.OWN + others + listOfNotNull(Look.theme)).distinctBy { it.toJson() }.forEach { theme ->
            ThemeChip(theme.name, theme, Look.theme == theme) { wear(theme) }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = !asking, onClick = {
            asking = true
            scope.launch {
                try {
                    ColourTheme.others()?.let { others = it } ?: platform.toast(Res.string.look_theme_none)
                } finally {
                    asking = false
                }
            }
        }) { Text(stringResource(Res.string.look_theme_others)) }
        TextButton(onClick = open) { Text(stringResource(Res.string.look_theme_open)) }
        TextButton(onClick = {
            val name = Look.theme?.name ?: "Rustify"
            save("${name.filter { it.isLetterOrDigit() || it in " -_" }.ifBlank { "theme" }}.json") { ColourTheme.now(name).toJson() }
        }) { Text(stringResource(Res.string.look_theme_save)) }
        TextButton(onClick = { platform.openUrl(ColourTheme.HOME) }) { Text(stringResource(Res.string.look_theme_send)) }
    }
}

@Composable
private fun ThemeChip(name: String, theme: ColourTheme, chosen: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).background(theme.background)
            .border(if (chosen) 2.dp else 1.dp, if (chosen) theme.accent else tone(0x3A), RoundedCornerShape(16.dp))
            .selectable(chosen, role = Role.RadioButton, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(theme.card), contentAlignment = Alignment.Center) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(theme.accent))
        }
        Text(name, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
    }
}
