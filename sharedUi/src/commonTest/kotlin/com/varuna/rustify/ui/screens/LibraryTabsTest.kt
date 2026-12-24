package com.varuna.rustify.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTabsTest {
    @Test
    fun theLineIsUnderTheTabShownWhateverIsHidden() {
        val all = LibraryTab.entries
        for (tab in all) assertEquals(tab.ordinal, tabIndex(all, tab))
        val fewer = all - LibraryTab.LOCAL
        for (tab in fewer) assertEquals(tab, fewer[tabIndex(fewer, tab)])
        // The one selected was just switched off in Settings.
        assertEquals(0, tabIndex(fewer, LibraryTab.LOCAL))
    }
}
