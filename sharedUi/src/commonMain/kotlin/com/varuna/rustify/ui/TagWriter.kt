package com.varuna.rustify.ui

import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.canonicalUrl

/** Stickers a phone reads by being put on them. */
interface TagWriter {
    enum class Outcome { WRITTEN, TOO_SMALL, READ_ONLY, FAILED, OFF }

    /** Waits for a tag and leaves [link] in it, for this app to play. Cancelled, it stops waiting. */
    suspend fun write(link: String): Outcome

    companion object {
        /** What a tag says for [link]: a `rustify:` one, which no other app claims; null when it is not a link of music. */
        fun saying(link: String): String? = LinkTarget.parse(link)?.let { LinkTarget.wrap(it.canonicalUrl, null) }
    }
}
