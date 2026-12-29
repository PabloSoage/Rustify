package com.varuna.rustify.terminal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.jakewharton.mosaic.text.AnnotatedString
import com.jakewharton.mosaic.text.SpanStyle
import com.jakewharton.mosaic.text.buildAnnotatedString
import com.jakewharton.mosaic.text.withStyle
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Text
import com.jakewharton.mosaic.ui.TextStyle
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

private val accent: Color get() = AccentColor.let { Color(it.red, it.green, it.blue) }
private val dim = Color(140, 140, 140)

/** Without them a cover made of blocks says nothing. */
private val colours = coloursOf(System.getenv()) != com.jakewharton.mosaic.terminal.AnsiLevel.NONE

private fun plain(text: String) = buildAnnotatedString { append(text) }

/** A row being put together: pieces of a style each, and never more than its cells. */
class Row(val width: Int) {
    private val pieces = mutableListOf<Pair<SpanStyle?, AnnotatedString>>()
    var used = 0
        private set

    fun put(text: String, color: Color = Color.Unspecified, style: TextStyle = TextStyle.Unspecified, cells: Int = widthOf(text), toRight: Boolean = false): Row {
        val n = min(cells, width - used)
        if (n > 0) { pieces += SpanStyle(color = color, textStyle = style) to plain(fit(text, n, toRight)); used += n }
        return this
    }

    fun drawn(text: AnnotatedString, cells: Int): Row { if (cells <= width - used) { pieces += null to text; used += cells }; return this }
    fun to(column: Int): Row = put("", cells = column - used)

    fun build(): AnnotatedString = buildAnnotatedString {
        pieces.forEach { (style, text) -> if (style == null) append(text) else withStyle(style) { append(text) } }
    }
}

/** How [width] by [height] cells are shared out. */
class Places(val width: Int, val height: Int) {
    val body = max(1, height - 6)
    /** The cover's side, when there is room beside the list. */
    val cover = if (width >= 84 && body >= 12) min(width / 3, (body - 6) * 2).coerceAtMost(48) else 0
    val list = if (cover > 0) width - cover - 3 else width
}

@Composable
fun TuiScreen(tui: Tui, width: Int, height: Int, drawsPictures: Boolean, onPicture: (Picture?) -> Unit) {
    val at = Places(width, height)
    val st by tui.player.state.collectAsState()
    val playing = st.currentTrack
    val page = tui.page
    LaunchedEffect(page) { tui.ask(page) }
    LaunchedEffect(playing?.id, tui.place) { if (tui.place == Place.LYRICS) playing?.let(tui::askLyrics) }
    val bars = remember { mutableStateOf(FloatArray(0)) }
    if (at.cover > 0) LaunchedEffect(st.isPlaying, at.cover) {
        val tap = tui.services.audioLab ?: return@LaunchedEffect
        tap.onVisibilityChanged(true)
        try {
            while (st.isPlaying) {
                val now = spectrum(tap.latestSamples(2048), tap.sampleRate, at.cover / 2)
                val before = bars.value
                bars.value = FloatArray(now.size) { max(now[it], (before.getOrNull(it) ?: 0f) - 0.08f) }
                delay(50)
            }
            bars.value = FloatArray(0)
        } finally {
            tap.onVisibilityChanged(false)
        }
    }

    // The chosen row's cover while looking through a list, and otherwise the one that sounds.
    val url = if (tui.place == Place.LYRICS || tui.place == Place.QUEUE) playing?.effectiveCoverUrl() else page.selected?.cover ?: playing?.effectiveCoverUrl()
    val image = if (at.cover > 0 && (drawsPictures || colours)) tui.covers.of(url) else null
    val x = at.list + 3
    SideEffect {
        tui.height = at.body
        tui.hits = hits(tui, at)
        onPicture(if (drawsPictures && image != null && !tui.help) tui.covers.png(url)?.let { Picture(x, 2, at.cover, at.cover / 2, it) } else null)
    }
    page.show(at.body)
    val left = if (tui.help) help(at.list, at.body) else if (tui.place == Place.LYRICS) lyrics(tui, at.list, at.body) else list(tui, page, at.list, at.body)
    val right = if (at.cover == 0) null else {
        val art = image?.let { if (drawsPictures) List(at.cover / 2) { plain(" ".repeat(at.cover)) } else halfBlocks(it, at.cover, at.cover / 2) }
        val chosen = page.selected?.takeIf { tui.place != Place.LYRICS && tui.place != Place.QUEUE }
        side(at, art, chosen?.title ?: playing?.name.orEmpty(), chosen?.detail ?: playing?.artists?.joinToString(", ") { it.name }.orEmpty(), bars.value)
    }

    Column {
        Text(tabs(tui, width))
        Text(Row(width).put(" " + tui.path.joinToString(" › "), dim).put(if (page.filter.isNotEmpty()) "  / ${page.filter}" else "", accent).to(width).build())
        for (y in 0 until at.body) {
            val row = left.getOrNull(y) ?: plain(" ".repeat(at.list))
            Text(if (right == null) row else buildAnnotatedString { append(row); append("   "); append(right.getOrNull(y) ?: plain(" ".repeat(at.cover))) })
        }
        val liked = playing != null && tui.isLiked(playing)
        Text(Row(width).put(if (st.isBuffering) " … " else if (st.isPlaying) " ▶ " else " ⏸ ", accent).put(playing?.name ?: "Rustify", style = TextStyle.Bold, cells = min(widthOf(playing?.name ?: "Rustify"), width / 2))
            .put("  " + playing?.artists?.joinToString(", ") { it.name }.orEmpty(), dim).put(if (liked) "  ♥" else "", accent).to(width).build())
        Text(progress(st.positionMs, st.durationMs, width))
        val mode = listOfNotNull("⤨".takeIf { st.isShuffle }, "↻".takeIf { st.isRepeat }, "⌂ → ${Words[Res.string.settings_casting]}".takeIf { tui.player.isCasting }).joinToString("  ")
        val volume = "${(tui.queue.ui.collectAsState().value.volume * 100).toInt()} % "
        Text(Row(width).put(if (st.isError) " " + st.errorMessage else " $mode", if (st.isError) Color(255, 110, 110) else accent, cells = width - widthOf(volume)).put(volume, dim).build())
        Text(foot(tui, width))
    }
}

