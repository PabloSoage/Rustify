package com.varuna.rustify.terminal

import com.jakewharton.mosaic.Mosaic
import com.jakewharton.mosaic.terminal.AnsiLevel
import com.jakewharton.mosaic.terminal.Event
import com.jakewharton.mosaic.terminal.Terminal
import com.jakewharton.mosaic.tty.Tty
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileDescriptor
import java.io.FileInputStream
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val ESC = "\u001b"
private const val CSI = "$ESC["

/** Writes the rows that changed and nothing else: over ssh a whole screen per second of a clock is felt. */
class Painter(private val ansi: AnsiLevel, private val columns: () -> Int, private val write: (String) -> Unit) {
    private var shown = emptyList<String>()

    fun forget() { shown = emptyList() }

    /** What to send for the screen to read [rows]; empty when it already does. */
    fun difference(rows: List<String>): String = buildString {
        rows.forEachIndexed { y, row ->
            if (shown.getOrNull(y) == row) return@forEachIndexed
            append("$CSI${y + 1};1H").append(row.replace(WIDE_REST.toString(), "")).append("${CSI}0m")
            // Never in a full row: the cursor waits on its last cell, and that one would go.
            if (widthShown(row) < columns()) append("${CSI}K")
        }
        for (y in rows.size until shown.size) append("$CSI${y + 1};1H${CSI}2K")
        shown = rows
    }

    fun paint(mosaic: Mosaic) {
        val canvas = mosaic.draw()
        val rows = List(canvas.height) { y -> StringBuilder().also { canvas.appendRowTo(it, y, ansi, false) }.toString() }
        difference(rows).takeIf { it.isNotEmpty() }?.let { write("${CSI}?2026h$it${CSI}?2026l") }
    }

    private fun widthShown(row: String): Int = STYLES.replace(row, "").let { it.codePointCount(0, it.length) }

    private companion object {
        val STYLES = Regex("\u001b\\[[0-9;:]*m")
    }
}

/** A cover drawn by the terminal itself, where it can (kitty's protocol: kitty, Ghostty, WezTerm, Konsole). */
data class Picture(val x: Int, val y: Int, val columns: Int, val rows: Int, val png: ByteArray) {
    override fun equals(other: Any?) = other is Picture && x == other.x && y == other.y && columns == other.columns && rows == other.rows && png === other.png
    override fun hashCode() = 31 * (31 * x + y) + png.size
}

internal fun kitty(picture: Picture?): String = buildString {
    append("${ESC}_Ga=d,d=A,q=2$ESC\\")
    picture ?: return@buildString
    append("${ESC}7$CSI${picture.y + 1};${picture.x + 1}H")
    val pieces = Base64.getEncoder().encodeToString(picture.png).chunked(4096)
    pieces.forEachIndexed { i, piece ->
        val more = if (i < pieces.lastIndex) 1 else 0
        val head = if (i == 0) "a=T,f=100,q=2,C=1,c=${picture.columns},r=${picture.rows},m=$more" else "m=$more,q=2"
        append("${ESC}_G$head;$piece$ESC\\")
    }
    append("${ESC}8")
}

/**
 * Runs [content] over the whole terminal until [quit] says so, and leaves it as it was. False when there is no
 * terminal to draw on (a pipe, a service).
 */
