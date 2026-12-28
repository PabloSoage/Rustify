package com.varuna.rustify.ui.components

import androidx.compose.runtime.Composable
import com.varuna.rustify.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** What the core says a song sounds like (`feel::SAID`), in the app's language; a tag newer than this list, as it is. */
private val WORDS = mapOf(
    "rock" to Res.string.sound_rock, "pop" to Res.string.sound_pop, "alternative" to Res.string.sound_alternative,
    "indie" to Res.string.sound_indie, "electronic" to Res.string.sound_electronic, "dance" to Res.string.sound_dance,
    "jazz" to Res.string.sound_jazz, "metal" to Res.string.sound_metal, "chillout" to Res.string.sound_chillout,
    "soul" to Res.string.sound_soul, "mellow" to Res.string.sound_mellow, "folk" to Res.string.sound_folk,
    "punk" to Res.string.sound_punk, "oldies" to Res.string.sound_oldies, "blues" to Res.string.sound_blues,
    "hard rock" to Res.string.sound_hard_rock, "ambient" to Res.string.sound_ambient, "acoustic" to Res.string.sound_acoustic,
    "experimental" to Res.string.sound_experimental, "hip-hop" to Res.string.sound_hip_hop, "party" to Res.string.sound_party,
    "country" to Res.string.sound_country, "funk" to Res.string.sound_funk, "electro" to Res.string.sound_electro,
    "progressive rock" to Res.string.sound_progressive_rock, "rnb" to Res.string.sound_rnb, "sad" to Res.string.sound_sad,
    "house" to Res.string.sound_house, "happy" to Res.string.sound_happy, "classical" to Res.string.sound_classical,
    "techno" to Res.string.sound_techno, "strings" to Res.string.sound_strings, "piano" to Res.string.sound_piano,
    "opera" to Res.string.sound_opera, "choral" to Res.string.sound_choral, "new age" to Res.string.sound_new_age,
    "instrumental" to Res.string.sound_instrumental, "guitar" to Res.string.sound_guitar,
)

internal val SOUND_WORDS get() = WORDS.keys

@Composable
internal fun soundWord(tag: String): String = WORDS[tag]?.let { stringResource(it) } ?: tag
