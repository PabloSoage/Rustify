package com.varuna.rustify.watch

import android.content.Context

internal object TestWire {
    fun on(context: Context): Boolean = false
    fun of(context: Context, ears: WatchEars): WatchWire? = null
}
