package com.varuna.rustify.ui

import androidx.compose.runtime.Composable

/** Java is told by Windows alone, and only of its menus. */
@Composable
actual fun systemWantsStill(): Boolean = false