private fun tabs(tui: Tui, width: Int) = Row(width).apply {
    Place.entries.forEach { p -> put(tab(p), if (p == tui.place) accent else dim, if (p == tui.place) TextStyle.Bold + TextStyle.Invert else TextStyle.Unspecified) }
    to(width)
}.build()

private fun tab(p: Place) = " ${p.key} ${Words[p.word]} "

private fun hits(tui: Tui, at: Places): (Int, Int) -> Tui.Hit? = hit@{ x, y ->
    when {
        y == 0 -> { var from = 0; Place.entries.forEach { p -> from += widthOf(tab(p)); if (x < from) return@hit Tui.Hit.Go(p) }; null }
        y in 2 until 2 + at.body && x < at.list -> (tui.page.top + y - 2).takeIf { tui.page.rows()?.getOrNull(it)?.chosen == true && !tui.help && tui.place != Place.LYRICS }?.let { Tui.Hit.Row(it) }
        y == 2 + at.body -> Tui.Hit.PlayPause
        y == 3 + at.body -> bar(at.width).let { (from, cells) -> if (x in from until from + cells) Tui.Hit.Seek((x - from + 0.5f) / cells) else null }
        else -> null
    }
}

/** Where the progress bar starts and how long it is, between its two times. */
private fun bar(width: Int) = 9 to max(1, width - 18)

internal fun progress(position: Long, duration: Long, width: Int): AnnotatedString {
    val (_, cells) = bar(width)
    val eighths = if (duration <= 0) 0 else (position.coerceIn(0, duration) * cells * 8 / duration).toInt()
    val full = eighths / 8
    val part = if (full < cells && eighths % 8 > 0) "▏▎▍▌▋▊▉"[eighths % 8 - 1].toString() else ""
    return Row(width).put(clock(position), dim, cells = 8, toRight = true).put(" ").put("█".repeat(full) + part, accent)
        .put("─".repeat(max(0, cells - full - part.length)), Color(70, 70, 70)).put(" ").put(if (duration > 0) clock(duration) else "", dim, cells = 8).build()
}

