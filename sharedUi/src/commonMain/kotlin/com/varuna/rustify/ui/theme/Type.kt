package com.varuna.rustify.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Set of Material typography styles to start with
val Typography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp
    )
)

/** All of them in one letter: a text that names no style takes [Typography.bodyLarge]'s. */
internal fun typographyIn(font: FontFamily): Typography = if (font == FontFamily.Default) Typography else with(Typography) {
    fun TextStyle.of() = copy(fontFamily = font)
    Typography(
        displayLarge.of(), displayMedium.of(), displaySmall.of(), headlineLarge.of(), headlineMedium.of(), headlineSmall.of(), titleLarge.of(), titleMedium.of(),
        titleSmall.of(), bodyLarge.of(), bodyMedium.of(), bodySmall.of(), labelLarge.of(), labelMedium.of(), labelSmall.of(),
    )
}
