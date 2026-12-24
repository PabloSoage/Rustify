package com.varuna.rustify.dj

/**
 * Heuristic provider (offline, no LLM). Interprets simple requests with rules and maps them to seeds +
 * an intro phrase. Does no network: it only produces a [DjPlan] with [DjSeed]s that the [DjEngine]
 * resolves later (radio/related/search).
 *
 * The intro is written in the app/system language ([DjContext.language]); a request is understood in any
 * of the interface's languages, whichever the app is in.
 */
class HeuristicDjProvider : DjProvider {

    override suspend fun plan(context: DjContext, request: String): DjPlan {
        val req = request.trim().lowercase()
        val say = DjPhrases.words(context.language)

        val seeds = mutableListOf<DjSeed>()
        val introParts = mutableListOf<String>()

        // 1) "more X" / "like X".
        extractMoreOf(req)?.let { target ->
            seeds += DjSeed(DjSeed.Type.ARTIST, target)
            introParts += say.moreOf.replace("%s", target)
        }

        // 2) Approximate vibe from keywords (mood-by-text).
        VIBES.firstOrNull { (_, words) -> req.containsAny(words) }?.let { (vibe, _) ->
            seeds += DjSeed(DjSeed.Type.MOOD, vibe)
            introParts += say.vibes.getValue(vibe)
        }

        // 3) Discovery vs familiar.
        if (req.containsAny(DISCOVERY) && context.topArtists.isNotEmpty()) {
            context.topArtists.take(3).forEach { seeds += DjSeed(DjSeed.Type.ARTIST, it) }
            introParts += say.discovery
        }
        if (req.containsAny(FAMILIAR)) {
            context.topTracks.take(3).forEach { seeds += DjSeed(DjSeed.Type.TRACK, it) }
            introParts += say.familiar
        }

        // Anything else asked for is asked for as it was written; it used to be ignored in silence, and
        // "sunset drive" got more of whatever was playing.
        if (seeds.isEmpty() && req.isNotBlank()) {
            seeds += DjSeed(DjSeed.Type.QUERY, request.trim())
            introParts += say.looking.replace("%s", request.trim())
        }

        // 4) Base seed: now playing, or the user's top tracks if nothing is playing.
        if (seeds.isEmpty()) {
            context.nowPlaying?.let {
                seeds += DjSeed(DjSeed.Type.TRACK, it)
                introParts += say.keepGoing
            }
            if (seeds.isEmpty()) {
                context.topTracks.firstOrNull()?.let { seeds += DjSeed(DjSeed.Type.TRACK, it) }
                context.topArtists.take(2).forEach { seeds += DjSeed(DjSeed.Type.ARTIST, it) }
                if (seeds.isNotEmpty()) introParts += say.yourStyle
            }
        }

        val intro = if (introParts.isEmpty()) say.welcome else introParts.joinToString(". ", postfix = ".")
        return DjPlan(intro = intro, seeds = seeds)
    }

    /**
     * Extracts the target of a request like "more X" / "like X": the text after the marker, or null
     * if it does not apply.
     */
    private fun extractMoreOf(req: String): String? {
        for (m in MORE_OF) {
            val i = req.indexOf(m)
            if (i >= 0) {
                val rest = req.substring(i + m.length).trim()
                if (rest.length in 2..60) return rest
            }
        }
        return null
    }

    private fun String.containsAny(needles: List<String>): Boolean = needles.any { it in this }

    private companion object {
        // Longest first where one starts another ("more like " before "more ").
        val MORE_OF = listOf(
            "más de ", "mas de ", "más como ", "mas como ", "similar a ", "parecido a ",
            "more of ", "more like ", "more from ", "more ", "like ",
            "mais de ", "mais como ", "parecido com ",
            "plus de ", "plus comme ", "encore du ", "encore de ", "dans le style de ", "comme ",
            "mehr von ", "mehr wie ", "ähnlich wie ", "so wie ", "mehr ",
            "altro di ", "altro come ", "più come ", "simile a ", "come ",
            "больше похожего на ", "похожее на ", "похоже на ", "в стиле ", "больше ", "ещё ", "еще ",
            "更多类似", "更多", "类似", "もっと",
        )

        /**
         * What is searched for → the words that ask for it, in order. Focus and workout are their own
         * moods: folded into "chill" and "party" they got lo-fi beats for studying and dance pop for
         * the gym, which is close but not what was asked.
         */
        val VIBES = listOf(
            "focus" to listOf(
                "study", "focus", "work mode", "estudiar", "concentr", "trabaj", "trabalh", "étudier", "travail",
                "lernen", "konzentr", "arbeit", "studiare", "lavor", "учёб", "учеб", "сосредоточ", "концентр", "работ",
                "学习", "专注", "工作", "勉強", "集中", "作業",
            ),
            "workout" to listOf(
                "workout", "gym", "running", "entren", "correr", "treino", "treinar", "academia", "entraîn", "courir",
                "sport", "trainier", "training", "joggen", "allenament", "allenar", "palestra", "correre",
                "трениров", "пробежк", "спорт", "健身", "跑步", "运动", "筋トレ", "トレーニング", "運動", "ランニング",
            ),
            "chill" to listOf(
                "chill", "relax", "tranquil", "calm", "suave", "ruhig", "entspann", "rilass", "спокойн", "расслаб",
                "放松", "轻松", "安静", "落ち着", "リラックス", "ゆったり",
            ),
            "party" to listOf(
                "party", "energy", "hype", "dance", "energí", "fiesta", "baila", "energia", "festa", "dança", "dançar",
                "énergi", "fête", "soirée", "danser", "energie", "feier", "tanzen", "ballare", "энерги", "вечерин", "танц",
                "派对", "跳舞", "活力", "パーティー", "踊", "元気",
            ),
            "sad" to listOf(
                "sad", "rain", "triste", "melanc", "llov", "chuva", "pluie", "mélanc", "traurig", "melanch", "regen",
                "malincon", "pioggia", "груст", "меланх", "дожд", "悲伤", "忧郁", "下雨", "伤感", "悲し", "切な",
            ),
            "happy" to listOf(
                "happy", "good vibes", "feliz", "alegr", "joyeu", "heureu", "bonne humeur", "fröhlich", "glücklich",
                "gute laune", "allegr", "felice", "buonumore", "весел", "весёл", "радост", "хорошее настроение",
                "开心", "快乐", "好心情", "楽し", "ハッピー", "明るい",
            ),
        )
        val DISCOVERY = listOf(
            "discover", "new music", "surprise", "descubr", "nuevo", "sorpr", "descobr", "novidade", "découvr",
            "nouveau", "entdeck", "neue musik", "überrasch", "scopri", "nuova musica", "новое", "новую музыку", "открыт", "удиви",
            "发现", "新音乐", "惊喜", "新しい", "発見", "おまかせ",
        )
        val FAMILIAR = listOf(
            "familiar", "favorit", "my favor", "conocid", "lo de siempre", "favori", "preferit", "lieblings",
            "любим", "избранн", "喜欢的", "收藏", "お気に入り", "いつもの",
        )
    }
}