private fun list(tui: Tui, page: Page, width: Int, height: Int): List<AnnotatedString> {
    page.problem?.let { said -> return wrap(said, width - 2).map { Row(width).put(" $it", Color(255, 110, 110)).to(width).build() } }
    val rows = page.rows() ?: return listOf(Row(width).put(" " + Words[Res.string.common_loading], dim).to(width).build())
    if (rows.isEmpty()) return listOf(Row(width).put(" " + Words[if (page === tui.page && tui.place == Place.QUEUE) Res.string.queue_empty else Res.string.ytm_no_results], dim).to(width).build())
    val playing = tui.player.state.value.currentTrack?.id
    return rows.drop(page.top).take(height).mapIndexed { i, e ->
        val here = page.top + i == page.cursor
        val row = Row(width)
        if (e.heading) return@mapIndexed row.put(" " + e.title, accent, TextStyle.Bold).to(width).build()
        val edge = widthOf(e.right) + if (e.right.isEmpty()) 1 else 2
        val room = max(4, width - edge - 2)
        val title = if (e.detail.isEmpty()) room else min(widthOf(e.title), max(room * 3 / 5, room - widthOf(e.detail) - 2))
        val style = if (here) TextStyle.Invert else TextStyle.Unspecified
        val sounds = e.track?.id != null && e.track.id == playing
        row.put(if (here) "▌ " else "  ", accent).put(e.title, if (sounds) accent else Color.Unspecified, style, cells = title)
            .put(if (e.detail.isEmpty()) "" else "  " + e.detail, dim, style, cells = max(0, room - title))
        row.put(e.right, dim, style, cells = width - row.used - 1, toRight = true).to(width).build()
    }
}

private fun lyrics(tui: Tui, width: Int, height: Int): List<AnnotatedString> {
    val st = tui.player.state.value
    val id = st.currentTrack?.id ?: return emptyList()
    val found = tui.player.preloadedLyrics.value?.takeIf { tui.player.preloadedLyricsTrackId == id } ?: tui.lyrics[id]
    fun centred(text: String, color: Color, style: TextStyle = TextStyle.Unspecified) = Row(width).put("", cells = max(0, (width - widthOf(text)) / 2)).put(text, color, style).to(width).build()
    if (found == null) return listOf(centred(Words[Res.string.lyrics_not_found], dim))
    if (found.synced.isEmpty()) return found.plain.orEmpty().lines().flatMap { wrap(it, width - 4) }.drop(tui.page.top).take(height).map { centred(it, Color.Unspecified) }
    val now = found.synced.indexOfLast { it.timeMs <= st.positionMs }
    val rows = found.synced.flatMapIndexed { i, line -> wrap(line.text.ifBlank { "♪" }, width - 4).map { i to it } }
    val middle = rows.indexOfFirst { it.first == max(0, now) }
    val from = (middle - height / 3).coerceIn(0, max(0, rows.size - height))
    return rows.drop(from).take(height).map { (i, text) -> centred(text, if (i == now) accent else if (i < now) Color(100, 100, 100) else Color.Unspecified, if (i == now) TextStyle.Bold else TextStyle.Unspecified) }
}

private fun help(width: Int, height: Int): List<AnnotatedString> = Words[Res.string.tui_help].lines().take(height).map { line ->
    val (key, does) = line.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
    Row(width).put("  ").put(key, accent, TextStyle.Bold, cells = 12).put(does).to(width).build()
}

private fun side(at: Places, art: List<AnnotatedString>?, title: String, detail: String, bars: FloatArray): List<AnnotatedString> = buildList {
    addAll(art ?: List(at.cover / 2) { plain(" ".repeat(at.cover)) })
    add(plain(" ".repeat(at.cover)))
    add(Row(at.cover).put(title, style = TextStyle.Bold).to(at.cover).build())
    add(Row(at.cover).put(detail, dim).to(at.cover).build())
    val tall = min(6, at.body - size - 1)
    for (y in tall downTo 1) add(Row(at.cover).put(bars.joinToString("") { v ->
        val eighths = (v * tall * 8).toInt() - (y - 1) * 8
        if (eighths <= 0) "  " else "▁▂▃▄▅▆▇█"[min(8, eighths) - 1] + " "
    }, accent).to(at.cover).build())
}

private fun foot(tui: Tui, width: Int): AnnotatedString {
    val p = tui.prompt ?: return Row(width).put(" " + (tui.note ?: Words[Res.string.tui_hint]), if (tui.note != null) accent else dim).to(width).build()
    val text = if (p.secret) "•".repeat(p.text.length) else p.text
    // Its end is what is being written: when it does not fit, the start goes.
    var shown = text
    while (widthOf(shown) > width - widthOf(p.label) - 5) shown = shown.substring(shown.offsetByCodePoints(0, 1))
    return Row(width).put(" ${p.label}: ", accent, TextStyle.Bold).put(shown).put("▏", accent).to(width).build()
}
