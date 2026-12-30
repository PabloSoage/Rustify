// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/RelativeTime.kt
package com.varuna.rustify.ui

/** When [epochMs] was, said the short way ("5 minutes ago", "Yesterday") in the system's language. */
expect fun relativeTimeSpan(epochMs: Long): String

/** The country of two letters [code] in the system's language; the code itself when it has no name here. */
expect fun countryName(code: String): String
