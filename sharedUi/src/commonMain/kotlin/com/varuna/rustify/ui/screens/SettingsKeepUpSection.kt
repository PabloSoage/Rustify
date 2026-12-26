package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.metrics.SpotifyKeepUp
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.settings_keepup_desc
import com.varuna.rustify.ui.resources.settings_keepup_follow
import com.varuna.rustify.ui.resources.settings_keepup_like
import com.varuna.rustify.ui.resources.settings_keepup_title
import com.varuna.rustify.ui.resources.settings_keepup_undo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** The switches of [SpotifyKeepUp]; off unless the user turns them on. */
@Composable
fun SpotifyKeepUpSection(repo: SpotifyRepository) {
    val prefs = LocalAppPlatform.current.prefs()
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(prefs.getBoolean(SpotifyKeepUp.K_ENABLED, false)) }
    var like by remember { mutableStateOf(prefs.getBoolean(SpotifyKeepUp.K_LIKE, false)) }
    var follow by remember { mutableStateOf(prefs.getBoolean(SpotifyKeepUp.K_FOLLOW, false)) }
    var automatic by remember { mutableStateOf(SpotifyKeepUp.automaticCounts(prefs)) }
    var busy by remember { mutableStateOf(false) }

    Spacer(modifier = Modifier.height(16.dp))
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            KeepUpSwitch(stringResource(Res.string.settings_keepup_title), enabled, bold = true) {
                enabled = it
                prefs.putBoolean(SpotifyKeepUp.K_ENABLED, it)
                // Switched on: the first batch now rather than at the next start.
                if (it) scope.launch { withContext(Dispatchers.IO) { SpotifyKeepUp.runIfDue(prefs, repo) } }
            }
            Text(
                stringResource(Res.string.settings_keepup_desc, SpotifyKeepUp.PLAYLIST_NAME),
                color = Color.Gray, fontSize = 12.sp
            )
            if (enabled) {
                Spacer(Modifier.height(8.dp))
                KeepUpSwitch(stringResource(Res.string.settings_keepup_like, SpotifyKeepUp.LIKE_AFTER), like) {
                    like = it; prefs.putBoolean(SpotifyKeepUp.K_LIKE, it)
                }
                KeepUpSwitch(stringResource(Res.string.settings_keepup_follow, SpotifyKeepUp.FOLLOW_AFTER), follow) {
                    follow = it; prefs.putBoolean(SpotifyKeepUp.K_FOLLOW, it)
                }
            }
            if (automatic.first + automatic.second > 0) {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        withContext(Dispatchers.IO) { SpotifyKeepUp.undoAutomatic(prefs, repo) }
                        automatic = SpotifyKeepUp.automaticCounts(prefs)
                        busy = false
                    }
                }) {
                    Text(
                        stringResource(Res.string.settings_keepup_undo, automatic.first, automatic.second),
                        color = Color(0xFFCC2200)
                    )
                }
            }
        }
    }
}

@Composable
private fun KeepUpSwitch(label: String, checked: Boolean, bold: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, color = Color.White, fontSize = if (bold) 15.sp else 14.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = AccentColor)
        )
    }
}
