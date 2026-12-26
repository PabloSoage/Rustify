package com.varuna.rustify.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices

@Composable
fun RustifyTheme(
    content: @Composable () -> Unit
) {
    val prefs = LocalAppPlatform.current.prefs()
    val services = LocalAppServices.current
    remember(prefs) { Look.load(prefs, services.systemAccent()) }
    val accent = AccentColor
    val background = AppBackground
    val colorScheme = remember(accent, background) {
        darkColorScheme(
            primary = accent,
            secondary = accent,
            tertiary = accent,
            background = background,
            surface = DarkSurface,
            surfaceVariant = DarkSurfaceVariant,
            onPrimary = OnAccent,
            onSecondary = OnAccent,
            onTertiary = OnAccent,
            onBackground = LightText,
            onSurface = LightText,
            onSurfaceVariant = SecondaryText
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
