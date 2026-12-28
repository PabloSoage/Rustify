package com.varuna.rustify.watch

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.R
import com.varuna.rustify.ui.screens.Hint
import com.varuna.rustify.ui.screens.SettingLink
import com.varuna.rustify.ui.screens.SettingsCard
import com.varuna.rustify.ui.screens.SettingsTitle
import com.varuna.rustify.ui.theme.AccentColor

private const val HOW = "https://github.com/PabloSoage/Rustify#on-a-wear-os-watch"

/** Which watches are joined to this phone, which of them have Rustify, and how it is put on one. */
@Composable
internal fun WatchSection() {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val watches by produceState<List<NearWatch>?>(null) { value = watchesNear(context, WatchPaths.WATCH) }
    SettingsTitle(stringResource(R.string.settings_watch))
    SettingsCard {
        Hint(stringResource(R.string.settings_watch_hint))
        Spacer(Modifier.height(8.dp))
        val seen = watches
        if (seen != null && seen.isEmpty()) Hint(stringResource(R.string.settings_watch_none))
        seen?.forEach { watch ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Watch, contentDescription = null, tint = if (watch.ready) AccentColor else Color.Gray, modifier = Modifier.size(22.dp))
                Text(watch.name, Modifier.weight(1f).padding(horizontal = 12.dp), color = Color.White, fontSize = 14.sp)
                Text(stringResource(if (watch.ready) R.string.settings_watch_ready else R.string.settings_watch_without), color = Color.Gray, fontSize = 12.sp)
            }
        }
        SettingLink(stringResource(R.string.settings_watch_how)) { links.openUri(HOW) }
    }
}
