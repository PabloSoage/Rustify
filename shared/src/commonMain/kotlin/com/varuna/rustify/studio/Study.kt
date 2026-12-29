// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Study.kt
package com.varuna.rustify.studio

import com.varuna.rustify.bridge.LyricLine

/** A language learnt with a song: its words, its lines with gaps, and cards for Anki. */
object Study {
    data class Word(val word: String, val times: Int, val line: String)

    private val WORD = Regex("[\\p{L}\\p{M}]+(?:['’][\\p{L}\\p{M}]+)*")

    /** Han and kana come with no spaces: a run of letters there is a phrase, and not a word. */
    private fun unspaced(text: String) = text.any { it in '\u3040'..'\u30ff' || it in '\u4e00'..'\u9fff' }

    fun canSplit(lines: List<LyricLine>): Boolean = lines.count { unspaced(it.text) } * 3 < lines.size.coerceAtLeast(1)

    /** Each word once with the first line it is in; the longest first of those sung as often, which are the ones worth it. */
    fun words(lines: List<LyricLine>): List<Word> {
        val found = LinkedHashMap<String, Word>()
        for (line in lines) for (match in WORD.findAll(line.text)) {
            val word = match.value.lowercase()
            if (word.length < 3 || unspaced(word)) continue
            found[word] = found[word]?.let { it.copy(times = it.times + 1) } ?: Word(word, 1, line.text.trim())
        }
        return found.values.sortedWith(compareByDescending<Word> { it.times.coerceAtMost(4) }.thenByDescending { it.word.length })
    }

    /** [text] without one of its longer words, and which: the same one each time for the same [turn]. Null when it has none. */
    fun gap(text: String, turn: Int): Pair<String, String>? {
        if (unspaced(text)) return null
        val words = WORD.findAll(text).filter { it.value.length >= 4 }.toList()
        val hidden = words.getOrNull(if (words.isEmpty()) 0 else (turn * 7 + text.length).mod(words.size)) ?: return null
        return text.replaceRange(hidden.range, "_".repeat(hidden.value.length)) to hidden.value
    }

    /** Whether [typed] is [word], but for capitals and what is around it. */
    fun right(typed: String, word: String): Boolean = typed.trim().lowercase().replace('’', '\'') == word.lowercase().replace('’', '\'')

    /** Cards as Anki imports them: the word, what it means and the line it is sung in, with a tab between. */
    fun anki(song: String, words: List<Pair<Word, String>>): String {
        fun clean(text: String) = text.replace('\t', ' ').replace('\n', ' ').replace("\"", "\"\"").let { "\"$it\"" }
        return "#separator:tab\n#html:false\n#tags:rustify\n" + words.joinToString("") { (word, means) ->
            listOf(word.word, means, word.line, song).joinToString("\t", postfix = "\n", transform = ::clean)
        }
    }
}
