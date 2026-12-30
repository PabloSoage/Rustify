package com.varuna.rustify.ui.theme

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.varuna.rustify.ui.AppPlatform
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
            onSurfaceVariant = SecondaryText,
            // A chosen chip and the empty part of a slider.
            secondaryContainer = accent.copy(alpha = 0.32f).compositeOver(background),
            onSecondaryContainer = LightText,
            // Menus, sheets and dialogs.
            surfaceContainerLow = Color(0xFF1E1E1E),
            surfaceContainer = DarkSurface,
            surfaceContainerHigh = Color(0xFF232323),
            surfaceContainerHighest = Color(0xFF2E2E2E),
            outline = Color(0xFF5A5A5A),
            outlineVariant = Color(0xFF3A3A3A),
        )
    }

    val real = LocalDensity.current
    val scaled = if (Look.size == 100 || LocalAppPlatform.current.kind != AppPlatform.Kind.DESKTOP) real
        else remember(real, Look.size) { Density(real.density * Look.size / 100f, real.fontScale) }
    CompositionLocalProvider(LocalDensity provides scaled) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = SHAPES,
            content = content
        )
    }
}

/** Menus and text fields, chips, and then the larger ones. */
private val SHAPES = Shapes(
    extraSmall = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(50),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)
