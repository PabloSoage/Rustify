// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/MyServerSection.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.sync.DriveSyncPrefs
import com.varuna.rustify.sync.MyServer
import com.varuna.rustify.sync.ServerLink
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val Wrong = Color(0xFFE57373)

/** One's own rustify-server: letting this app in, and what it does for one ([MyServer]). */
@Composable
fun MyServerSection(spotifyRepository: SpotifyRepository?, ytmRepository: YtMusicRepository?) {
    val prefs = LocalAppPlatform.current.prefs()
    val changes by MyServer.changes.collectAsState()
    val door = remember(changes) { MyServer.door(prefs) }
    SettingsTitle(stringResource(Res.string.server_link_title))
    if (door == null) {
        SettingsCard { WayIn() }
        return
    }
    SettingsCard { Work(door, spotifyRepository, ytmRepository) }
    SettingsCard { Players(door) }
}

@Composable
private fun WayIn() {
    val prefs = LocalAppPlatform.current.prefs()
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(prefs.getString("server_link_address").orEmpty()) }
    var code by remember { mutableStateOf("") }
    var user by remember { mutableStateOf(prefs.getString("server_link_user").orEmpty()) }
    var password by remember { mutableStateOf("") }
    var byName by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<ServerLink.Outcome?>(null) }

    @Composable
    fun Field(value: String, label: String, secret: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    )
    Hint(stringResource(Res.string.my_server_desc))
    Spacer(Modifier.height(8.dp))
    Field(address, stringResource(Res.string.server_link_address)) { address = it }
    if (byName) {
        Field(user, stringResource(Res.string.server_link_user)) { user = it }
        Field(password, stringResource(Res.string.server_link_password), secret = true) { password = it }
    } else Field(code, stringResource(Res.string.my_server_code)) { code = it }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = {
                busy = true
                outcome = null
                scope.launch {
                    outcome = if (byName) MyServer.enter(prefs, address, user, password) else MyServer.enter(prefs, address, code)
                    busy = false
                }
            },
            enabled = !busy && address.isNotBlank() && if (byName) user.isNotBlank() && password.isNotBlank() else code.isNotBlank(),
        ) { Text(stringResource(Res.string.my_server_connect)) }
        TextButton({ byName = !byName }) { Text(stringResource(if (byName) Res.string.my_server_with_code else Res.string.my_server_with_name), color = AccentColor) }
    }
    outcome?.let { Said(it, if (byName) Res.string.server_link_wrong_token else Res.string.my_server_refused) }
}

