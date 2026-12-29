// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/DavFolder.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.DavMusic
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A folder of music in one's cloud or NAS ([DavMusic]), under this device's own folders. */
@Composable
internal fun DavFolder() {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    val kept = remember { DavMusic.door(prefs) }
    var address by remember { mutableStateOf(kept?.base.orEmpty()) }
    var user by remember { mutableStateOf(kept?.user.orEmpty()) }
    var password by remember { mutableStateOf(kept?.password.orEmpty()) }
    var there by remember { mutableStateOf(kept != null) }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf("") }

    Spacer(Modifier.height(16.dp))
    SettingsFold(stringResource(Res.string.dav_title)) {
        Hint(stringResource(Res.string.dav_desc))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.dav_address)) })
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.settings_subsonic_user)) })
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(), label = { Text(stringResource(Res.string.settings_subsonic_password)) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !busy && address.isNotBlank(), onClick = {
                busy = true
                said = ""
                scope.launch {
                    said = try {
                        val base = DavMusic.address(address)
                        when {
                            base == null -> appString(Res.string.server_link_bad_address)
                            !platform.ensureLocalNetwork() -> appString(Res.string.settings_local_network_permission_denied)
                            else -> {
                                val door = DavMusic.Door(base, user.trim(), password)
                                CoreRequests.davLook(door)
                                DavMusic.keep(prefs, door)
                                there = true
                                SpotifyRepository.instance?.scanLocalMusic()
                                appString(Res.string.dav_ok)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        appString(Res.string.server_link_failed, e.message.orEmpty())
                    }
                    busy = false
                }
            }) { Text(stringResource(Res.string.my_server_connect), color = AccentColor) }
            if (there) TextButton(enabled = !busy, onClick = {
                DavMusic.keep(prefs, null)
                there = false
                password = ""
                said = ""
                SpotifyRepository.instance?.scanLocalMusic()
            }) { Text(stringResource(Res.string.settings_remove), color = Color(0xFFE57373)) }
        }
        if (said.isNotEmpty()) Text(said, color = Color.LightGray, fontSize = 12.sp)
    }
}
