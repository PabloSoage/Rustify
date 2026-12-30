package com.varuna.rustify.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.varuna.rustify.bridge.ListenAgain
import com.varuna.rustify.bridge.Pins
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.stringResource

/** Puts [pin] at the top of Home, or takes it away. */
@Composable
fun PinButton(pin: ListenAgain.Shortcut) {
    val prefs = LocalAppPlatform.current.prefs()
    val pinned = Pins.has(pin)
    IconButton({ Pins.toggle(prefs, pin) }) {
        Icon(Icons.Default.PushPin, stringResource(if (pinned) Res.string.unpin_home else Res.string.pin_home), tint = if (pinned) AccentColor else Color.White)
    }
}
