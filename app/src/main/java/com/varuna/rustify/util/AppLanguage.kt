package com.varuna.rustify.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The language picked in Settings, told to Android itself. The interface follows it by its own means, but a dialog is a
 * window of its own, with the activity's resources, and a notification or the widget has the application's: all three
 * stayed in the phone's language. (AppCompat's way does nothing in an activity that is not its own.)
 */
object AppLanguage {
    const val SYSTEM = "system"

    private fun chosen(context: Context): String =
        context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).getString("app_language", SYSTEM) ?: SYSTEM

    /** The phone's own, whatever was picked here. */
    fun ofTheSystem(context: Context): Locale =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.getSystemService(LocaleManager::class.java).systemLocales[0]
        else Resources.getSystem().configuration.locales[0]

    /** Below Android 13, what an activity or the application starts from; from it on, [tell] is enough. */
    fun wrap(base: Context): Context {
        val code = chosen(base)
        if (code == SYSTEM || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val locale = Locale.forLanguageTag(code)
        Locale.setDefault(locale)
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
    }

    /** Android's own note of it, which it keeps; every window, the notifications and the widget follow. */
    fun tell(context: Context, code: String = chosen(context)) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val wanted = if (code == SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(code)
        val manager = context.getSystemService(LocaleManager::class.java)
        if (manager.applicationLocales != wanted) manager.applicationLocales = wanted
    }
}
