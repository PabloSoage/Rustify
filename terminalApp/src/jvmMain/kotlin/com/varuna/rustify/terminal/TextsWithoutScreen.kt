package com.varuna.rustify.terminal

import com.varuna.rustify.ui.StringEnvironment
import org.jetbrains.compose.resources.DensityQualifier
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.LanguageQualifier
import org.jetbrains.compose.resources.RegionQualifier
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.ScriptQualifier
import org.jetbrains.compose.resources.ThemeQualifier
import java.util.Locale

/**
 * The app's texts where there is no screen. The library asks the system whether it is dark, through the drawing library,
 * which needs X11 and OpenGL that a server lacks; what it takes instead is not public, hence by name (a test calls it).
 */
object TextsWithoutScreen {
    fun install() {
        val kept: () -> ResourceEnvironment = ::environment
        Class.forName("org.jetbrains.compose.resources.ResourceEnvironmentKt").methods.first { it.name == "setGetResourceEnvironment" }.invoke(null, kept)
        StringEnvironment.current = environment()
    }

    @OptIn(InternalResourceApi::class)
    private fun environment(): ResourceEnvironment {
        val locale = Locale.getDefault()
        return ResourceEnvironment::class.java.constructors.first { it.parameterCount == 5 }.newInstance(
            LanguageQualifier(locale.language), ScriptQualifier(locale.script), RegionQualifier(locale.country), ThemeQualifier.DARK, DensityQualifier.MDPI,
        ) as ResourceEnvironment
    }
}
