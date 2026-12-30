// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/MyDevicesScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.playPauseLabel
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.varuna.rustify.devices.DeviceStatus
import com.varuna.rustify.devices.MyDevices
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.shownState
import com.varuna.rustify.sync.DevicesKey
import com.varuna.rustify.sync.DriveSyncPrefs
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.devices_home
import com.varuna.rustify.ui.resources.devices_home_desc
import com.varuna.rustify.ui.resources.devices_home_none
import com.varuna.rustify.ui.resources.my_devices
import com.varuna.rustify.ui.resources.my_devices_bring
import com.varuna.rustify.ui.resources.my_devices_close
import com.varuna.rustify.ui.resources.my_devices_connecting
import com.varuna.rustify.ui.resources.my_devices_desc
import com.varuna.rustify.ui.resources.my_devices_elsewhere
import com.varuna.rustify.ui.resources.my_devices_enable
import com.varuna.rustify.ui.resources.my_devices_needs_drive
import com.varuna.rustify.ui.resources.my_devices_next
import com.varuna.rustify.ui.resources.my_devices_next_song
import com.varuna.rustify.ui.resources.my_devices_none
import com.varuna.rustify.ui.resources.my_devices_nothing
import com.varuna.rustify.ui.resources.my_devices_previous
import com.varuna.rustify.ui.resources.my_devices_problem_answer
import com.varuna.rustify.ui.resources.my_devices_problem_file
import com.varuna.rustify.ui.resources.my_devices_problem_nothing
import com.varuna.rustify.ui.resources.my_devices_problem_play
import com.varuna.rustify.ui.resources.my_devices_problem_room
import com.varuna.rustify.ui.resources.my_devices_send
import com.varuna.rustify.ui.resources.together_apart
import com.varuna.rustify.ui.resources.together_late
import com.varuna.rustify.ui.resources.together_late_desc
import com.varuna.rustify.ui.resources.my_devices_together
import com.varuna.rustify.ui.resources.my_devices_together_on
import com.varuna.rustify.ui.resources.my_devices_together_stop
import com.varuna.rustify.ui.resources.my_devices_waiting
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

private val Green get() = AccentColor

/** The person's other devices and what can be done with each ([MyDevices]). */
@Composable
fun MyDevicesDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = rounded(16.dp), color = Color(0xFF161616)) {
            Column(Modifier.fillMaxWidth().heightIn(max = 620.dp).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(Res.string.my_devices), color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.my_devices_close), tint = Color.White)
                    }
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val ui by MyDevices.ui.collectAsState()
                    if (ui.on) DeviceList(ui) else DevicesSwitch()
                    Spacer(Modifier.height(16.dp))
                    ConnectSwitches()
                    ConnectDevices()
                }
            }
        }
    }
}

/** Settings → Integrations. */
@Composable
fun MyDevicesSection() {
    SettingsTitle(stringResource(Res.string.my_devices))
    SettingsCard { DevicesSwitch() }
    SettingsCard { ConnectSwitches() }
}

@Composable
private fun DevicesSwitch() {
    val platform = LocalAppPlatform.current
    val auth = LocalAppServices.current.driveAuth
    val scope = rememberCoroutineScope()
    val ui by MyDevices.ui.collectAsState()
    // Without the Drive copy the key has no way to the others; one brought by a backup file will do.
    val possible = (auth != null && DriveSyncPrefs.of(platform).isLinked) || DriveSyncPrefs.ofServer(platform.prefs()).isAutoSync || DevicesKey.key(platform.prefs()) != null
    if (!possible) {
        Hint(stringResource(Res.string.my_devices_desc))
        Spacer(Modifier.height(8.dp))
        Text(stringResource(Res.string.my_devices_needs_drive), color = Color.White, fontSize = 13.sp)
        return
    }
    SettingSwitchRow(
        title = stringResource(Res.string.my_devices_enable),
        desc = stringResource(Res.string.my_devices_desc),
        checked = ui.on,
        onChange = { on -> scope.launch { MyDevices.setOn(on) } },
    )
    // A page is where its server is, and not where whoever reads it is.
    if (ui.on && platform.kind != com.varuna.rustify.ui.AppPlatform.Kind.WEB) {
        var home by remember { mutableStateOf(MyDevices.home()) }
        val there = (ui.others.map { it.id to it.name } + listOfNotNull(home)).distinctBy { it.first }
        if (there.isNotEmpty()) {
            SettingChoice(stringResource(Res.string.devices_home), listOf(null to stringResource(Res.string.devices_home_none)) + there.map { it.first to it.second }, home?.first) { id ->
                home = there.firstOrNull { it.first == id }
                MyDevices.setHome(home)
            }
            Hint(stringResource(Res.string.devices_home_desc))
        }
    }
    if (ui.on && ui.others.isEmpty()) {
        Spacer(Modifier.height(8.dp))
        Hint(stringResource(Res.string.my_devices_next))
    }
}

