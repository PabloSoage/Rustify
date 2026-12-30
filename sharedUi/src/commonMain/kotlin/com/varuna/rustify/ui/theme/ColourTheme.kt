// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/theme/ColourTheme.kt
package com.varuna.rustify.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.varuna.rustify.bridge.RustifyJson
import kotlinx.coroutines.Dispatchers
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.httpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * A theme: three colours in a small JSON file, `{"name", "author", "accent", "background", "card"}`, each `#RRGGBB`. Every other tone
 * of the app comes out of them. The text is always light, so a theme that would not be read on is not one ([parse]).
 */
data class ColourTheme(val name: String, val author: String, val accent: Color, val background: Color, val card: Color) {

    /** The app's grey of this [level] here: from the background to the card, and beyond it a little lighter each time. */
    fun tone(level: Int): Color =
        if (level <= CARD) lerp(background, card, ((level - BACK).toFloat() / (CARD - BACK)).coerceIn(0f, 1f))
        else lerp(card, Color.White, (level - CARD) / (255f - CARD))

    fun toJson(): String = RustifyJson.encodeToString(Written(name, author, accent.hex(), background.hex(), card.hex()))

    @Serializable
    private data class Written(val name: String = "", val author: String = "", val accent: String = "", val background: String = "", val card: String = "") {
        fun read(): ColourTheme? {
            val theme = ColourTheme(
                name.trim().take(NAME).ifEmpty { return null }, author.trim().take(NAME),
                colour(accent) ?: return null, colour(background) ?: return null, colour(card) ?: return null,
            )
            return theme.takeIf { it.isLegible }
        }
    }

    /** White on the background and the card, the accent on both, and black on the accent. */
    private val isLegible: Boolean
        get() = contrast(Color.White, card) >= 7f && contrast(Color.White, background) >= 7f &&
            contrast(accent, card) >= 3f && contrast(accent, background) >= 3f && contrast(OnAccent, accent) >= 4f

    companion object {
        private const val BACK = 0x12
        private const val CARD = 0x1E
        private const val NAME = 40

        /** The ones people have sent, kept in Rustify's own repository (`themes/`, with how to add one). */
        const val HOME = "https://github.com/PabloSoage/Rustify/tree/main/themes"
        private const val LIST = "https://raw.githubusercontent.com/PabloSoage/Rustify/main/themes/themes.json"

        private fun theme(name: String, accent: Long, background: Long, card: Long) = ColourTheme(name, "Rustify", Color(accent), Color(background), Color(card))

        /** The ones that come with the app. */
        val OWN = listOf(
            theme("Harbour", 0xFF5CC8FF, 0xFF0D1620, 0xFF16232F),
            theme("Moss", 0xFFA3D977, 0xFF10170F, 0xFF1B2619),
            theme("Ember", 0xFFFF9E5E, 0xFF1A110D, 0xFF291C16),
            theme("Plum", 0xFFE39BFF, 0xFF17101C, 0xFF251A2D),
            theme("Slate", 0xFF8FE3D0, 0xFF14181C, 0xFF20262C),
        )

        /** Null for what is not a theme or could not be read on. */
        fun parse(json: String): ColourTheme? = if (json.isBlank()) null else runCatching { RustifyJson.decodeFromString<Written>(json).read() }.getOrNull()

        internal fun parseList(json: String): List<ColourTheme> =
            runCatching { RustifyJson.decodeFromString<List<Written>>(json) }.getOrNull().orEmpty().mapNotNull { it.read() }

        /** What the app looks like now, to start one's own from. */
        fun now(name: String): ColourTheme = ColourTheme(name, Look.theme?.author.orEmpty(), Look.accent, AppBackground, tone(CARD))

        /** Null when the list did not come. Asked for by a button and never by itself. */
        suspend fun others(): List<ColourTheme>? = try {
            withContext(Dispatchers.IO) {
                withTimeout(15_000) { httpClient().use { client -> client.get(LIST).let { if (it.status.isSuccess()) parseList(it.bodyAsText()) else null } } }
            }?.ifEmpty { null }
        } catch (e: TimeoutCancellationException) {
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("ColourTheme", "the themes did not come: ${e.message}")
            null
        }

        internal fun contrast(a: Color, b: Color): Float {
            val (x, y) = a.luminance() + 0.05f to b.luminance() + 0.05f
            return maxOf(x, y) / minOf(x, y)
        }

        private fun colour(text: String): Color? = text.trim().removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

        private fun Color.hex(): String = "#" + Look.named(this).takeLast(6)
    }
}
