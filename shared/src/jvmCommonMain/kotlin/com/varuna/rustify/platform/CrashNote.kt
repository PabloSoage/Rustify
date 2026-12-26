// shared/src/jvmCommonMain/kotlin/com/varuna/rustify/platform/CrashNote.kt
package com.varuna.rustify.platform

import java.io.File

/**
 * What the app died of, written down on the way out, for the next start to offer to report
 * (`ProblemReport`). It stays on the device: nothing is sent by itself.
 */
object CrashNote {
    fun install(dir: File) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Whatever goes wrong in here, the crash goes on as it would have.
            runCatching { File(dir, CRASH_FILE).writeText(note(thread.name, error)) }
            if (before != null) before.uncaughtException(thread, error) else error.printStackTrace()
        }
    }

    internal fun note(thread: String, error: Throwable): String =
        "thread $thread\n${error.stackTraceToString()}".lineSequence().map(LogRedaction::redact).joinToString("\n").take(20_000)
}