@Composable
private fun Said(outcome: ServerLink.Outcome, refused: org.jetbrains.compose.resources.StringResource) {
    val text = when (outcome) {
        ServerLink.Outcome.Linked -> stringResource(Res.string.server_link_ok)
        ServerLink.Outcome.Insecure -> stringResource(Res.string.server_link_insecure)
        ServerLink.Outcome.BadAddress -> stringResource(Res.string.server_link_bad_address)
        ServerLink.Outcome.WrongToken -> stringResource(refused)
        is ServerLink.Outcome.Refused -> stringResource(Res.string.server_link_refused, outcome.reason)
        is ServerLink.Outcome.Failed -> stringResource(Res.string.server_link_failed, outcome.reason)
    }
    Text(text, color = if (outcome == ServerLink.Outcome.Linked) AccentColor else Wrong, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Work(door: MyServer.Door, spotifyRepository: SpotifyRepository?, ytmRepository: YtMusicRepository?) {
    val platform = LocalAppPlatform.current
    val auth = LocalAppServices.current.driveAuth
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    val copy = remember { DriveSyncPrefs.ofServer(prefs) }
    val far = MyServer.ofThisPage == null
    var hears by remember { mutableStateOf(MyServer.hears(prefs)) }
    var keeps by remember { mutableStateOf(copy.isAutoSync) }
    var last by remember { mutableLongStateOf(copy.lastSyncMs) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<MyServer.Pairing?>(null) }
    var given by remember { mutableStateOf<ServerLink.Outcome?>(null) }

    /** Whatever goes wrong is said here. */
    fun go(work: suspend () -> Unit) {
        busy = true
        problem = null
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: e::class.simpleName ?: "error"
            } finally {
                busy = false
            }
        }
    }

    fun sync() = go {
        MyServer.sync(platform, MyServer.device(platform, auth?.device), spotifyRepository, ytmRepository)
        last = copy.lastSyncMs
    }

    if (far) {
        MyServer.place(prefs)?.let { Text(stringResource(Res.string.my_server_connected, it.address), color = AccentColor, fontSize = 13.sp) }
        SettingSwitchRow(stringResource(Res.string.my_server_hears), stringResource(Res.string.my_server_hears_desc), hears) {
            hears = it
            MyServer.setHears(prefs, it)
        }
    }
    SettingSwitchRow(stringResource(Res.string.my_server_copy), stringResource(Res.string.my_server_copy_desc), keeps) {
        keeps = it
        copy.isAutoSync = it
        if (it) sync()
    }
    if (keeps) {
        Hint(stringResource(Res.string.settings_drive_last_sync, if (last <= 0) stringResource(Res.string.settings_drive_never_synced) else formatDateTime(last)))
        TextButton({ sync() }, enabled = !busy) { Text(stringResource(Res.string.settings_drive_sync_now), color = AccentColor) }
    }
    problem?.let { Text(stringResource(Res.string.server_link_failed, it), color = Wrong, fontSize = 12.sp) }

    Spacer(Modifier.height(8.dp))
    pairing?.let { code ->
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            code.drawn?.let { DrawnCode(it, stringResource(Res.string.my_server_invite)) }
            Spacer(Modifier.height(8.dp))
            code.address?.let { Text(it, color = Color.White, fontSize = 13.sp) }
            OnlyHere(code.address)
            Text(code.code, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        Hint(stringResource(Res.string.my_server_invite_desc))
    }
    OutlinedButton({ go { pairing = MyServer.invitation(door) ?: throw IllegalStateException("401") } }, enabled = !busy) {
        Text(stringResource(Res.string.my_server_invite), color = Color.White)
    }
    if (far) {
        spotifyRepository?.linkableCookie()?.let { cookie ->
            OutlinedButton({ go { given = ServerLink.give(door, cookie) } }, enabled = !busy) { Text(stringResource(Res.string.my_server_spotify), color = Color.White) }
            given?.let { Said(it, Res.string.server_link_wrong_token) }
        }
        TextButton({ go { MyServer.leave(prefs) } }, enabled = !busy) { Text(stringResource(Res.string.my_server_leave), color = Wrong) }
    }
}

/** The server's music for the players that speak Subsonic. */
@Composable
private fun Players(door: MyServer.Door) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var players by remember(door) { mutableStateOf<MyServer.Players?>(null) }
    var gone by remember(door) { mutableStateOf(false) }
    fun ask(on: Boolean? = null, renew: Boolean = false) = scope.launch {
        val said = runCatching { MyServer.players(door, on, renew) }.onFailure { if (it is CancellationException) throw it }
        gone = said.getOrNull() == null
        said.getOrNull()?.let { players = it }
    }
    LaunchedEffect(door) { ask() }
    val now = players
    SettingSwitchRow(stringResource(Res.string.my_server_players), stringResource(Res.string.my_server_players_desc), now?.on == true) { ask(on = it) }
    if (gone) Text(stringResource(Res.string.my_server_gone), color = Wrong, fontSize = 12.sp)
    if (now?.on != true) return
    if (now.folders == 0) Text(stringResource(Res.string.my_server_no_folders), color = Color(0xFFFFB74D), fontSize = 12.sp)
    OnlyHere(now.address)
    listOfNotNull(now.address, now.user, now.password).forEach { value ->
        TextButton({ platform.copyToClipboard("Rustify", value); platform.toast(Res.string.party_copied) }, contentPadding = PaddingValues(0.dp)) {
            Text(value, color = AccentColor, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
    }
    TextButton({ ask(renew = true) }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(Res.string.my_server_renew), color = Color.Gray) }
}

/** Said where others are asked to come to a server that answers to its own machine alone. */
@Composable
internal fun OnlyHere(address: String?) {
    if (address != null && "://127." in address) Text(stringResource(Res.string.server_only_here), color = Color(0xFFFFB74D), fontSize = 12.sp)
}

/** A code was read, or a link opened, that asks this app to go to a server: the person decides, seeing which. */
@Composable
internal fun ServerInvitation() {
    val invited by MyServer.invited.collectAsState()
    val asked = invited ?: return
    if (MyServer.ofThisPage != null) return
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var busy by remember(asked) { mutableStateOf(false) }
    var outcome by remember(asked) { mutableStateOf<ServerLink.Outcome?>(null) }
    AlertDialog(
        onDismissRequest = { MyServer.answered() },
        title = { Text(stringResource(Res.string.my_server_ask)) },
        text = {
            Column {
                Text(asked.address, color = AccentColor, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(Res.string.my_server_ask_desc))
                outcome?.let { Said(it, Res.string.my_server_refused) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val said = MyServer.enter(platform.prefs(), asked.address, asked.code)
                    busy = false
                    if (said == ServerLink.Outcome.Linked) {
                        platform.toast(Res.string.my_server_let_in)
                        MyServer.answered()
                    } else outcome = said
                }
            }) { Text(stringResource(Res.string.my_server_connect), color = AccentColor) }
        },
        dismissButton = { TextButton({ MyServer.answered() }) { Text(stringResource(Res.string.settings_close)) } },
    )
}