suspend fun runOnTerminal(
    onInput: (Input) -> Unit,
    picture: () -> Picture?,
    quit: () -> Boolean,
    ready: (drawsPictures: Boolean) -> Unit,
    content: @Composable (columns: Int, rows: Int) -> Unit,
): Boolean = coroutineScope {
    val tty = Tty.tryBind() ?: return@coroutineScope false
    if (!tty.isStdinTty() || !tty.isStdoutTty()) { tty.close(); return@coroutineScope false }
    fun write(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var from = 0
        while (from < bytes.size) from += tty.write(bytes, from, bytes.size - from).also { if (it <= 0) return }
    }
    // The other screen, the mouse and marked pastes. What puts them back also runs when the program is told to end.
    val back = "${CSI}?1006l${CSI}?1000l${CSI}?2004l${ESC}_Ga=d,d=A,q=2$ESC\\${CSI}?25h${CSI}?1049l"
    val hook = Thread { write(back) }
    Runtime.getRuntime().addShutdownHook(hook)
    tty.enableRawMode()
    var reading = true
    val inputs = Channel<Input>(Channel.UNLIMITED)
    val answers = Channel<String>(Channel.UNLIMITED)
    val reader = thread(name = "rustify-keys", isDaemon = true) {
        val keyboard = Keyboard({ inputs.trySend(it) }, { answers.trySend(it) })
        // There the library keeps half of every letter that is not English; Windows itself gives them whole.
        if (WINDOWS) return@thread readItself(keyboard) { inputs.trySend(Input.Key("c", ctrl = true)) }
        val buffer = ByteArray(4096)
        while (reading) {
            // A terminal that went away: what reads it is over, and so is the program.
            val n = runCatching { tty.readWithTimeout(buffer, 0, buffer.size, 40) }.getOrDefault(-1)
            if (n < 0) { inputs.trySend(Input.Key("c", ctrl = true)); break }
            if (n == 0) keyboard.settle() else keyboard.read(buffer.copyOf(n))
        }
    }
    try {
        write("${CSI}?1049h${CSI}2J${CSI}?25l${CSI}?1000h${CSI}?1006h${CSI}?2004h")
        // A picture of one dot, only to be asked about, and then what every terminal answers: whoever says
        // nothing of the first by then draws none.
        write("${ESC}_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA$ESC\\${CSI}c")
        var draws = false
        withTimeoutOrNull(500) { for (said in answers) { if (said.startsWith("_Gi=31;OK")) draws = true; if (said.startsWith("[")) break } }
        ready(draws)
        val size = MutableStateFlow(sizeOf(tty))
        val painter = Painter(coloursOf(System.getenv()), { size.value.columns }, ::write)
        val frames = BroadcastFrameClock()
        val mosaic = Mosaic(coroutineContext + frames, { painter.paint(it) }, Drawn(size, coloursOf(System.getenv())))
        val keys = launch { for (input in inputs) onInput(input) }
        mosaic.setContent {
            val now by size.collectAsState()
            content(now.columns, now.rows)
        }
        var drawn: Picture? = null
        var turn = 0
        while (isActive && !quit()) {
            // Asked for, as Windows tells of a new size only through the library's broken way.
            if (++turn % 6 == 0) sizeOf(tty).let { if (it != size.value) { size.value = it; painter.forget(); drawn = null; write("${CSI}2J") } }
            frames.sendFrame(System.nanoTime())
            val wanted = picture()
            if (draws && wanted != drawn) { write(kitty(wanted)); drawn = wanted }
            delay(FRAME_MS)
        }
        keys.cancel(); mosaic.cancel()
    } finally {
        reading = false
        runCatching { tty.interruptRead() }
        reader.join(500)
        runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
        write(back)
        tty.reset()
        tty.close()
    }
    true
}

internal val WINDOWS = System.getProperty("os.name").startsWith("Windows")

/** What is typed, as Windows gives it; [gone] when there is no more. A second thread says when an Escape was the key. */
private fun readItself(keyboard: Keyboard, gone: () -> Unit) {
    val typed = LinkedBlockingQueue<ByteArray>()
    thread(name = "rustify-keys-in", isDaemon = true) {
        val stdin = FileInputStream(FileDescriptor.`in`)
        val buffer = ByteArray(4096)
        while (true) {
            val n = runCatching { stdin.read(buffer) }.getOrDefault(-1)
            typed.put(if (n > 0) buffer.copyOf(n) else ByteArray(0))
            if (n <= 0) break
        }
    }
    while (true) {
        val bytes = typed.poll(40, TimeUnit.MILLISECONDS)
        if (bytes == null) keyboard.settle() else if (bytes.isEmpty()) return gone() else keyboard.read(bytes)
    }
}

private fun sizeOf(tty: Tty): Terminal.Size =
    runCatching { tty.currentSize() }.getOrNull()?.takeIf { it.size >= 2 && it[0] > 0 && it[1] > 0 }?.let { Terminal.Size(it[0], it[1]) } ?: Terminal.Size.Default

/** The colours it can show, as terminals say it. Windows' own have shown them all for years. */
internal fun coloursOf(env: Map<String, String>): AnsiLevel {
    val term = env["TERM"].orEmpty()
    return when {
        env["NO_COLOR"]?.isNotEmpty() == true || term == "dumb" -> AnsiLevel.NONE
        env["COLORTERM"] in setOf("truecolor", "24bit") || "SystemRoot" in env || term == "xterm-kitty" || "ghostty" in term || "direct" in term -> AnsiLevel.TRUECOLOR
        "256" in term -> AnsiLevel.ANSI256
        else -> AnsiLevel.ANSI16
    }
}

/** What Mosaic is told of the terminal: its size and its colours. The keys are ours ([Keyboard]). */
private class Drawn(size: StateFlow<Terminal.Size>, colours: AnsiLevel) : Terminal {
    override val name = "rustify"
    override val interactive = true
    override val events = Channel<Event>()
    override val state = object : Terminal.State {
        override val focused = MutableStateFlow(true)
        override val theme = MutableStateFlow(Terminal.Theme.Unknown)
        override val size = size
    }
    override val capabilities = object : Terminal.Capabilities {
        override val ansiLevel = colours
        override val cursorVisibility = true
        override val focusEvents = false
        override val inBandResizeEvents = false
        override val kittyGraphics = false
        override val kittyKeyboard = false
        override val kittyNotifications = false
        override val kittyPointerShape = false
        override val kittyTextSizingScale = false
        override val kittyTextSizingWidth = false
        override val kittyUnderline = false
        override val synchronizedOutput = true
        override val themeEvents = false
    }
    override fun close() = Unit
}

private const val FRAME_MS = 33L
