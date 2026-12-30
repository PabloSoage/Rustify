package com.varuna.rustify.ui

import com.varuna.rustify.platform.Log
import java.io.File

/**
 * Rustify starts when the user signs in, if Settings says so. Written and deleted by the switch and by nothing else.
 *
 * - **Windows**: this user's `Run` key, which is what the Task Manager lists under start-up apps.
 * - **Linux**: an entry in `~/.config/autostart`.
 * - **macOS**: an agent in `~/Library/LaunchAgents`.
 */
class StartWithSystem(
    private val os: String,
    private val home: File,
    private val env: (String) -> String?,
    private val run: (List<String>) -> Pair<Int, String>?,
) {
    private val windows get() = os.startsWith("Windows")
    private val mac get() = os.startsWith("Mac")
    private val file: File
        get() = if (mac) File(home, "Library/LaunchAgents/$ID.plist")
            else File(env("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.config", "autostart/$ID.desktop")

    /** What starts now, or null; with [HIDDEN] in it, Rustify waits in the tray without its window. Runs a tool on Windows. */
    private fun current(): String? =
        if (windows) run(listOf("reg", "query", KEY, "/v", NAME))?.takeIf { it.first == 0 }?.second
        else runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()

    data class Now(val on: Boolean, val hidden: Boolean)

    fun now(): Now = current().let { Now(it != null, it != null && HIDDEN in it) }

    /** Whether it could be done. */
    fun set(launcher: String, on: Boolean, hidden: Boolean): Boolean = runCatching {
        if (windows) return@runCatching import(contents(launcher, hidden, on) ?: return@runCatching false)
        if (!on) return@runCatching !file.exists() || file.delete()
        val text = contents(launcher, hidden) ?: return@runCatching false
        file.parentFile.mkdirs()
        file.writeText(text)
        true
    }.onFailure { Log.w(TAG, "could not change what starts with the system: ${it.message}") }.getOrDefault(false)

    // A file and not `reg add`: quotes inside an argument do not survive the way to a Windows program.
    private fun import(text: String): Boolean {
        val reg = File.createTempFile("rustify-start", ".reg")
        try {
            reg.writeText("\uFEFF$text", Charsets.UTF_16LE)
            return run(listOf("reg", "import", reg.absolutePath))?.first == 0
        } finally {
            reg.delete()
        }
    }

    /** What is written. Null for a path that would need escaping: rare enough to say no rather than get it wrong. */
    internal fun contents(launcher: String, hidden: Boolean, on: Boolean = true): String? = when {
        windows -> {
            val command = "\"$launcher\"" + if (hidden) " $HIDDEN" else ""
            val value = if (on) "\"" + command.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else "-"
            "Windows Registry Editor Version 5.00\r\n\r\n[$KEY]\r\n\"$NAME\"=$value\r\n"
        }
        mac -> {
            fun xml(s: String) = "<string>" + s.replace("&", "&amp;").replace("<", "&lt;") + "</string>"
            """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>Label</key>${xml(ID)}
<key>ProgramArguments</key><array>${xml(launcher)}${if (hidden) xml(HIDDEN) else ""}</array>
<key>RunAtLoad</key><true/>
</dict></plist>
"""
        }
        else -> UrlScheme.linuxDesktopEntry(launcher)?.let {
            "[Desktop Entry]\nType=Application\nName=Rustify\nExec=\"$launcher\"${if (hidden) " $HIDDEN" else ""}\nTerminal=false\n"
        }
    }

    companion object {
        /** On the command line: start in the tray. */
        const val HIDDEN = "--hidden"
        private const val ID = "com.varuna.rustify"
        private const val TAG = "StartWithSystem"
        private const val KEY = "HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        private const val NAME = "Rustify"

        fun here() = StartWithSystem(System.getProperty("os.name").orEmpty(), File(System.getProperty("user.home").orEmpty()), System::getenv) { UrlScheme.exec(*it.toTypedArray()) }
    }
}
