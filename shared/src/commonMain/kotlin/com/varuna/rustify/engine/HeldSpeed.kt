package com.varuna.rustify.engine

import kotlin.concurrent.Volatile

/** The speed while a finger stays on the cover. Never written down: the one that was chosen is still there when it lifts. */
object HeldSpeed {
    const val FAST = 2f

    @Volatile
    var now: Float? = null
}
