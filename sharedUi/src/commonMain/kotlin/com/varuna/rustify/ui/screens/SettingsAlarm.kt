package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.Feeds
import com.varuna.rustify.player.AlarmClock
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.formatDateTime
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.weekdayName
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The alarm that wakes with music. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlarmSettings() {
    val prefs = LocalAppPlatform.current.prefs()
    val services = LocalAppServices.current
    val scope = rememberCoroutineScope()
    val alarm = AlarmClock.alarm
    fun set(chosen: AlarmClock.Alarm) { scope.launch { runCatching { AlarmClock.set(prefs, services, chosen) } } }
    LaunchedEffect(Unit) {
        runCatching { AlarmClock.set(prefs, services, AlarmClock.load(prefs)) }
        runCatching { Feeds.load() }
    }
    val time = "${alarm.at / 60}:${(alarm.at % 60).toString().padStart(2, '0')}"
    val next = AlarmClock.next
    SettingSwitchRow(
        time, if (alarm.on && next != null) stringResource(Res.string.alarm_next, formatDateTime(next)) else stringResource(services.alarmNote()),
        alarm.on,
    ) { set(alarm.copy(on = it)) }
    var picking by remember { mutableStateOf(false) }
    TextButton(onClick = { picking = true }) { Text(stringResource(Res.string.alarm_time)) }
    if (picking) {
        val picker = rememberTimePickerState(alarm.at / 60, alarm.at % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = false }, containerColor = solid(0x1E),
            text = { TimeInput(picker) },
            confirmButton = { TextButton(onClick = { picking = false; set(alarm.copy(on = true, at = picker.hour * 60 + picker.minute)) }) { Text(stringResource(Res.string.ok)) } },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(7) { day ->
            val bit = 1 shl day
            FilterChip(selected = alarm.days and bit != 0, onClick = { set(alarm.copy(days = alarm.days xor bit)) }, label = { Text(weekdayName(day).take(3)) })
        }
    }
    Text(stringResource(Res.string.alarm_wakes_with), color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = alarm.station == null, onClick = { set(alarm.copy(station = null)) }, label = { Text(stringResource(Res.string.alarm_last)) })
        // The one chosen stays on offer after it is no longer followed.
        (Feeds.stations + listOfNotNull(alarm.station)).distinctBy { it.id }.forEach { station ->
            FilterChip(selected = alarm.station?.id == station.id, onClick = { set(alarm.copy(station = station)) }, label = { Text(station.title, maxLines = 1) })
        }
    }
    if (services.alarmSetsVolume()) {
        var volume by remember(alarm.volume) { mutableFloatStateOf(alarm.volume.toFloat()) }
        Text(stringResource(Res.string.alarm_volume, volume.toInt()), color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        Slider(volume, { volume = it }, Modifier.fillMaxWidth(), valueRange = 10f..100f, onValueChangeFinished = { set(alarm.copy(volume = volume.toInt())) })
    }
}
