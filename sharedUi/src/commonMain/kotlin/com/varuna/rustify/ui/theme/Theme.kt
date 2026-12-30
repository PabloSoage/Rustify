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
    Look.stillSystem = com.varuna.rustify.ui.systemWantsStill()
    val accent = AccentColor
    val background = AppBackground
    val colorScheme = remember(accent, background, Look.theme) {
        darkColorScheme(
            primary = accent,
            secondary = accent,
            tertiary = accent,
            background = background,
            surface = solid(0x28),
            surfaceVariant = solid(0x3E),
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
            surfaceContainerLow = solid(0x1E),
            surfaceContainer = solid(0x28),
            surfaceContainerHigh = solid(0x23),
            surfaceContainerHighest = solid(0x2E),
            outline = Color(0xFF5A5A5A),
            outlineVariant = solid(0x3A),
        )
    }

    val real = LocalDensity.current
    val whole = if (Look.size == 100 || LocalAppPlatform.current.kind != AppPlatform.Kind.DESKTOP) 100 else Look.size
    val style = Look.style
    val scaled = if (whole == 100 && style.letter == 1f) real
        else remember(real, whole, style.letter) { Density(real.density * whole / 100f, real.fontScale * style.letter) }
    CompositionLocalProvider(LocalDensity provides scaled) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = remember(style.font) { typographyIn(style.font) },
            shapes = remember(style.round) { shapesOf(style.round) },
            content = content
        )
    }
}

/** Menus and text fields, chips, and then the larger ones. */
private fun shapesOf(round: Float) = Shapes(
    extraSmall = RoundedCornerShape(14.dp * round),
    small = if (round == 0f) RoundedCornerShape(0.dp) else RoundedCornerShape(50),
    medium = RoundedCornerShape(16.dp * round),
    large = RoundedCornerShape(20.dp * round),
    extraLarge = RoundedCornerShape(24.dp * round),
)
