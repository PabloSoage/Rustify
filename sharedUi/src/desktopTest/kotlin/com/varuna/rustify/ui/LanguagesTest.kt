package com.varuna.rustify.ui

import com.varuna.rustify.dj.DjPhrases
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A string missing from a language falls back to English in silence, and one that lost its `%1$s`
 * shows a sentence without its song: neither fails a build, so they fail here. Android's own copy
 * (what the service, the widgets and the notifications say) is held to the same.
 */
class LanguagesTest {
    private val languages = listOf("es", "ja", "pt", "fr", "de", "it", "ru", "zh", "pl", "tr", "id")
    private val module = File(System.getProperty("user.dir"))
    private val roots = listOf(File(module, "src/commonMain/composeResources"), File(module, "../app/src/main/res"))

    /** Name → text; a plural's forms each count, under `name#one`. */
    private fun strings(folder: File): Map<String, String> = folder.listFiles().orEmpty()
        .filter { it.name.startsWith("strings") && it.extension == "xml" }
        .flatMap { file ->
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            val nodes = (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
            nodes.flatMap { node ->
                val name = node.getAttribute("name")
                if (node.tagName != "plurals") listOf(name to node.textContent) else {
                    val items = node.getElementsByTagName("item")
                    (0 until items.length).map { items.item(it) as Element }.map { "$name#${it.getAttribute("quantity")}" to it.textContent }
                }
            }
        }.toMap()

    private fun placeholders(text: String) = Regex("""%(\d+\$)?(\.\d+)?[sdf]""").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun everyLanguageHasEveryStringAndItsPlaceholders() {
        for (root in roots) {
            val english = strings(File(root, "values"))
            assertTrue(english.size > 100, "the strings were found in $root")
            for (language in languages) {
                val translated = strings(File(root, if (language == "id" && "res" == root.name) "values-in" else "values-$language"))
                assertEquals(
                    emptySet(),
                    english.keys.map { it.substringBefore('#') }.toSet() - translated.keys.map { it.substringBefore('#') }.toSet(),
                    "missing in $language of $root",
                )
                val plain = translated.filter { (name, text) ->
                    val original = english[name] ?: english.getValue(name.substringBefore('#') + "#other")
                    placeholders(text) != placeholders(original) || text.isBlank()
                }
                assertEquals(emptyMap(), plain, "placeholders lost in $language of $root")
                assertTrue(translated.keys.filter { '#' in it }.map { it.substringBefore('#') }.all { "$it#other" in translated }, "$language has every plural's 'other'")
            }
        }
    }

    @Test
    fun theDjSpeaksEveryLanguageOfTheInterface() {
        assertEquals((languages + "en").toSet(), DjPhrases.languages.toSet())
        for (language in DjPhrases.languages) {
            for (mood in listOf("chill", "energetic", "happy", "focus", "melancholic")) for (first in listOf(true, false)) {
                val phrase = DjPhrases.announce(language, mood, first)
                assertTrue("%s" !in phrase && mood !in phrase.split(' ', '.') || language == "en", "$language: $phrase")
            }
        }
        assertEquals(DjPhrases.previewPhrase("pt"), DjPhrases.previewPhrase("pt-BR"))
        assertEquals(DjPhrases.previewPhrase("en"), DjPhrases.previewPhrase("ko"))
    }
}
