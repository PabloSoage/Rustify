// sharedUi/src/commonMain/kotlin/com/varuna/rustify/mcp/Named.kt
package com.varuna.rustify.mcp

/**
 * Which of what a search found is the one that was named. A service answers a sentence with what its words bring up:
 * "Discovery de Daft Punk" is an album, and Spotify's first song for it is somebody else's.
 */
internal object Named {
    enum class Kind { ARTIST, TRACK, ALBUM }

    /** [by] is empty when it is not known, and for an artist. */
    data class Found(val kind: Kind, val id: String, val name: String, val by: String = "")

    /** The one of [all] that [said] names, each kind in the service's order; null when none is close. */
    fun pick(said: String, all: List<Found>): Found? {
        val wanted = wordsOf(said)
        if (wanted.isEmpty()) return null
        val best = all.sortedBy { it.kind }.map { it to near(wanted, it) }.filter { it.second >= NEAR }.maxByOrNull { it.second } ?: return null
        // There is a band called like nearly every hit: the song the service puts first is the one that is meant, unless
        // it is that band's own.
        val hit = all.firstOrNull { it.kind == Kind.TRACK } ?: return best.first
        val isHit = best.first.kind == Kind.ARTIST && near(wanted, hit) >= best.second && wordsOf(hit.by).none { it in wordsOf(best.first.name) }
        return if (isHit) hit else best.first
    }

    /** From 0 to 3: how much of what was said is there, and how much of its name was said. */
    private fun near(wanted: Set<String>, it: Found): Float {
        val name = wordsOf(it.name.substringBefore(" (").substringBefore(" - "))
        val whole = " " + (name + wordsOf(it.by)).joinToString(" ") + " "
        // A language without spaces is found inside the rest.
        fun has(word: String) = if (word.first() > '\u2E80') word in whole.replace(" ", "") else " $word " in whole
        val said = name.count { it in wanted }
        if (said == 0 && name.none { it.first() > '\u2E80' }) return 0f
        return 2f * wanted.count(::has) / wanted.size + said.toFloat() / name.size.coerceAtLeast(1)
    }

    /** Without accents, signs, or the little words that join a title to its author. */
    internal fun wordsOf(text: String): Set<String> {
        val all = text.lowercase().map { c -> ACCENTS.firstOrNull { c in it }?.first() ?: c }.joinToString("")
            .replace("'", "").replace("’", "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return all.filterNot { it in JOINING }.ifEmpty { all }.toSet()
    }

    private const val NEAR = 1.9f
    private val ACCENTS = listOf("aáàâäãå", "eéèêë", "iíìîï", "oóòôöõø", "uúùûü", "nñ", "cç", "yýÿ", "её")
    private val JOINING = setOf("de", "del", "by", "von", "vom", "di", "da", "do", "dei", "du", "des", "от", "the", "el", "la", "los", "las", "le", "les", "il", "lo", "der", "die", "das", "a", "o", "un", "una", "y", "and", "et", "und", "e")
}
