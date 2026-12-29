package com.varuna.rustify.ui.screens

import com.varuna.rustify.bridge.Chapter
import kotlin.test.Test
import kotlin.test.assertEquals

class ChapterBarTest {
    @Test
    fun goingBackIsToTheStartOfTheChapterAndAtItsStartToTheOneBefore() {
        val all = listOf(Chapter(0, "A"), Chapter(60_000, "B"), Chapter(120_000, "C"))
        fun back(at: Long) = chapterBefore(all, at)?.title
        assertEquals("B", back(90_000))
        assertEquals("A", back(61_000))
        assertEquals("A", back(500))
        assertEquals("C", back(500_000))
        assertEquals(null, chapterBefore(emptyList(), 5))
    }
}
