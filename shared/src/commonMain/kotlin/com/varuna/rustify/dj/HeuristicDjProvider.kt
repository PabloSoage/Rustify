package com.varuna.rustify.dj

/**
 * Heuristic provider (offline, no LLM). Interprets simple requests with rules (bilingual es/en) and
 * maps them to seeds + an intro phrase. Does no network: it only produces a [DjPlan] with [DjSeed]s
 * that the [DjEngine] resolves later (radio/related/search).
 *
 * The intro is generated in the app/system language ([DjContext.language]); keyword matching is
 * bilingual. (The spoken autonomous DJ uses [DjPhrases], which honours the voice language.)
 */
class HeuristicDjProvider : DjProvider {

    override suspend fun plan(context: DjContext, request: String): DjPlan {
        val req = request.trim().lowercase()
        val es = context.language.startsWith("es")
        fun l(esText: String, enText: String) = if (es) esText else enText

        val seeds = mutableListOf<DjSeed>()
        val introParts = mutableListOf<String>()

        // 1) "más de X" / "more X" / "like X".
        extractMoreOf(req)?.let { target ->
            seeds += DjSeed(DjSeed.Type.ARTIST, target)
            introParts += l("Poniendo más de $target", "Playing more $target")
        }

        // 2) Approximate vibe from keywords (mood-by-text).
        val vibe = detectVibe(req, es)
        if (vibe != null) {
            seeds += DjSeed(DjSeed.Type.MOOD, vibe.query)
            introParts += vibe.intro
        }

        // 3) Discovery vs familiar.
        val discovery = req.containsAny("descubr", "discover", "nuevo", "new music", "sorpr", "surprise")
        val familiar = req.containsAny("conocid", "familiar", "favorit", "lo de siempre", "my favor")

        if (discovery && context.topArtists.isNotEmpty()) {
            context.topArtists.take(3).forEach { seeds += DjSeed(DjSeed.Type.ARTIST, it) }
            introParts += l("Buscando cosas nuevas para ti", "Digging up something new for you")
        }
        if (familiar) {
            context.topTracks.take(3).forEach { seeds += DjSeed(DjSeed.Type.TRACK, it) }
            introParts += l("Volviendo a lo que ya te gusta", "Back to what you already love")
        }

        // Anything else asked for is asked for as it was written; it used to be ignored in silence, and
        // "sunset drive" got more of whatever was playing.
        if (seeds.isEmpty() && req.isNotBlank()) {
            seeds += DjSeed(DjSeed.Type.QUERY, request.trim())
            introParts += l("Buscando música para «${request.trim()}»", "Finding music for “${request.trim()}”")
        }

        // 4) Base seed: now playing, or the user's top tracks if nothing is playing.
        if (seeds.isEmpty()) {
            context.nowPlaying?.let {
                seeds += DjSeed(DjSeed.Type.TRACK, it)
                introParts += l("Continuando el hilo de lo que suena", "Keeping the vibe of what's playing")
            }
            if (seeds.isEmpty()) {
                context.topTracks.firstOrNull()?.let { seeds += DjSeed(DjSeed.Type.TRACK, it) }
                context.topArtists.take(2).forEach { seeds += DjSeed(DjSeed.Type.ARTIST, it) }
                if (seeds.isNotEmpty()) introParts += l("Montando una sesión con tu estilo", "Putting together a set in your style")
            }
        }

        val intro = when {
            introParts.isNotEmpty() -> introParts.joinToString(". ") + "."
            else -> l("Aquí tu DJ. Vamos con una selección para ti.", "Here's your DJ. Let's spin a selection for you.")
        }
        return DjPlan(intro = intro, seeds = seeds)
    }

    private data class Vibe(val query: String, val intro: String)

    private fun detectVibe(req: String, es: Boolean): Vibe? {
        fun l(esText: String, enText: String) = if (es) esText else enText
        return when {
            // Focus and workout are their own moods: folded into "chill" and "party" they got lo-fi beats
            // for studying and dance pop for the gym, which is close but not what was asked.
            req.containsAny("study", "estudiar", "focus", "concentr", "trabaj", "work mode") ->
                Vibe("focus", l("Algo para concentrarse", "Something to focus to"))
            req.containsAny("workout", "gym", "entren", "correr", "running") ->
                Vibe("workout", l("A tope para entrenar", "Workout mode"))
            req.containsAny("tranquil", "chill", "relax", "calma", "suave") ->
                Vibe("chill", l("Bajando el ritmo", "Slowing things down"))
            req.containsAny("energí", "energy", "fiesta", "party", "hype", "baila", "dance") ->
                Vibe("party", l("Subiendo la energía", "Turning up the energy"))
            req.containsAny("triste", "sad", "melanc", "llov", "rain") ->
                Vibe("sad", l("Poniendo algo más melancólico", "Going a bit more melancholic"))
            req.containsAny("feliz", "happy", "alegr", "good vibes") ->
                Vibe("happy", l("Poniendo buen rollo", "Bringing the good vibes"))
            else -> null
        }
    }

    /**
     * Extracts the target of a request like "más de X" / "more X" / "like X".
     * Returns the text after the marker, or null if it does not apply.
     */
    private fun extractMoreOf(req: String): String? {
        val markers = listOf("más de ", "mas de ", "más como ", "mas como ", "more of ", "more like ", "more from ", "more ", "like ", "similar a ", "parecido a ")
        for (m in markers) {
            val i = req.indexOf(m)
            if (i >= 0) {
                val rest = req.substring(i + m.length).trim()
                if (rest.isNotBlank() && rest.length in 2..60) return rest
            }
        }
        return null
    }

    private fun String.containsAny(vararg needles: String): Boolean =
        needles.any { this.contains(it) }
}
