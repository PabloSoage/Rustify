package com.varuna.rustify.ui

import androidx.compose.runtime.Composable

/** Whether the system is set to move as little as it can. */
@Composable
expect fun systemWantsStill(): Boolean
