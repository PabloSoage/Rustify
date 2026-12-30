// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ReportProblem.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import com.varuna.rustify.util.ProblemReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Settings' way in to telling a problem. */
@Composable
fun ReportProblemButton(modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Button(onClick = { open = true }, colors = ButtonDefaults.buttonColors(containerColor = tone(0x2A)), modifier = modifier.fillMaxWidth()) {
        Text(stringResource(Res.string.report_problem), color = Color.White)
    }
    if (open) ReportProblemDialog { open = false }
}

/** Asked once, at the start after a crash. */
@Composable
fun CrashPrompt() {
    val platform = LocalAppPlatform.current
    var asking by remember { mutableStateOf(ProblemReport.lastCrash(platform) != null) }
    var reporting by remember { mutableStateOf(false) }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false; ProblemReport.forgetCrash(platform) },
        containerColor = solid(0x1E),
        title = { Text(stringResource(Res.string.report_crash_title), color = Color.White) },
        text = { Text(stringResource(Res.string.report_crash_text), color = Color.LightGray) },
        confirmButton = {
            TextButton(onClick = { asking = false; reporting = true }) { Text(stringResource(Res.string.report_problem), color = AccentColor) }
        },
        dismissButton = {
            TextButton(onClick = { asking = false; ProblemReport.forgetCrash(platform) }) { Text(stringResource(Res.string.cancel), color = Color.LightGray) }
        },
    )
    if (reporting) ReportProblemDialog { reporting = false; ProblemReport.forgetCrash(platform) }
}

/** What happened, and under it the very text that would be sent. */
@Composable
fun ReportProblemDialog(onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    val logs = LocalAppServices.current.logs
    val scope = rememberCoroutineScope()
    var what by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var withLog by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    val crash = remember { ProblemReport.lastCrash(platform) }
    val log = remember { logs.exportText().ifBlank { runCatching { logs.dumpNow() }.getOrDefault("") } }
    val report = remember(what, withLog) { ProblemReport.write(platform, what, crash, log.takeIf { withLog }) }
    val sent = stringResource(Res.string.report_sent)
    val notSent = stringResource(Res.string.report_not_sent)
    val fields = TextFieldDefaults.colors(
        focusedTextColor = Color.White, unfocusedTextColor = Color.White,
        focusedContainerColor = tone(0x2A), unfocusedContainerColor = tone(0x2A),
    )
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 560.dp).clip(rounded(16.dp)).background(tone(0x1E))
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(Res.string.report_problem), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(what, { what = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.report_what)) }, minLines = 3, maxLines = 6, colors = fields)
            if (ProblemReport.RELAY.isNotEmpty()) {
                OutlinedTextField(contact, { contact = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.report_contact)) }, singleLine = true, colors = fields)
            }
            SettingSwitchRow(stringResource(Res.string.report_with_log), stringResource(Res.string.report_with_log_desc), withLog) { withLog = it }
            Text(stringResource(Res.string.report_preview), color = Color.Gray, fontSize = 12.sp)
            Box(
                Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(rounded(8.dp)).background(Color.Black)
                    .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp)
            ) { Text(report, color = Color.LightGray, fontSize = 10.sp, fontFamily = FontFamily.Monospace, softWrap = false) }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel), color = Color.LightGray) }
                TextButton(onClick = { platform.openUrl(ProblemReport.issueAddress(report)) }) { Text("GitHub", color = AccentColor) }
                TextButton(onClick = { platform.share(report) }) { Text(stringResource(Res.string.log_share), color = AccentColor) }
                if (ProblemReport.RELAY.isNotEmpty()) Button(
                    enabled = !sending && what.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black),
                    onClick = {
                        sending = true
                        scope.launch {
                            try {
                                ProblemReport.send(report, contact)
                                platform.toast(sent)
                                onDismiss()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                platform.toast("$notSent (${e.message})")
                            } finally {
                                sending = false
                            }
                        }
                    },
                ) { Text(stringResource(Res.string.report_send)) }
            }
        }
    }
}
