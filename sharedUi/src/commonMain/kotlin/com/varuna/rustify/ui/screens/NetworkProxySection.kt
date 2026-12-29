// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/NetworkProxySection.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.platform.NetworkProxy
import com.varuna.rustify.platform.ProxyChoice
import com.varuna.rustify.platform.ProxyChoice.Kind
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import io.ktor.client.request.get
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.stringResource

/** Everything Rustify asks, through a proxy of the listener's. On the web it is the server that asks. */
@Composable
internal fun NetworkProxySection() {
    val platform = LocalAppPlatform.current
    SettingsTitle(stringResource(Res.string.proxy_title))
    if (platform.kind == AppPlatform.Kind.WEB) return SettingsCard { Hint(stringResource(Res.string.proxy_web)) }
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    val kept = remember { NetworkProxy.kept(prefs) }
    var kind by remember { mutableStateOf(kept.kind) }
    var address by remember { mutableStateOf(kept.address) }
    var user by remember { mutableStateOf(kept.user) }
    var password by remember { mutableStateOf(kept.password) }
    var said by remember { mutableStateOf("") }
    SettingsCard {
        Hint(stringResource(Res.string.proxy_desc))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((which, name) in listOf(Kind.NONE to stringResource(Res.string.proxy_none), Kind.SOCKS5 to "SOCKS5", Kind.HTTP to "HTTP/HTTPS")) {
                FilterChip(kind == which, onClick = {
                    kind = which
                    // Off at once; the others once there is an address.
                    if (which == Kind.NONE) { NetworkProxy.choose(prefs, NetworkProxy.kept(prefs).copy(kind = which)); said = "" }
                }, label = { Text(name) })
            }
        }
        if (kind == Kind.NONE) return@SettingsCard
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.proxy_address)) }, placeholder = { Text("127.0.0.1:1080") })
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.settings_subsonic_user)) })
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(), label = { Text(stringResource(Res.string.settings_subsonic_password)) },
        )
        TextButton(enabled = address.isNotBlank(), onClick = {
            scope.launch {
                val choice = ProxyChoice.of(kind, address, user, password)
                if (choice == null) {
                    said = appString(Res.string.server_link_bad_address)
                    return@launch
                }
                NetworkProxy.choose(prefs, choice)
                said = appString(Res.string.home_connecting)
                // One of the places the music comes from, by the way it will come.
                said = try {
                    val client = httpClient()
                    try { withTimeout(15_000) { client.get("https://music.youtube.com/generate_204") } } finally { client.close() }
                    appString(Res.string.proxy_works)
                } catch (e: CancellationException) {
                    if (e is kotlinx.coroutines.TimeoutCancellationException) appString(Res.string.server_link_failed, "15 s") else throw e
                } catch (e: Exception) {
                    appString(Res.string.server_link_failed, e.message ?: e.toString())
                }
            }
        }) { Text(stringResource(Res.string.my_server_connect), color = AccentColor) }
        if (said.isNotEmpty()) Text(said, color = Color.LightGray, fontSize = 12.sp)
        Hint(stringResource(Res.string.proxy_limits))
    }
}
