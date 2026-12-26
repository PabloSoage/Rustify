package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.ui.Lights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** The desk's lights: with the beat, in the cover's colour, or both. */
@Composable
internal fun LightsSettings() {
    val prefs = LocalAppPlatform.current.prefs()
    val choice by Lights.choice.collectAsState()
    var address by remember { mutableStateOf(choice.address) }
    /** What OpenRGB answered: its devices, or null when nobody did. */
    var found by remember { mutableStateOf<List<String>?>(emptyList()) }
    SettingSwitchRow(stringResource(Res.string.lights_beat), stringResource(Res.string.lights_beat_desc), choice.beat) { Lights.choose(prefs, choice.copy(beat = it)) }
    Spacer(Modifier.height(12.dp))
    SettingSwitchRow(stringResource(Res.string.lights_cover), stringResource(Res.string.lights_cover_desc), choice.cover) { Lights.choose(prefs, choice.copy(cover = it)) }
    if (!choice.any) return
    LaunchedEffect(address) {
        // While it is being typed there is nobody to ask.
        if (address != choice.address) delay(800)
        found = try { CoreRequests.lightsDevices(address) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (address != choice.address) Lights.choose(prefs, Lights.choice.value.copy(address = address))
    }
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        address, { address = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(Res.string.lights_address)) }, placeholder = { Text("127.0.0.1:6742") },
    )
    val names = found
    Text(
        when {
            names == null -> stringResource(Res.string.lights_nobody)
            names.isEmpty() -> ""
            else -> names.distinct().joinToString(" · ")
        },
        color = Color.Gray, fontSize = 12.sp,
    )
}
