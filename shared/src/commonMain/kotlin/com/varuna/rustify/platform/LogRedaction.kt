// shared/src/commonMain/kotlin/com/varuna/rustify/platform/LogRedaction.kt
package com.varuna.rustify.platform

/**
 * What the log viewer keeps, saves and shares, without what should not leave the device: a log is sent to
 * somebody to ask for help, and one line with a cookie in it is the account.
 *
 * It is the last line of defence, not leave to log a secret: it knows the names this app uses and the
 * usual shapes, and cannot know the rest. An address keeps its host and path, which is what says what
 * failed, and loses its query, where the tokens travel.
 */
object LogRedaction {
    private const val GONE = "…"
    private const val NAMES =
        "sp_dc|sp_key|sp_t|[A-Z_0-9-]*APISID|[A-Z_0-9-]*PSID[A-Z]*|[HS]?SID|LOGIN_INFO|arl|access_?token|refresh_?token|" +
            "client_?token|license_?token|id_?token|token|client_?secret|secret|password|passwd|api_?key|session_?key|signature|sig"

    private val rules = listOf(
        // A header, to the end of its line: a cookie header is many pairs.
        Regex("""\b((?:proxy-)?authorization|(?:set-)?cookie)("?\s*[:=]\s*)\S.*""", RegexOption.IGNORE_CASE) to "$1$2$GONE",
        Regex("""\b(bearer)\s+[\w.~+/=-]{8,}""", RegexOption.IGNORE_CASE) to "$1 $GONE",
        Regex("""\b(https?://)[^\s/@"']+@""", RegexOption.IGNORE_CASE) to "$1$GONE@",
        Regex("""\b(https?://[^\s?"'<>]+)\?[^\s"'<>]+""", RegexOption.IGNORE_CASE) to "$1?$GONE",
        Regex("""(?<![\w-])($NAMES)("?\s*[=:]\s*"?)[^\s&;,"'}]{4,}""", RegexOption.IGNORE_CASE) to "$1$2$GONE",
        // The account's name on the computer, in the path of a file.
        Regex("""((?:[A-Z]:)?[\\/](?:Users|home)[\\/])[^\\/\s:"']+""", RegexOption.IGNORE_CASE) to "$1$GONE",
        // A place on the map, to the ten metres and closer.
        Regex("""-?\d{1,3}\.\d{4,}\s*,\s*-?\d{1,3}\.\d{4,}""") to GONE,
    )

    fun redact(line: String): String = rules.fold(line) { text, (pattern, with) -> pattern.replace(text, with) }
}
