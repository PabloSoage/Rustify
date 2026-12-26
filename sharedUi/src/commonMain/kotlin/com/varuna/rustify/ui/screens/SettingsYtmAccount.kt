// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsYtmAccount.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.ui.AppShell
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.formatTemplate
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.cancel
import com.varuna.rustify.ui.resources.ytm_account
import com.varuna.rustify.ui.resources.ytm_account_checking
import com.varuna.rustify.ui.resources.ytm_account_connect
import com.varuna.rustify.ui.resources.ytm_account_cookie
import com.varuna.rustify.ui.resources.ytm_account_copied
import com.varuna.rustify.ui.resources.ytm_account_counts
import com.varuna.rustify.ui.resources.ytm_account_desc
import com.varuna.rustify.ui.resources.ytm_account_disconnect
import com.varuna.rustify.ui.resources.ytm_account_expired
import com.varuna.rustify.ui.resources.ytm_account_network
import com.varuna.rustify.ui.resources.ytm_account_not_saved
import com.varuna.rustify.ui.resources.ytm_account_paste
import com.varuna.rustify.ui.resources.ytm_account_paste_help
import com.varuna.rustify.ui.resources.ytm_account_refresh
import com.varuna.rustify.ui.resources.ytm_account_refused
import com.varuna.rustify.ui.resources.ytm_account_risk
import com.varuna.rustify.ui.resources.ytm_account_sign_in
import com.varuna.rustify.ui.resources.ytm_account_to_account
import com.varuna.rustify.ui.resources.ytm_account_to_device
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val Green get() = AccentColor

/** Settings → Integrations: the person's own YouTube Music account ([YtmAccountSession]). */
@Composable
fun YtmAccountSection(shell: AppShell, repo: YtMusicRepository) {
    val session = YtmAccountSession
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var connecting by remember { mutableStateOf(false) }
    val copied = stringResource(Res.string.ytm_account_copied)
    Text(stringResource(Res.string.ytm_account), color = Green, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(Res.string.ytm_account_desc), color = Color.Gray, fontSize = 12.sp)
            ProblemText()
            val account = session.account
            if (account == null) {
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { connecting = true }, enabled = !session.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.Black),
                ) { Text(stringResource(if (session.busy) Res.string.ytm_account_checking else Res.string.ytm_account_connect)) }
            } else {
                Spacer(Modifier.height(8.dp))
                Text(listOf(account.name, account.handle).filter { it.isNotBlank() }.joinToString(" · "), color = Color.White, fontWeight = FontWeight.SemiBold)
                val lib = session.library
                Text(
                    if (session.busy) stringResource(Res.string.ytm_account_checking)
                    else stringResource(Res.string.ytm_account_counts, lib.tracks.size, lib.albums.size, lib.artists.size, lib.playlists.size),
                    color = Color.Gray, fontSize = 12.sp,
                )
                @Composable
                fun Action(label: String, run: suspend () -> Unit) =
                    TextButton(onClick = { scope.launch { run() } }, enabled = !session.busy) { Text(label, color = Green, fontSize = 13.sp) }
                Action(stringResource(Res.string.ytm_account_refresh)) { session.refresh() }
                Action(stringResource(Res.string.ytm_account_to_account)) { platform.toast(formatTemplate(copied, session.copyToAccount(repo))) }
                Action(stringResource(Res.string.ytm_account_to_device)) { platform.toast(formatTemplate(copied, session.copyToDevice(repo))) }
                Action(stringResource(Res.string.ytm_account_disconnect)) { session.disconnect() }
            }
        }
    }
    if (connecting) ConnectDialog(shell, onDone = { connecting = false })
}

@Composable
private fun ProblemText() {
    val text = when (YtmAccountSession.problem) {
        null -> return
        YtmAccountSession.Problem.REFUSED -> Res.string.ytm_account_refused
        YtmAccountSession.Problem.EXPIRED -> Res.string.ytm_account_expired
        YtmAccountSession.Problem.NETWORK -> Res.string.ytm_account_network
        YtmAccountSession.Problem.NOT_SAVED -> Res.string.ytm_account_not_saved
    }
    Text(stringResource(text), color = Color(0xFFFFB74D), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
}

/** What it means first; then Google's page, or the cookie by hand for who prefers it. */
@Composable
private fun ConnectDialog(shell: AppShell, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val page = shell.ytmSignIn
    var signingIn by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(page == null) }
    var cookie by remember { mutableStateOf("") }
    fun connect(with: String) {
        signingIn = false
        scope.launch { if (YtmAccountSession.connect(with)) onDone() }
    }
    if (signingIn && page != null) {
        Dialog(onDismissRequest = { signingIn = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(AppBackground)) { page({ connect(it) }, { signingIn = false }) }
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(Res.string.ytm_account)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(Res.string.ytm_account_risk), fontSize = 13.sp)
                ProblemText()
                if (pasting) {
                    Text(stringResource(Res.string.ytm_account_paste_help), color = Color.Gray, fontSize = 12.sp)
                    OutlinedTextField(
                        value = cookie, onValueChange = { cookie = it }, singleLine = true,
                        label = { Text(stringResource(Res.string.ytm_account_cookie)) },
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    TextButton(onClick = { pasting = true }) { Text(stringResource(Res.string.ytm_account_paste), color = Color.Gray, fontSize = 12.sp) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !YtmAccountSession.busy && (!pasting || cookie.isNotBlank()),
                onClick = { if (pasting) connect(cookie) else signingIn = true },
            ) {
                Text(
                    stringResource(
                        when {
                            YtmAccountSession.busy -> Res.string.ytm_account_checking
                            pasting -> Res.string.ytm_account_connect
                            else -> Res.string.ytm_account_sign_in
                        }
                    ),
                    color = Green,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(Res.string.cancel)) } },
    )
}
