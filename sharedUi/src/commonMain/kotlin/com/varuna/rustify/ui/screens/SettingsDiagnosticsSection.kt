// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsDiagnosticsSection.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.desktop_logs_desc
import com.varuna.rustify.ui.resources.settings_diagnostics
import com.varuna.rustify.ui.resources.settings_view_logs
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource

/**
 * Diagnostics section (log viewer) in Settings' Advanced slot.
 * Shows what Rustify has logged in memory and offers a button to open [com.varuna.rustify.Navigation.Screen.LogViewer].
 */
@Composable
fun DiagnosticsSection(onViewLogs: () -> Unit) {
    SettingsTitle(stringResource(Res.string.settings_diagnostics))
    SettingsCard {
        Hint(stringResource(Res.string.desktop_logs_desc))
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onViewLogs,
            colors = ButtonDefaults.buttonColors(containerColor = tone(0x2A)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(Res.string.settings_view_logs), color = Color.White)
        }
        ReportProblemButton()
    }
}
