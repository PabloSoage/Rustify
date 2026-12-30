// app/src/main/java/com/varuna/rustify/RustifyApplication.kt

package com.varuna.rustify

import android.app.Application
import android.content.Context
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.ui.AndroidAppPlatform
import com.varuna.rustify.platform.proxied
import com.varuna.rustify.ui.newRustifyImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The process's `Application`, here only so Coil asks it for the image loader. The first caller of
 * `SingletonImageLoader.get` is not always the activity — the widget loads covers for playback
 * started from Bluetooth or Android Auto with no interface open — and a loader set from the
 * activity came too late then: the default one, without the disk cache, had already been made.
 */
class RustifyApplication : Application(), coil3.SingletonImageLoader.Factory {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(com.varuna.rustify.util.AppLanguage.wrap(base))

    override fun onCreate() {
        super.onCreate()
        com.varuna.rustify.util.AppLanguage.tell(this)
        val prefs = AndroidAppPlatform(this).prefs()
        com.varuna.rustify.bridge.DavMusic.prefs = prefs
        // Before anything is asked of the network, by whichever door the app was opened.
        AndroidProxy.start(this, prefs)
        com.varuna.rustify.player.SongInsights.ears = com.varuna.rustify.audio.AndroidEars(this)
        CoroutineScope(Dispatchers.IO).launch { com.varuna.rustify.update.AppUpdate.forgetInstalled(this@RustifyApplication) }
    }

    /** The interface is not seen any more, while the music may go on for hours. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level < TRIM_MEMORY_UI_HIDDEN) return
        coil3.SingletonImageLoader.get(this).memoryCache?.clear()
        CoroutineScope(Dispatchers.IO).launch { CoreRequests.giveMemoryBack() }
    }

    override fun newImageLoader(context: coil3.PlatformContext): coil3.ImageLoader = rustifyImageLoader(context)
}

/**
 * Coil's loader with a persistent disk cache. Its size is configurable in Settings (pref
 * cache_max_mb, default 500 MB) and takes effect on app restart. Coil 3 ignores the servers' cache
 * headers by default, as respectCacheHeaders(false) did in 2.
 */
fun rustifyImageLoader(context: Context): coil3.ImageLoader {
    val platform = AndroidAppPlatform(context)
    return newRustifyImageLoader(context, platform.cacheDir, platform.prefs(), tenths = 3) {
        components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { okhttp3.OkHttpClient.Builder().proxied().build() })) }
    }
}
