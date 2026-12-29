package com.varuna.rustify.player

import android.content.Context
import com.varuna.rustify.jam.JamSession
import com.varuna.rustify.jam.NativeJamCore
import com.varuna.rustify.platform.SharedPreferencesStore
import com.varuna.rustify.util.DeviceName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The phone's one Jam ([JamSession]), for as long as the process lives: the screens and the service share it. */
object Jam {
    @Volatile private var session: JamSession? = null

    fun of(context: Context): JamSession = session ?: synchronized(this) {
        session ?: context.applicationContext.let { app ->
            JamSession(
                CoroutineScope(SupervisorJob() + Dispatchers.Main),
                NativeJamCore,
                RoomPlayer { AudioPlayerService.getInstance(app) },
                SharedPreferencesStore(app.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE)),
                DeviceName.of(app),
            ).also { session = it }
        }
    }
}
