package com.varuna.rustify.watch

import android.content.Context

/** This side of the link: the phone's. The watch's app has one of the same name. */
internal object WatchSide {
    private class Made(val desk: WatchDesk, val wire: WatchWire)
    @Volatile private var made: Made? = null

    private fun make(context: Context): Made = made ?: synchronized(this) {
        made ?: context.applicationContext.let { app ->
            val desk = WatchDesk(app)
            Made(desk, TestWire.of(app, desk) ?: GmsWire(app, WatchPaths.WATCH)).also { desk.wire = it.wire }
        }.also { made = it }
    }

    fun of(context: Context): WatchEars = make(context).desk
    fun wire(context: Context): WatchWire = make(context).wire
}
