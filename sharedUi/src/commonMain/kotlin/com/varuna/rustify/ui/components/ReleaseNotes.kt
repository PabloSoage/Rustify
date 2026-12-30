package com.varuna.rustify.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.LyricsTranslation
import com.varuna.rustify.ui.languageDisplayName
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.screens.LANGUAGES
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.stringResource

/** What the key of a translation of release notes begins with. */
const val NOTES_KEY = "notes#"

private val NAME = Regex("""\p{L}*ustify""")

/**
 * What a new version brings, already as plain text ([notes]), which is written in English: one button turns it into the
 * device's own language, [systemLanguage], and the arrow beside it into any other the app has.
 */
@Composable
fun ReleaseNotes(notes: String, systemLanguage: String) {
    val services = LocalAppServices.current
    var into by remember { mutableStateOf<String?>(null) }
    var got by remember { mutableStateOf<LyricsTranslation?>(null) }
    LaunchedEffect(notes, into) {
        got = null
        val target = into ?: return@LaunchedEffect
        got = services.translateLyrics("$NOTES_KEY${notes.hashCode()}", notes.lines(), 0, target) { got = it }
    }
    // The app's own name is a word to a translator, which made it "Oustify".
    val translated = (got as? LyricsTranslation.Translated)?.lines?.map { it.replace(NAME, "Rustify") }
    Column {
        Text(
            // A line not translated yet, or that reads the same in both, stays as it was.
            text = if (translated == null) notes
            else notes.lines().mapIndexed { i, line -> translated.getOrNull(i)?.takeIf { it.isNotBlank() } ?: line }.joinToString("\n"),
            color = Color(0xFFDDDDDD),
            fontSize = 13.sp,
            modifier = Modifier.weight(1f, fill = false).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
        )
        if (!services.can(AppServices.Feature.TRANSLATION)) return@Column
        Row(verticalAlignment = Alignment.CenterVertically) {
            var open by remember { mutableStateOf(false) }
            val own = LANGUAGES.firstOrNull { it.first == systemLanguage && it.first != "en" }
            TextButton(onClick = { if (into != null) into = null else if (own != null) into = own.first else open = true }) {
                Text(
                    when {
                        into != null -> stringResource(Res.string.notes_original)
                        own != null -> stringResource(Res.string.notes_translate_to, own.second)
                        else -> stringResource(Res.string.notes_translate)
                    },
                    color = AccentColor, fontSize = 13.sp,
                )
            }
            Box {
                IconButton(onClick = { open = true }) {
                    Icon(Icons.Default.ArrowDropDown, contentDescription = stringResource(Res.string.notes_language), tint = Color.White)
                }
                AppMenu(open, { open = false }) {
                    LANGUAGES.filter { it.first != "en" }.forEach { (code, name) ->
                        AppMenuItem(name, chosen = code == into) { open = false; into = code }
                    }
                }
            }
        }
        when (val now = got) {
            is LyricsTranslation.Downloading -> stringResource(Res.string.lyrics_translate_downloading, languageDisplayName(now.language))
            is LyricsTranslation.Failed -> stringResource(Res.string.notes_failed, now.reason)
            is LyricsTranslation.NotNeeded -> stringResource(Res.string.notes_failed, languageDisplayName(now.language))
            is LyricsTranslation.Translated -> null
            null -> if (into != null) stringResource(Res.string.notes_translating) else null
        }?.let { Text(it, color = Color.Gray, fontSize = 12.sp) }
    }
}
