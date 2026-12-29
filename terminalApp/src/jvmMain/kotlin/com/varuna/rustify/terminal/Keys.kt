package com.varuna.rustify.terminal

/** What the person does, as the screens hear it. */
sealed interface Input {
    /** [name] is the character itself, or `Enter`, `Up`, `F1`…; [text] what it writes, if it writes. */
    data class Key(val name: String, val text: String? = null, val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false) : Input
    data class Paste(val text: String) : Input
    /** Counted from 0, from the top left. */
    data class Click(val x: Int, val y: Int) : Input
    data class Wheel(val x: Int, val y: Int, val up: Boolean) : Input
}

/**
 * What a terminal sends, as [Input]. Our own, and not the library's: that one throws at any key outside ASCII (an `ñ`
 * closed the program), and on Windows it calls Java from the wrong thread and takes the whole process with it.
 */
class Keyboard(private val onInput: (Input) -> Unit, private val onAnswer: (String) -> Unit = {}) {
    private var pending = ByteArray(0)
    private var pasted: StringBuilder? = null

    /** [bytes] as they came; a sequence may be cut anywhere, and the rest comes with the next ones. */
    fun read(bytes: ByteArray) {
        pending += bytes
        while (pending.isNotEmpty()) {
            val taken = one()
            if (taken == 0) return
            pending = pending.copyOfRange(taken, pending.size)
        }
    }

    /** Nothing else came for a moment: an Escape alone was the key. */
    fun settle() {
        if (pending.isEmpty()) return
        val alone = pending.size == 1 && pending[0] == ESC
        pending = ByteArray(0)
        if (alone) key("Escape")
    }

    /** How many bytes of [pending] the first thing in it takes, once said; 0 when it is not whole yet. */
    private fun one(): Int {
        val first = pending[0].toInt() and 0xFF
        if (first == 0x1B) return sequence()
        val size = when { first < 0x80 -> 1; first >= 0xF0 -> 4; first >= 0xE0 -> 3; first >= 0xC0 -> 2; else -> return 1 }
        if (pending.size < size) return 0
        if (size > 1 || first in 32..126) {
            text(String(pending, 0, size, Charsets.UTF_8))
            return size
        }
        plain(first)
        return 1
    }

    private fun plain(code: Int, alt: Boolean = false) = when (code) {
        9 -> key("Tab", alt = alt)
        10, 13 -> if (pasted != null) text("\n") else key("Enter", alt = alt)
        8, 127 -> key("Backspace", alt = alt)
        0 -> key(" ", ctrl = true)
        in 1..26 -> key(('a' + code - 1).toString(), ctrl = true, alt = alt)
        else -> Unit
    }

    private fun sequence(): Int {
        if (pending.size < 2) return 0
        return when (val kind = pending[1].toInt().toChar()) {
            '[' -> {
                val end = (2 until pending.size).firstOrNull { pending[it] in 0x40..0x7E } ?: return if (pending.size > 64) 1 else 0
                control(String(pending, 2, end - 2, Charsets.ISO_8859_1), pending[end].toInt().toChar())
                end + 1
            }
            'O' -> {
                if (pending.size < 3) return 0
                named(pending[2].toInt().toChar(), 1)
                3
            }
            // An answer of the terminal's, up to its ESC \ (or a bell).
            '_', ']', 'P' -> {
                val end = (2 until pending.size).firstOrNull { pending[it].toInt() == 7 || pending[it] == ESC && it + 1 < pending.size && pending[it + 1].toInt() == '\\'.code }
                    ?: return if (pending.size > 4096) 1 else 0
                onAnswer(kind + String(pending, 2, end - 2, Charsets.ISO_8859_1))
                if (pending[end].toInt() == 7) end + 1 else end + 2
            }
            '\u001b' -> { key("Escape"); 1 }
            else -> {
                if (kind.code in 32..126) key(kind.toString(), alt = true) else plain(kind.code, alt = true)
                2
            }
        }
    }

    private fun control(body: String, last: Char) {
        if (body.startsWith("<")) return mouse(body.drop(1).split(';').map { it.toIntOrNull() ?: return }, last)
        if (body.startsWith("?")) return onAnswer("[$body$last")
        val numbers = body.split(';').map { it.toIntOrNull() ?: 0 }
        val with = numbers.getOrElse(1) { 1 }
        when {
            last != '~' -> named(last, with)
            numbers[0] == 200 -> pasted = StringBuilder()
            numbers[0] == 201 -> pasted?.let { pasted = null; onInput(Input.Paste(it.toString())) }
            else -> TILDE[numbers[0]]?.let { key(it, with) }
        }
    }

    private fun named(last: Char, with: Int) {
        if (last == 'Z') return key("Tab", shift = true)
        LETTERS[last]?.let { key(it, with) }
    }

    private fun mouse(said: List<Int>, last: Char) {
        if (said.size < 3 || last != 'M') return
        val (button, x, y) = said
        when (button) {
            0 -> onInput(Input.Click(x - 1, y - 1))
            64, 65 -> onInput(Input.Wheel(x - 1, y - 1, up = button == 64))
        }
    }

    /** [with]: 1, and 1 more with Shift, 2 with Alt, 4 with Control. */
    private fun key(name: String, with: Int) = (with - 1).let { key(name, ctrl = it and 4 != 0, alt = it and 2 != 0, shift = it and 1 != 0) }

    private fun key(name: String, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false) {
        if (pasted == null) onInput(Input.Key(name, null, ctrl, alt, shift))
    }

    private fun text(said: String) {
        pasted?.append(said) ?: onInput(Input.Key(said, said))
    }

    private companion object {
        const val ESC = 0x1B.toByte()
        val LETTERS = mapOf(
            'A' to "Up", 'B' to "Down", 'C' to "Right", 'D' to "Left", 'H' to "Home", 'F' to "End", 'P' to "F1", 'Q' to "F2", 'R' to "F3", 'S' to "F4",
        )
        val TILDE = mapOf(
            1 to "Home", 2 to "Insert", 3 to "Delete", 4 to "End", 5 to "PageUp", 6 to "PageDown", 7 to "Home", 8 to "End",
            11 to "F1", 12 to "F2", 13 to "F3", 14 to "F4", 15 to "F5", 17 to "F6", 18 to "F7", 19 to "F8", 20 to "F9", 21 to "F10", 23 to "F11", 24 to "F12",
        )
    }
}
