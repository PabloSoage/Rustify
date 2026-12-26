// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsSmartDownloads.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.SmartDownloads
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.smart_downloads
import com.varuna.rustify.ui.resources.smart_downloads_cap
import com.varuna.rustify.ui.resources.smart_downloads_desc
import com.varuna.rustify.ui.resources.smart_downloads_enable
import com.varuna.rustify.ui.resources.smart_downloads_kept
import com.varuna.rustify.ui.resources.smart_downloads_waiting
import com.varuna.rustify.ui.resources.smart_downloads_working
import org.jetbrains.compose.resources.stringResource

/** Downloads: songs kept by themselves for when there is no network ([SmartDownloads]). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SmartDownloadsSection() {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val green = AccentColor
    var on by remember { mutableStateOf(prefs.getBoolean(SmartDownloads.ENABLED, false)) }
    var cap by remember { mutableIntStateOf(prefs.getInt(SmartDownloads.CAP_MB, SmartDownloads.DEFAULT_CAP_MB)) }
    val status by SmartDownloads.status.collectAsState()
    Spacer(Modifier.height(24.dp))
    Text(stringResource(Res.string.smart_downloads), color = green, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            SettingSwitchRow(
                title = stringResource(Res.string.smart_downloads_enable),
                desc = stringResource(Res.string.smart_downloads_desc),
                checked = on,
                onChange = {
                    on = it
                    SmartDownloads.setEnabled(platform, it)
                },
            )
            if (on) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(Res.string.smart_downloads_cap), color = Color.White, fontSize = 13.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(512, 1024, 2048, 5120, 10240).forEach { mb ->
                        FilterChip(
                            selected = cap == mb,
                            onClick = {
                                cap = mb
                                SmartDownloads.setCapMb(platform, mb)
                            },
                            label = { Text(if (mb < 1024) "$mb MB" else "${mb / 1024} GB") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = green, selectedLabelColor = Color.White),
                        )
                    }
                }
                Text(
                    stringResource(Res.string.smart_downloads_kept, status.songs, (status.bytes shr 20).toInt()),
                    color = Color.Gray, fontSize = 12.sp,
                )
                if (status.working || status.waiting) {
                    Text(
                        stringResource(if (status.working) Res.string.smart_downloads_working else Res.string.smart_downloads_waiting),
                        color = Color.Gray, fontSize = 12.sp,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}