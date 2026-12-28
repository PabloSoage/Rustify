// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/ui/SoundWordsTest.kt
package com.varuna.rustify.ui

import com.varuna.rustify.ui.components.SOUND_WORDS
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the core may call a region of the map or a song (`SAID`) has its word in the app's languages, and no more. */
class SoundWordsTest {
    @Test
    fun `every word of the core is translated`() {
        val feel = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "core_engine/src/feel.rs") }.first { it.isFile }
        val said = Regex("""const SAID[^=]*=\s*&?\[(.*?)];""", RegexOption.DOT_MATCHES_ALL).find(feel.readText())!!.groupValues[1]
        assertEquals(Regex("\"([^\"]+)\"").findAll(said).map { it.groupValues[1] }.toSortedSet(), SOUND_WORDS.toSortedSet())
    }
}
