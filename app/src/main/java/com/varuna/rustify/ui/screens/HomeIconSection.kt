package com.varuna.rustify.ui.screens

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.varuna.rustify.R
import com.varuna.rustify.util.HomeIcon

/** The icon in other colours — see [HomeIcon]. Nothing where the launcher takes no shortcuts. */
@Composable
internal fun HomeIconSection(context: Context) {
    if (!remember { HomeIcon.canPin(context) }) return
    SettingsCard {
        SettingName(stringResource(R.string.settings_home_icon))
        Hint(stringResource(R.string.settings_home_icon_desc))
        Spacer(Modifier.height(12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HomeIcon.Look.entries.forEach { look ->
                val image = remember(look) { HomeIcon.draw(context, look).asImageBitmap() }
                Image(
                    image,
                    contentDescription = stringResource(R.string.settings_home_icon) + ": " + look.name.lowercase(),
                    // A launcher shows the middle 72 of its 108 parts.
                    modifier = Modifier.size(56.dp).clip(CircleShape).clickable { HomeIcon.pin(context, look) }
                        .graphicsLayer { scaleX = 1.5f; scaleY = 1.5f },
                )
            }
        }
    }
}
