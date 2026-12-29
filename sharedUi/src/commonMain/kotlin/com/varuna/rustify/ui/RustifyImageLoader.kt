// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/RustifyImageLoader.kt
package com.varuna.rustify.ui

import coil3.request.crossfade
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import com.varuna.rustify.platform.KeyValueStore
import okio.Path.Companion.toPath

/**
 * The covers kept decoded: some three screens of them. Never a share of the memory: on the desktop Coil counts what
 * Java might take, a quarter of the PC's, and a quarter of that was up to 4 GB of covers on one of 64 GB.
 */
private const val COVERS_IN_MEMORY = 48L * 1024 * 1024

/**
 * Shared Coil 3 [ImageLoader] configuration for Android, Desktop, and iOS.
 *
 * Configures an explicit persistent disk cache at [cacheDir]/image_cache with maximum size
 * driven by the user preference `cache_max_mb` (default 500 MB).
 */
fun newRustifyImageLoader(
    context: PlatformContext,
    cacheDir: AppFile,
    prefs: KeyValueStore,
    /** How much of the cache is theirs, where the audio has the rest. */
    tenths: Int = 10,
    /** What this platform adds or leaves out: the web has no disk of its own and no fetcher found by itself. */
    configure: (ImageLoader.Builder.() -> Unit)? = null,
): ImageLoader {
    val cacheMaxMb = prefs.getInt("cache_max_mb", 500).coerceIn(100, 8192).toLong() * tenths / 10
    return ImageLoader.Builder(context)
        .memoryCache {
            MemoryCache.Builder()
                .maxSizeBytes(COVERS_IN_MEMORY)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.child("image_cache").fullPath.toPath())
                .maxSizeBytes(cacheMaxMb * 1024 * 1024)
                .build()
        }
        .crossfade(180)
        .apply { configure?.invoke(this) }
        .build()
}
