// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/JamSection.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val AMBER = Color(0xFFFFB74D)
private val RED = Color(0xFFCC2200)

/** Whether this device is in a Jam right now. */
@Composable
internal fun inJam(): Boolean = LocalAppServices.current.jam?.ui?.collectAsState()?.value?.let { it.role != JamSession.Role.NONE } == true

/** Start, join or run a Jam: one device hosts the queue, and the others play it in step. */
@Composable
internal fun JamDialog(onDismiss: () -> Unit) {
    val jam = LocalAppServices.current.jam ?: return
    val platform = LocalAppPlatform.current
    val ui by jam.ui.collectAsState()
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun run(action: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { action() } finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = solid(0x1E),
        title = { Text(stringResource(Res.string.jam_title), color = Color.White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (ui.role == JamSession.Role.NONE) {
                    Text(stringResource(Res.string.jam_desc), color = Color.Gray, fontSize = 13.sp)
                    if (ui.kicked) Text(stringResource(Res.string.jam_kicked), color = AMBER, fontSize = 13.sp)
                    ui.error?.let { Text(stringResource(Res.string.jam_failed, it), color = RED, fontSize = 12.sp) }
                    Spacer(Modifier.height(12.dp))
                    TextButton(enabled = !busy, onClick = { run { jam.host() } }) { Text(stringResource(Res.string.jam_start), color = AccentColor) }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.uppercase() },
                        singleLine = true,
                        placeholder = { Text("XXXX-XXXX-XXXX") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(enabled = !busy && code.count { it.isLetterOrDigit() } == 12, onClick = { run { jam.join(code.trim()) } }) {
                        Text(stringResource(Res.string.jam_join), color = AccentColor)
                    }
                    if (busy) CircularProgressIndicator(color = AccentColor, modifier = Modifier.padding(8.dp))
                } else {
                    val host = ui.role == JamSession.Role.HOST
                    Text(stringResource(if (host) Res.string.jam_hosting else Res.string.jam_joined), color = Color.Gray, fontSize = 13.sp)
                    Text(ui.code, color = AccentColor, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    if (!ui.connected) Text(stringResource(Res.string.jam_reconnecting), color = AMBER, fontSize = 12.sp)
                    if (host) {
                        val invite = stringResource(Res.string.jam_invite, ui.code)
                        TextButton(onClick = { if (!platform.share(invite)) platform.copyToClipboard("Jam", ui.code) }) {
                            Text(stringResource(Res.string.jam_share), color = AccentColor)
                        }
                        val friends by com.varuna.rustify.friends.Friends.ui.collectAsState()
                        if (friends.on) TextButton(onClick = {
                            Overlays.sendTo = com.varuna.rustify.friends.Friends.ToSend("Jam", com.varuna.rustify.friends.SentThings.jam(ui.code))
                            onDismiss()
                        }) { Text(stringResource(Res.string.friends_send), color = AccentColor) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(Res.string.jam_people, ui.participants.size), color = Color.White, fontSize = 14.sp)
                    ui.participants.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                p.name + if (p.host) " · " + stringResource(Res.string.jam_host) else "",
                                color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f),
                            )
                            if (host && !p.host) {
                                TextButton(onClick = { jam.kick(p.id) }) { Text(stringResource(Res.string.jam_remove), color = RED) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (ui.role != JamSession.Role.NONE) TextButton(onClick = { jam.leave() }) { Text(stringResource(Res.string.jam_leave), color = RED) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.jam_close), color = Color.White) } },
    )
}

/** The broker a Jam goes through and the name the others see. */
@Composable
internal fun JamSettings() {
    val jam = LocalAppServices.current.jam ?: return
    var broker by remember { mutableStateOf(jam.broker) }
    var port by remember { mutableStateOf(jam.port.toString()) }
    var name by remember { mutableStateOf(jam.name) }
    SettingsFold(stringResource(Res.string.jam_title)) {
        Hint(stringResource(Res.string.settings_jam_desc))
        OutlinedTextField(
            value = name, onValueChange = { name = it; jam.setName(it) }, singleLine = true,
            label = { Text(stringResource(Res.string.settings_jam_name)) }, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = broker, onValueChange = { broker = it }, singleLine = true,
            label = { Text(stringResource(Res.string.settings_jam_broker)) }, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) }, singleLine = true,
            label = { Text(stringResource(Res.string.settings_jam_port)) }, modifier = Modifier.fillMaxWidth(),
        )
        Row {
            TextButton(onClick = { jam.setBroker(broker, port.toIntOrNull() ?: JamSession.DEFAULT_PORT) }) {
                Text(stringResource(Res.string.settings_jam_save), color = AccentColor)
            }
            TextButton(onClick = {
                broker = JamSession.DEFAULT_BROKER
                port = JamSession.DEFAULT_PORT.toString()
                jam.setBroker(broker, JamSession.DEFAULT_PORT)
            }) { Text(stringResource(Res.string.settings_jam_default), color = Color.Gray) }
        }
    }
}
