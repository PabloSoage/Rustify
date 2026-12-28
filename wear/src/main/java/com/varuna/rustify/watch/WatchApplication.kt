package com.varuna.rustify.watch

import android.app.Application
import android.content.Context
import java.io.File

class WatchApplication : Application() {
    val music by lazy { WatchMusic(File(filesDir, "music")) }
    val phone by lazy { PhoneLink(this, music).also { it.wire = TestWire.of(this, it) ?: GmsWire(this, WatchPaths.PHONE) } }
    val own by lazy { OwnPlayer(this) }

    override fun onCreate() {
        super.onCreate()
        // With sockets instead of Google's services nobody wakes the app: it has to be listening.
        phone
    }

    companion object { fun of(context: Context) = context.applicationContext as WatchApplication }
}

/** This side of the link: the watch's. The phone's app has one of the same name. */
internal object WatchSide {
    fun of(context: Context): WatchEars = WatchApplication.of(context).phone
}