@Composable
private fun DeviceList(ui: MyDevices.Ui) {
    ui.problem?.let {
        Text(
            stringResource(
                when (it) {
                    MyDevices.Problem.NO_ANSWER -> Res.string.my_devices_problem_answer
                    MyDevices.Problem.NOTHING_THERE -> Res.string.my_devices_problem_nothing
        MyDevices.Problem.FILE_OF_ITS_OWN -> Res.string.my_devices_problem_file
                    MyDevices.Problem.COULD_NOT_PLAY -> Res.string.my_devices_problem_play
                    MyDevices.Problem.NO_ROOM -> Res.string.my_devices_problem_room
                }
            ),
            color = Color(0xFFFFB74D), fontSize = 13.sp,
            modifier = Modifier.clickable { MyDevices.dismissProblem() }.padding(bottom = 8.dp),
        )
    }
    if (ui.together) Column(Modifier.padding(bottom = 8.dp)) {
        var late by remember { mutableStateOf(MyDevices.late().toFloat()) }
        ui.apart?.let { Text(stringResource(Res.string.together_apart, it.toInt()), color = Color.LightGray, fontSize = 12.sp) }
        Text(stringResource(Res.string.together_late, late.roundToInt()), color = Color.White, fontSize = 13.sp)
        Slider(late, { late = (it / 10).roundToInt() * 10f }, onValueChangeFinished = { MyDevices.setLate(late.roundToInt()) }, valueRange = -100f..600f)
        Text(stringResource(Res.string.together_late_desc), color = Color.Gray, fontSize = 12.sp)
    }
    if (ui.together) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(Res.string.my_devices_together_on), color = Green, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { MyDevices.stopTogether() }) { Text(stringResource(Res.string.my_devices_together_stop), color = Green) }
        }
    }
    when {
        !ui.connected -> Hint(stringResource(Res.string.my_devices_connecting))
        ui.others.isEmpty() -> {
            Text(stringResource(Res.string.my_devices_none), color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Hint(stringResource(Res.string.my_devices_next))
        }
        else -> ui.others.forEach { DeviceCard(it, ui) }
    }
}

private fun iconOf(kind: String): ImageVector = when (kind) {
    AppPlatform.Kind.DESKTOP.name -> Icons.Default.Computer
    AppPlatform.Kind.WEB.name -> Icons.Default.Language
    else -> Icons.Default.Smartphone
}

private fun titleOf(d: DeviceStatus): String? = d.track?.let { t ->
    listOf(t.name, t.artists.joinToString { it.name }).filter { it.isNotBlank() }.joinToString(" · ")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(d: DeviceStatus, ui: MyDevices.Ui) {
    val mine by LocalPlayer.current.shownState()
    val now by produceState(currentTimeMillis(), d) {
        while (d.playing) {
            value = currentTimeMillis()
            delay(500)
        }
        value = currentTimeMillis()
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = solid(0x24)), shape = rounded(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(iconOf(d.kind), contentDescription = null, tint = if (d.playing) Green else Color.Gray, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(d.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        titleOf(d) ?: stringResource(Res.string.my_devices_nothing),
                        color = Color.Gray, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (d.track != null) {
                if (d.durationMs > 0) {
                    // While a finger is on it the bar is the finger's; let go, until the device says where it went.
                    var dragged by remember(d) { mutableStateOf<Float?>(null) }
                    Slider(
                        value = dragged ?: (d.positionAt(now).toFloat() / d.durationMs).coerceIn(0f, 1f),
                        onValueChange = { dragged = it },
                        onValueChangeFinished = { dragged?.let { MyDevices.control(d.id, "seek", (it * d.durationMs).toLong()) } },
                        colors = SliderDefaults.colors(thumbColor = Green, activeTrackColor = Green),
                    )
                }
                Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    IconButton(onClick = { MyDevices.control(d.id, "previous") }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(Res.string.my_devices_previous), tint = Color.White)
                    }
                    IconButton(onClick = { MyDevices.control(d.id, if (d.playing) "pause" else "play") }) {
                        Icon(
                            if (d.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = playPauseLabel(d.playing), tint = Color.White, modifier = Modifier.size(32.dp),
                        )
                    }
                    IconButton(onClick = { MyDevices.control(d.id, "next") }) {
                        Icon(Icons.Default.SkipNext, contentDescription = stringResource(Res.string.my_devices_next_song), tint = Color.White)
                    }
                }
            }
            if (ui.waitingFor == d.id) {
                Text(stringResource(Res.string.my_devices_waiting), color = Green, fontSize = 13.sp)
            } else if (ui.waitingFor == null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d.track != null) OutlinedButton(onClick = { MyDevices.bringHere(d.id) }) { Text(stringResource(Res.string.my_devices_bring), color = Color.White) }
                    if (mine.currentTrack != null) OutlinedButton(onClick = { MyDevices.sendTo(d.id) }) { Text(stringResource(Res.string.my_devices_send), color = Color.White) }
                    if (d.track != null && !ui.together) OutlinedButton(onClick = { MyDevices.playTogether(d.id) }) { Text(stringResource(Res.string.my_devices_together), color = Color.White) }
                }
            }
        }
    }
}

/**
 * Another device is playing and this one is not: said, and nothing else until it is tapped. Closed,
 * it stays closed until that device stops.
 */
@Composable
fun PlayingElsewhereNotice() {
    val ui by MyDevices.ui.collectAsState()
    val mine by LocalPlayer.current.shownState()
    var closedFor by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf(false) }
    if (open) MyDevicesDialog(onDismiss = { open = false })
    val other = ui.others.firstOrNull { it.playing && it.track != null }
    LaunchedEffect(other == null) { if (other == null) closedFor = null }
    if (other == null || mine.isPlaying || closedFor == other.id) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .background(tone(0x2A), rounded(10.dp))
            .clickable { open = true }.padding(start = 14.dp),
    ) {
        Icon(Icons.Default.Devices, contentDescription = null, tint = Green, modifier = Modifier.size(18.dp))
        Text(
            stringResource(Res.string.my_devices_elsewhere, other.name, titleOf(other).orEmpty()),
            color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
        )
        IconButton(onClick = { closedFor = other.id }) {
            Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.my_devices_close), tint = Color.Gray, modifier = Modifier.size(18.dp))
        }
    }
}
