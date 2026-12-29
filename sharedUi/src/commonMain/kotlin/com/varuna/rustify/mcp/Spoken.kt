// sharedUi/src/commonMain/kotlin/com/varuna/rustify/mcp/Spoken.kt
package com.varuna.rustify.mcp

/** What somebody says aloud, in the app's languages, as one of the [Orders]: a button by its name, or what to play. */
internal object Spoken {
    private val NEXT = words("next", "skip", "siguiente", "salta", "pasa", "nächster", "nächstes", "weiter", "suivant", "suivante", "avanti", "prossima", "prossimo", "successivo", "próxima", "próximo", "seguinte", "следующая", "дальше", "次", "次の曲", "下一首", "下一曲")
    private val PREVIOUS = words("previous", "back", "anterior", "atrás", "vorheriger", "zurück", "précédent", "précédente", "precedente", "indietro", "предыдущая", "назад", "前", "前の曲", "上一首", "上一曲")
    private val PAUSE = words("pause", "stop", "pausa", "para", "stopp", "arrête", "ferma", "пауза", "стоп", "停止", "一時停止", "止めて", "暂停")
    private val PLAY = words("play", "resume", "continue", "continúa", "sigue", "reproduce", "dale", "weiterspielen", "abspielen", "reprends", "lecture", "riprendi", "continua", "играй", "продолжай", "再生", "播放", "继续")
    private val LIKE = words("like", "love", "me gusta", "gefällt mir", "j'aime", "mi piace", "gosto", "нравится", "お気に入り", "喜欢")
    private val LIST = words("playlist", "the playlist", "my playlist", "lista", "la lista", "mi lista", "die playlist", "la playlist", "a playlist", "плейлист", "プレイリスト", "歌单", "播放列表")

    /** What goes before the name of a song. */
    private val ASKING = listOf("play me", "play", "put on", "ponme", "pon", "reproduce", "toca", "quiero oír", "quiero escuchar", "spiele", "spiel", "mets", "joue", "metti", "riproduci", "suona", "põe", "coloca", "tocar", "включи", "поставь", "播放", "放")
    /** Languages that ask at the end. */
    private val ASKED = listOf("をかけて", "を再生して", "を再生", "を流して", "かけて")

    private fun words(vararg all: String) = all.toSet()

    fun order(said: String): List<String> {
        val text = said.trim().trim('.', '!', '?', '¡', '¿', '。', '！', ',').lowercase()
        // Short, it is a button: "stop" and not a song called "Stop! In the Name of Love".
        val button = when (text.substringBefore(" rustify").trim()) {
            in NEXT -> "next"
            in PREVIOUS -> "previous"
            in PAUSE -> "pause"
            in PLAY -> "play"
            in LIKE -> "like"
            else -> null
        }
        if (button != null) return listOf(button)
        val before = ASKING.sortedByDescending { it.length }.firstOrNull { text.startsWith("$it ") || (it.first() > '⺀' && text.startsWith(it)) }
        var what = if (before != null) text.removePrefix(before).trim() else ASKED.firstOrNull { text.endsWith(it) }?.let { text.removeSuffix(it).trim() } ?: text
        val list = LIST.sortedByDescending { it.length }.firstOrNull { what.startsWith("$it ") }
        if (list != null) return listOf("playlist", what.removePrefix(list).trim())
        // "a song by": the search does without it.
        what = what.removePrefix("la canción ").removePrefix("the song ").trim()
        return listOf("play", what)
    }
}
