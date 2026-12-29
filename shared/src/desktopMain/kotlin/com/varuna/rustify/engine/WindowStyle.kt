// shared/src/desktopMain/kotlin/com/varuna/rustify/engine/WindowStyle.kt
package com.varuna.rustify.engine

import com.varuna.rustify.bridge.NativeLibrary
import com.varuna.rustify.platform.Log

/**
 * The window's frame in the app's colours (`core_engine/src/window_style.rs`): a dark title bar on
 * Windows, where the system's is light above an app that is dark everywhere else. Elsewhere the frame
 * is the window manager's and this does nothing.
 */
object WindowStyle {
    private external fun frameNative(hwnd: Long, rgb: Int): Boolean
    private external fun registerAppIdentityNative(aumid: String, displayName: String, iconPath: String): Boolean

    /**
     * Registers the Windows AppUserModelID and its display name / icon before creating the window,
     * so Windows 11's media overlay (SMTC) displays "Rustify" and its icon instead of "Unknown app".
     */
    fun registerAppIdentity(aumid: String, displayName: String, iconPath: String? = null) {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
        val ok = runCatching {
            NativeLibrary.load()
            registerAppIdentityNative(aumid, displayName, iconPath.orEmpty())
        }.onFailure { Log.w("WindowStyle", "no app identity: ${it.message}") }.getOrDefault(false)
        if (!ok) Log.i("WindowStyle", "app identity registration did not apply")
    }

    /** [windowHandle] is the window's native handle (`ComposeWindow.windowHandle`), [rgb] the title bar's colour. */
    fun frame(windowHandle: Long, rgb: Int) {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
        // The window can be up before anything else has touched the core: load it first.
        val took = runCatching { NativeLibrary.load(); frameNative(windowHandle, rgb) }
            .onFailure { Log.w("WindowStyle", "no dark frame: ${it.message}") }
            .getOrDefault(false)
        if (!took) Log.i("WindowStyle", "the system kept its own frame")
    }
}
