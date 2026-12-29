// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/HomeAssistantSection.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The house: Home Assistant over one's broker, and on the phone the orders other apps may give. */
@Composable
internal fun HomeAssistantSection() {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    val now by HomeAssistant.now.collectAsState()
    val kept = remember { HomeAssistant.kept(prefs) }
    var address by remember { mutableStateOf(kept?.address.orEmpty()) }
    var user by remember { mutableStateOf(kept?.user.orEmpty()) }
    var password by remember { mutableStateOf(kept?.password.orEmpty()) }
    var said by remember { mutableStateOf("") }

    SettingsTitle("Home Assistant")
    SettingsCard {
        Hint(stringResource(Res.string.home_desc))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.home_broker)) }, placeholder = { Text("192.168.1.4:1883") })
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.settings_subsonic_user)) })
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(), label = { Text(stringResource(Res.string.settings_subsonic_password)) },
        )
        Row {
            TextButton(enabled = address.isNotBlank(), onClick = {
                scope.launch {
                    val broker = HomeAssistant.address(address)
                    said = when {
                        broker == null -> appString(Res.string.server_link_bad_address)
                        !platform.ensureLocalNetwork() -> appString(Res.string.settings_local_network_permission_denied)
                        else -> "".also { HomeAssistant.choose(prefs, broker.copy(user = user.trim(), password = password)) }
                    }
                }
            }) { Text(stringResource(Res.string.my_server_connect), color = AccentColor) }
            if (now != null) TextButton({ HomeAssistant.choose(prefs, null); password = "" }) { Text(stringResource(Res.string.settings_remove), color = Color(0xFFE57373)) }
        }
        val news = now
        val state = when {
            said.isNotEmpty() -> said
            news == null -> ""
            news.connected -> stringResource(Res.string.home_connected)
            news.problem != null -> stringResource(Res.string.server_link_failed, news.problem)
            else -> stringResource(Res.string.home_connecting)
        }
        if (state.isNotEmpty()) Text(state, color = Color.LightGray, fontSize = 12.sp)
    }
    when (platform.kind) {
        AppPlatform.Kind.ANDROID -> {
            var on by remember { mutableStateOf(prefs.getBoolean(ORDERS_FROM_APPS, false)) }
            SettingsCard {
                SettingSwitchRow(stringResource(Res.string.orders_apps), stringResource(Res.string.orders_apps_desc), on) {
                    prefs.putBoolean(ORDERS_FROM_APPS, it)
                    on = it
                }
                if (on) TextButton({ platform.copyToClipboard("Rustify", ORDER_ACTION) }) { Text(ORDER_ACTION, color = AccentColor, fontSize = 12.sp) }
            }
        }
        AppPlatform.Kind.IOS -> SettingsCard { Hint(stringResource(Res.string.orders_shortcuts)) }
        else -> SettingsCard { Hint(stringResource(Res.string.orders_terminal)) }
    }
}

const val ORDERS_FROM_APPS = "orders_from_apps"
const val ORDER_ACTION = "com.varuna.rustify.DO"
