// shared/src/jvmCommonMain/kotlin/com/varuna/rustify/platform/Platform.jvm.kt
package com.varuna.rustify.platform

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

/** Android up to 14 still calls Indonesian "in". */
actual fun defaultLanguage(): String = java.util.Locale.getDefault().language.let { if (it == "in") "id" else it }

actual fun normalizeNfc(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

actual fun isIoException(t: Throwable): Boolean = t is java.io.IOException

actual fun languageNameInEnglish(code: String): String =
    java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.ENGLISH)

actual val kotlinx.coroutines.Dispatchers.IO: kotlinx.coroutines.CoroutineDispatcher get() = IO
