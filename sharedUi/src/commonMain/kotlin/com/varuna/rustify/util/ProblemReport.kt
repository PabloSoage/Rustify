// sharedUi/src/commonMain/kotlin/com/varuna/rustify/util/ProblemReport.kt
package com.varuna.rustify.util

import com.varuna.rustify.platform.CRASH_FILE
import com.varuna.rustify.platform.LogRedaction
import com.varuna.rustify.platform.defaultLanguage
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.readAllText
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A problem told from the app, by somebody with no GitHub account. The person sees every line of it
 * first and sends it themselves; nothing is reported by itself.
 */
object ProblemReport {
    /**
     * Who takes reports without an account: `tools/report-relay`. Empty, there is
     * nobody, and the report is shared or taken to GitHub instead. A token to write to GitHub cannot be
     * in here: whoever unpacks the app would have it.
     */
    const val RELAY = "https://rustify-reports.nyohhira.es/"

    private const val NEW_ISSUE = "https://github.com/PabloSoage/Rustify/issues/new"
    private const val LOG_LINES = 150
    /** GitHub refuses a longer address. */
    private const val LONGEST_ADDRESS = 7_000

    fun lastCrash(platform: AppPlatform): String? = runCatching {
        platform.filesDir.child(CRASH_FILE).takeIf { it.fileExists() }?.readAllText()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun forgetCrash(platform: AppPlatform) {
        runCatching { platform.filesDir.child(CRASH_FILE).deleteFile() }
    }

    fun write(platform: AppPlatform, what: String, crash: String?, log: String?): String = compose(
        about = "Rustify ${platform.appVersion.ifEmpty { "?" }}, ${platform.kind.name.lowercase()}, ${defaultLanguage()}",
        what = what, crash = crash, log = log,
    )

    internal fun compose(about: String, what: String, crash: String?, log: String?): String = buildString {
        if (what.isNotBlank()) append(what.trim()).append("\n\n")
        append(about)
        crash?.let { append("\n\nLast crash:\n").append(it.trim()) }
        log?.trim()?.takeIf { it.isNotEmpty() }?.let { all ->
            append("\n\nLog:\n").append(all.lines().takeLast(LOG_LINES).joinToString("\n") { LogRedaction.redact(it) })
        }
    }

    /** GitHub's form for a new issue, filled in, with as much of [report] as an address holds. */
    fun issueAddress(report: String): String {
        val start = "$NEW_ISSUE?body="
        var fits = report.take(LONGEST_ADDRESS)
        while (start.length + fits.encodeURLParameter().length > LONGEST_ADDRESS) fits = fits.dropLast(fits.length / 10 + 1)
        return start + fits.encodeURLParameter()
    }

    suspend fun send(report: String, contact: String) {
        val client = httpClient()
        try {
            val answer = client.post(RELAY) {
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put("report", report); put("contact", contact.trim()) }.toString())
            }
            check(answer.status.isSuccess()) { "HTTP ${answer.status.value}" }
        } finally {
            client.close()
        }
    }
}
