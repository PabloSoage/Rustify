// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/ScreenKeyTest.kt
package com.varuna.rustify

import com.varuna.rustify.ui.screens.SoundsTab
import com.varuna.rustify.ui.screens.Tool
import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenKeyTest {
    @Test
    fun `screens that are not the same do not share a key`() {
        val screens = listOf(Screen.Tools()) + Tool.entries.map { Screen.Tools(it) } + SoundsTab.entries.map { Screen.Sounds(it) } +
            listOf(Screen.WhatSong(true), Screen.WhatSong(false), Screen.TrackDetail("a"), Screen.TrackDetail("a", openQueue = true), Screen.TrackDetail("b"))
        assertEquals(screens.size, screens.map { it.key() }.toSet().size)
    }
}
