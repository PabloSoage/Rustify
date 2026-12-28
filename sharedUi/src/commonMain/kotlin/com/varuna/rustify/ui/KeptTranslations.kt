// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/KeptTranslations.kt
package com.varuna.rustify.ui

import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * The lyrics already translated, a file each: the same words are not worked out twice, with the app closed in between or
 * offline. By the words themselves, so another provider's lines are another translation.
 */
class KeptTranslations(cacheDir: AppFile) {
    private val dir = cacheDir.child("translations")

    @Serializable
    private data class Kept(val from: String, val source: List<String>, val lines: List<String>)

    suspend fun of(lines: List<String>, target: String): LyricsTranslation.Translated? = withContext(Dispatchers.IO) {
        runCatching {
            dir.child(name(lines, target)).readTextOrNull()?.let { RustifyJson.decodeFromString(Kept.serializer(), it) }
                ?.takeIf { it.source == lines && it.lines.size == lines.size }
                ?.let { LyricsTranslation.Translated(it.from, it.lines) }
        }.getOrNull()
    }

    suspend fun keep(lines: List<String>, target: String, made: LyricsTranslation.Translated) {
        withContext(Dispatchers.IO) {
            runCatching {
                dir.makeDirs()
                val all = dir.listChildren()
                if (all.size >= MOST) all.sortedBy { it.modifiedMillis() }.take(MOST / 4).forEach { it.deleteFile() }
                dir.child(name(lines, target)).writeAllText(RustifyJson.encodeToString(Kept.serializer(), Kept(made.from, lines, made.lines)))
            }
        }
    }

    private fun name(lines: List<String>, target: String) = "${lines.hashCode().toUInt().toString(16)}.$target.json"

    private companion object {
        const val MOST = 800
    }
}

/** These in the order they are wanted: from the one numbered [from] on, and then those before it. */
fun <T> List<T>.startingAt(from: Int): List<T> = from.coerceIn(0, size).let { drop(it) + take(it) }
