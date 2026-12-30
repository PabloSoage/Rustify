package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

@Composable
actual fun systemWantsStill(): Boolean = remember { UIAccessibilityIsReduceMotionEnabled() }
