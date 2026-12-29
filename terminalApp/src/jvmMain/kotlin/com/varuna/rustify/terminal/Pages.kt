package com.varuna.rustify.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.player.PlaybackContext

/** A row of a [Page]: a song, something that opens, something that is done, or a heading over others. */
class Entry(
    val title: String,
    val detail: String = "",
    val right: String = "",
    val track: FullTrack? = null,
    val cover: String? = null,
    val heading: Boolean = false,
    val open: (() -> Page)? = null,
    val run: (() -> Unit)? = null,
) {
    val chosen: Boolean get() = !heading && (track != null || open != null || run != null)
}

/**
 * A list on the screen. [rows] is read each time it is drawn, so what the library, the queue or the downloads
 * do is seen as it happens; [load] is what has to be asked for, once, when it opens.
 */
class Page(
    val title: String,
    val context: PlaybackContext? = null,
    /** Songs play from here on with the ones after them, instead of one alone. */
    val plays: Boolean = true,
    val load: (suspend Page.() -> Unit)? = null,
    private val live: (Page.() -> List<Entry>)? = null,
) {
    var loaded by mutableStateOf<List<Entry>?>(null)
    var problem by mutableStateOf<String?>(null)
    var asked = false
    var filter by mutableStateOf("")
    var cursor by mutableIntStateOf(0)
    var top by mutableIntStateOf(0)

    /** Null while it is being asked for. */
    fun rows(): List<Entry>? {
        val all = live?.invoke(this) ?: loaded ?: return null
        if (filter.isBlank()) return all
        val words = fold(filter).split(' ').filter { it.isNotEmpty() }
        return all.filter { row -> !row.heading && fold("${row.title} ${row.detail}").let { text -> words.all { it in text } } }
    }

    /** The cursor [by] rows further, past the headings, and the window of [height] rows after it. */
    fun move(by: Int, height: Int) {
        val rows = rows().orEmpty()
        if (rows.isEmpty()) return
        var to = (cursor + by).coerceIn(0, rows.lastIndex)
        val step = if (by < 0) -1 else 1
        while (to in rows.indices && !rows[to].chosen) to += step
        if (to !in rows.indices) to = if (step < 0) rows.indexOfFirst { it.chosen } else rows.indexOfLast { it.chosen }
        if (to >= 0) cursor = to
        show(height, rows)
    }

    fun show(height: Int, rows: List<Entry> = rows().orEmpty()) {
        if (rows.isEmpty()) { top = 0; return }
        cursor = cursor.coerceIn(0, rows.lastIndex)
        if (!rows[cursor].chosen) rows.withIndex().drop(cursor).firstOrNull { it.value.chosen }?.let { cursor = it.index }
        val first = if (cursor > 0 && rows[cursor - 1].heading) cursor - 1 else cursor
        top = when {
            first < top -> first
            cursor >= top + height -> cursor - height + 1
            else -> top
        }.coerceIn(0, maxOf(0, rows.size - height))
    }

    val selected: Entry? get() = rows()?.getOrNull(cursor)?.takeIf { it.chosen }
}

private val ACCENTS = Regex("\\p{Mn}+")

/** For finding: `bjork` finds `Björk`. */
internal fun fold(text: String): String =
    ACCENTS.replace(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD), "").lowercase()
