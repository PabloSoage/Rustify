// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Ics.kt
package com.varuna.rustify.studio

/** Concerts as a calendar's file (RFC 5545), which every calendar opens. */
object Ics {
    data class Show(val title: String, val place: String, /** ISO 8601, with its hour or without. */ val startsAt: String)

    private val AT = Regex("^(\\d{4})-(\\d{2})-(\\d{2})(?:T(\\d{2}):(\\d{2}))?")

    private fun text(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")

    /** Seventy-five bytes a line, going on in the next after a space. */
    private fun folded(line: String): String {
        val out = StringBuilder()
        var bytes = 0
        for (c in line) {
            val size = if (c.code < 0x80) 1 else 3
            if (bytes + size > 73) { out.append("\r\n "); bytes = 1 }
            out.append(c)
            bytes += size
        }
        return out.toString()
    }

    /** The hour is the one of the place, as it is said on the ticket: it goes with no zone. */
    fun of(shows: List<Show>, stamp: String): String = buildList {
        addAll(listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Rustify//Concerts//EN"))
        for (show in shows) {
            val (year, month, day, hour, minute) = AT.find(show.startsAt)?.destructured ?: continue
            add("BEGIN:VEVENT")
            add("UID:${(show.title + show.startsAt + show.place).hashCode().toUInt().toString(16)}-$year$month$day@rustify")
            add("DTSTAMP:$stamp")
            add(if (hour.isEmpty()) "DTSTART;VALUE=DATE:$year$month$day" else "DTSTART:$year$month${day}T$hour${minute}00")
            if (hour.isNotEmpty()) add("DURATION:PT3H")
            add("SUMMARY:${text(show.title)}")
            if (show.place.isNotBlank()) add("LOCATION:${text(show.place)}")
            add("END:VEVENT")
        }
        add("END:VCALENDAR")
    }.joinToString("\r\n", postfix = "\r\n") { folded(it) }
}
