package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

private fun prefersReducedMotion(): Boolean = js("matchMedia('(prefers-reduced-motion: reduce)').matches")

@Composable
actual fun systemWantsStill(): Boolean = remember { prefersReducedMotion() }
