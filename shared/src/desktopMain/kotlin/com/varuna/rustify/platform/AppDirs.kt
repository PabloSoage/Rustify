// shared/src/desktopMain/kotlin/com/varuna/rustify/platform/AppDirs.kt
package com.varuna.rustify.platform

import java.io.File

/**
 * Where the desktop app keeps its files, by each system's convention:
 *
 * - Windows: `%APPDATA%\Rustify` (data) and `%LOCALAPPDATA%\Rustify\cache`
 * - macOS:   `~/Library/Application Support/Rustify` and `~/Library/Caches/Rustify`
 * - Linux:   `$XDG_DATA_HOME/rustify` (`~/.local/share/rustify`) and `$XDG_CACHE_HOME/rustify`
 *
 * The core's storage (`initCacheDir`) goes under [data]: it holds the listening history, which is
 * not a cache and must not live where a cleaner may delete it.
 *
 * **Portable** (the release's `.zip`/`.tar.gz`): a file named `portable` beside the launcher — or
 * `RUSTIFY_PORTABLE_DIR` — puts both folders under the app's own (`data/`, `cache/`), and the
 * settings with them ([DesktopStores]), so the folder can be carried to another machine. The
 * Spotify cookie and token still go to that machine's credential store.
 */
object AppDirs {
    private val os = System.getProperty("os.name").orEmpty().lowercase()
    private val home = File(System.getProperty("user.home").orEmpty())

    /** The portable root, when this is a portable copy; `null` for an installed one. */
    val portableRoot: File? by lazy {
        System.getenv("RUSTIFY_PORTABLE_DIR")?.takeIf { it.isNotBlank() }?.let { return@lazy File(it) }
        folderWith("portable")
    }

    /** A file named `store` in its place: the AUR, Nix, Flatpak or Snap put this copy here and will renew it (`tools/packages`). */
    val fromStore: Boolean by lazy { folderWith("store") != null }

    /**
     * The app's folder, if [marker] is at its top. jpackage's launcher is Rustify/Rustify.exe on Windows,
     * Rustify/bin/Rustify on Linux and Rustify.app/Contents/MacOS/Rustify on macOS.
     */
    private fun folderWith(marker: String): File? {
        val launcher = System.getProperty("jpackage.app-path")?.let(::File) ?: return null
        return generateSequence(launcher.parentFile) { it.parentFile }.take(3).firstOrNull { File(it, marker).isFile }
    }

    val portable: Boolean get() = portableRoot != null

    val data: File by lazy {
        portableRoot?.let { return@lazy File(it, "data").also { dir -> dir.mkdirs() } }
        when {
            os.contains("win") -> File(System.getenv("APPDATA") ?: "$home/AppData/Roaming", "Rustify")
            os.contains("mac") -> File(home, "Library/Application Support/Rustify")
            else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "rustify")
        }.also { it.mkdirs() }
    }

    val cache: File by lazy {
        portableRoot?.let { return@lazy File(it, "cache").also { dir -> dir.mkdirs() } }
        when {
            os.contains("win") -> File(System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local", "Rustify/cache")
            os.contains("mac") -> File(home, "Library/Caches/Rustify")
            else -> File(System.getenv("XDG_CACHE_HOME") ?: "$home/.cache", "rustify")
        }.also { it.mkdirs() }
    }
}
