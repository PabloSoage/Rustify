// sharedUi/src/commonMain/kotlin/com/varuna/rustify/dj/DjGenres.kt
package com.varuna.rustify.dj

/** Whether some words are a kind of music rather than somebody's name. */
internal object DjGenres {
    private val KINDS = """
        rock pop jazz blues soul funk disco house techno trance dubstep dnb drum bass garage grime trap drill rap hiphop hop hip rnb r&b reggae
        reggaeton dancehall dembow ska punk metal metalcore hardcore grunge emo indie shoegaze folk country bluegrass americana gospel
        classical opera baroque piano orchestral soundtrack soundtracks ambient lofi lo-fi chillout downtempo electronic electronica edm
        electro dance synthwave synthpop vaporwave hyperpop phonk salsa bachata merengue cumbia vallenato flamenco rumba tango bossa nova samba
        mpb latin latino afrobeat afrobeats amapiano kpop k-pop jpop j-pop jrock j-rock anime vocaloid nightcore celtic swing bebop
        fado chanson schlager balkan arabic bollywood hindi worship acoustic instrumental singer-songwriter eurodance eurobeat
    """.split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    /** What goes before or after a kind, and says nothing alone. */
    private val AROUND = """
        classic modern old new hard soft deep dark alternative progressive psychedelic melodic smooth slow fast chill sad happy upbeat
        hits music songs classics anthems beats vibes and & 60s 70s 80s 90s 00s 2000s 2010s 2020s post heavy black death thrash power
        spanish french italian german english british american brazilian portuguese russian korean japanese chinese uk us
    """.split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    fun isOne(text: String): Boolean {
        val words = text.lowercase().split(' ', ',', '/').filter { it.isNotEmpty() }
        return words.any { it in KINDS } && words.all { it in KINDS || it in AROUND }
    }
}
