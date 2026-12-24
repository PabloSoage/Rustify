// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/JamSection.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.varuna.rustify.jam.JamSession
import kotlinx.coroutines.launch
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.jam_title
import com.varuna.rustify.ui.resources.jam_start
import com.varuna.rustify.ui.resources.jam_remove
import com.varuna.rustify.ui.resources.jam_reconnecting
import com.varuna.rustify.ui.resources.jam_leave
import com.varuna.rustify.ui.resources.jam_kicked
import com.varuna.rustify.ui.resources.jam_joined
import com.varuna.rustify.ui.resources.jam_join
import com.varuna.rustify.ui.resources.jam_hosting
import com.varuna.rustify.ui.resources.jam_host
import com.varuna.rustify.ui.resources.jam_desc
import org.jetbrains.compose.resources.stringResource

/**
 * Jam: one device hosts the queue, the others join with its code and play it in step — phones and
 * computers in the same room, since the broker and the encryption are the core's on both.
 */
@Composable
fun JamSection(jam: JamSession) {
    val ui by jam.ui.collectAsState()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun run(action: suspend () -> String?) {
        busy = true
        error = null
        scope.launch {
            error = action()
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(Res.string.jam_title), style = MaterialTheme.typography.titleLarge)
        when (ui.role) {
            JamSession.Role.NONE -> {
                Text(stringResource(Res.string.jam_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (ui.kicked) Text(stringResource(Res.string.jam_kicked), color = MaterialTheme.colorScheme.error)
                Button(enabled = !busy, onClick = { run { jam.host() } }) { Text(stringResource(Res.string.jam_start)) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        singleLine = true,
                        placeholder = { Text("XXXX-XXXX-XXXX") },
                        modifier = Modifier.weight(1f),
                    )
                    Button(enabled = !busy && code.isNotBlank(), onClick = { run { jam.join(code.trim()) } }) {
                        Text(stringResource(Res.string.jam_join))
                    }
                }
            }
            JamSession.Role.HOST, JamSession.Role.GUEST -> {
                Text(
                    stringResource(if (ui.role == JamSession.Role.HOST) Res.string.jam_hosting else Res.string.jam_joined),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(ui.code, style = MaterialTheme.typography.headlineMedium)
                if (!ui.connected) {
                    Text(stringResource(Res.string.jam_reconnecting), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ui.participants.forEach { p ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name + if (p.host) " (${stringResource(Res.string.jam_host)})" else "", modifier = Modifier.weight(1f))
                        if (ui.role == JamSession.Role.HOST && !p.host) {
                            TextButton(onClick = { jam.kick(p.id) }) { Text(stringResource(Res.string.jam_remove)) }
                        }
                    }
                }
                Button(onClick = { jam.leave() }) { Text(stringResource(Res.string.jam_leave)) }
            }
        }
        (error ?: ui.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
