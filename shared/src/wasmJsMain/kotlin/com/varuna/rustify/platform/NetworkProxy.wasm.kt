// shared/src/wasmJsMain/kotlin/com/varuna/rustify/platform/NetworkProxy.wasm.kt
package com.varuna.rustify.platform

/** The server's (`--proxy`): a page asks nobody else. */
actual fun applyProxy(choice: ProxyChoice) = Unit
