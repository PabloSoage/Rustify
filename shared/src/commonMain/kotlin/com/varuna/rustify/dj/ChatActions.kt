package com.varuna.rustify.dj

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the chat with the DJ's model (Gemini Nano on the phone) can do in the app (4.8.1), besides
 * talking: play, queue, search, start a DJ mix and the transport buttons.
 *
 * The Prompt API has no function calling, so the model is asked for the same thing the DJ asks it
 * for: plain text plus one machine-readable line, here `ACTION: {"do": …}` at the end of the answer.
 * The app strips that line from what it shows and does the action itself — the model never touches
 * the player, it only says what the user asked for. One action per answer, and none for a question.
 */
sealed interface ChatAction {
    data class Play(val query: String) : ChatAction
    data class Queue(val query: String) : ChatAction
    data class Search(val query: String) : ChatAction
    data class Dj(val request: String) : ChatAction
    data object Pause : ChatAction
    data object Resume : ChatAction
    data object Next : ChatAction
    data object Previous : ChatAction
}

object ChatActions {
    private const val MARKER = "ACTION:"

    /**
     * The instructions that go before the conversation: who the assistant is and what it can do.
     * [device] is where the app runs ("this computer" on the desktop).
     */
    fun systemPrompt(nowPlaying: String?, upNext: List<String>, device: String = "this phone"): String = buildString {
        append("You are the music assistant inside Rustify, a music player app, running on ").append(device).append(". ")
        append("Talk about music normally. You can also control the app: when the user asks you to play, ")
        append("queue or find music, start a mix, or pause, resume or skip, answer with one short sentence ")
        append("and end with one last line exactly like this:\n")
        append("ACTION: {\"do\": \"play\", \"query\": \"Artist - Song\"}\n")
        append("\"do\" is one of: play (a song or an artist, then similar music), queue (add one song to ")
        append("the queue), search (show matching songs), dj (start a mix; put what it should be in ")
        append("\"request\"), pause, resume, next, previous. Use real artist and song names. ")
        append("Write ACTION only when the user asks for one of those things, never for a question.\n")
        append("Examples:\n")
        append("User: play something by Queen\nAssistant: Here's Queen.\nACTION: {\"do\": \"play\", \"query\": \"Queen\"}\n")
        append("User: put Hotel California next\nAssistant: Added.\nACTION: {\"do\": \"queue\", \"query\": \"Eagles - Hotel California\"}\n")
        append("User: make me a chill mix for studying\nAssistant: A calm mix coming up.\nACTION: {\"do\": \"dj\", \"request\": \"chill music for studying\"}\n")
        append("User: skip this one\nAssistant: Skipping.\nACTION: {\"do\": \"next\"}\n")
        nowPlaying?.let { append("Now playing: ").append(it).append(".\n") }
        if (upNext.isNotEmpty()) append("Up next: ").append(upNext.take(5).joinToString("; ")).append(".\n")
    }

    /**
     * What to show of an answer that may still be streaming: everything before the action line, so
     * the raw JSON never flashes on screen while it is being written.
     */
    fun visibleText(answer: String): String {
        val at = answer.indexOf(MARKER, ignoreCase = true)
        var shown = if (at >= 0) answer.substring(0, at) else answer
        // The marker itself arrives a few letters at a time: a last line that could still become it
        // ("AC", "ACTI") is held back too.
        val lastLine = shown.substringAfterLast('\n').trim().trimStart('`')
        if (at < 0 && '\n' in shown && lastLine.isNotEmpty() && MARKER.startsWith(lastLine, ignoreCase = true)) {
            shown = shown.substringBeforeLast('\n', "")
        }
        return shown.trimEnd().removeSuffix("`").trimEnd()
    }

    /**
     * Whether the user's message asks the app to do something, rather than asking a question. A
     * small model sometimes adds an action to a plain question — asked what album a cover was from,
     * Nano answered right and then searched for a mix of that question and the previous one — so
     * an action is only carried out when the message itself asks for one.
     */
    fun isRequest(message: String): Boolean {
        val m = message.lowercase()
        return REQUEST_WORDS.any { w -> if (w.first().code > 0x2fff) w in m else startsAWord(m, w) }
    }

    /** Not a regex: whether `\W` counts "é" or "ж" as a letter is not the same on every platform. */
    private fun startsAWord(text: String, word: String): Boolean {
        var at = text.indexOf(word)
        while (at >= 0) {
            if (at == 0 || !text[at - 1].isLetterOrDigit()) return true
            at = text.indexOf(word, at + 1)
        }
        return false
    }

    private val REQUEST_WORDS = listOf(
        // English
        "play", "put", "queue", "add", "find", "search", "look for", "show me", "skip", "next", "previous",
        "go back", "pause", "stop", "resume", "continue", "mix", "dj", "start",
        // Spanish
        "pon", "ponme", "reproduce", "toca", "añade", "agrega", "cola", "busca", "búscame", "encuentra",
        "salta", "siguiente", "anterior", "pausa", "detén", "sigue", "continúa", "reanuda", "mezcla", "haz",
        // Japanese
        "再生", "かけて", "流して", "追加", "キュー", "探して", "検索", "スキップ", "次の", "前の", "止めて",
        "一時停止", "再開", "ミックス",
        // Portuguese
        "toque", "coloque", "bota ", "adicion", "fila", "procur", "encontr", "pula", "próxima", "pare", "continue", "misture",
        // French
        "joue", "jouer", "mets", "mettre", "ajoute", "file d", "cherche", "trouve", "passe", "suivant", "précédent",
        "arrête", "reprends", "lance",
        // German
        "spiel", "leg", "füge", "hinzu", "warteschlange", "such", "finde", "überspring", "nächste", "vorherige",
        "stopp", "halt", "weiter", "starte",
        // Italian
        "riproduci", "suona", "metti", "aggiungi", "coda", "cerca", "trova", "salta", "prossim", "successiv", "precedente",
        "ferma", "riprendi", "avvia",
        // Russian
        "включи", "сыграй", "поставь", "добавь", "очередь", "найди", "поищи", "пропусти", "следующ", "предыдущ",
        "останови", "пауз", "продолжи", "микс", "запусти",
        // Chinese
        "播放", "放一", "来点", "来一", "添加", "加入", "队列", "搜索", "查找", "找一", "跳过", "下一首", "上一首", "暂停", "停止", "继续", "混音",
    )

    /** The action a finished answer asks for, or null when there is none or it cannot be read. */
    fun parse(answer: String): ChatAction? {
        val at = answer.lastIndexOf(MARKER, ignoreCase = true)
        if (at < 0) return null
        val json = DjPrompt.extractJsonObject(answer.substring(at + MARKER.length)) ?: return null
        val obj = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
        fun field(name: String) = ((obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").trim()
        val query = field("query")
        val request = field("request").ifEmpty { query }
        return when (field("do").lowercase()) {
            "play" -> query.takeIf { it.isNotEmpty() }?.let { ChatAction.Play(it) }
            "queue" -> query.takeIf { it.isNotEmpty() }?.let { ChatAction.Queue(it) }
            "search" -> query.takeIf { it.isNotEmpty() }?.let { ChatAction.Search(it) }
            "dj" -> request.takeIf { it.isNotEmpty() }?.let { ChatAction.Dj(it) }
            "pause" -> ChatAction.Pause
            "resume", "play_pause" -> ChatAction.Resume
            "next", "skip" -> ChatAction.Next
            "previous", "back" -> ChatAction.Previous
            else -> null
        }
    }
}
