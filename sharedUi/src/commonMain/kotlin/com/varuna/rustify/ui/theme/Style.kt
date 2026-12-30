package com.varuna.rustify.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.SoftCover

/**
 * The shape of the app, beside its colours ([ColourTheme]): corners, letter, what is behind the pages and how the bars sit. The app's
 * own are in [OWN]; anybody's is written as a style sheet ([StyleSheet]).
 */
data class Style(
    val name: String,
    /** What it looks best in; one of the themes can be put on afterwards. */
    val colours: ColourTheme? = null,
    /** Corners of cards and bars, and of pictures, over the app's own. */
    val round: Float = 1f,
    val pictures: Float = 1f,
    val font: FontFamily = FontFamily.Default,
    /** Over the size the system asks for. */
    val letter: Float = 1f,
    val back: Back = Back.Plain,
    /** Cards that let what is behind them through. */
    val glass: Boolean = false,
    /** The miniplayer and the tabs away from the edges. */
    val floating: Boolean = false,
) {
    sealed interface Back {
        data object Plain : Back
        /** The song playing, out of focus. */
        data object Cover : Back
        data class Colours(val from: List<Color>) : Back
    }

    companion object {
        val OWN = listOf(
            Style("Rustify"),
            Style(
                "Cupertino", ColourTheme("Cupertino", "Rustify", Color(0xFFFF4F6D), Color(0xFF000000), Color(0xFF1C1C1E)),
                round = 1.2f, pictures = 2f, floating = true,
            ),
            Style(
                "Glass", ColourTheme("Glass", "Rustify", Color(0xFF9BE7FF), Color(0xFF0B0E14), Color(0xFF1A1F29)),
                round = 1.5f, pictures = 1.6f, back = Back.Cover, glass = true, floating = true,
            ),
        )
    }
}

/** What a page is drawn on: nothing, where something is drawn behind all of them ([Backdrop]). What covers a page uses [AppBackground]. */
val PageBackground: Color get() = if (Look.style.back == Style.Back.Plain) AppBackground else Color.Transparent

/** [tone] for menus, sheets and dialogs, which nothing is seen through. */
fun solid(level: Int): Color = Look.theme?.tone(level) ?: Color(level, level, level)

/** A corner of the app's, as round as the style has it. Up to 8 dp they are of pictures. */
fun rounded(corner: Dp): RoundedCornerShape = RoundedCornerShape(corner * if (corner <= 8.dp) Look.style.pictures else Look.style.round)

/** How much of a cover is let through: with all of it white, the text on it is still read ([ColourTheme.contrast]). */
internal const val THROUGH = 0.34f

/** Once, behind everything. */
@Composable
fun Backdrop(cover: String?) {
    when (val back = Look.style.back) {
        Style.Back.Plain -> Unit
        is Style.Back.Colours -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(back.from)))
        Style.Back.Cover -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(AccentColor.copy(alpha = 0.16f), Color.Transparent)))) {
            if (!cover.isNullOrEmpty()) SoftCover(cover, THROUGH, Modifier.fillMaxSize())
        }
    }
}

/** What a page fades from at its top; what is behind the pages is enough where there is something. */
fun pageTop(): Color = if (Look.style.back == Style.Back.Plain) tone(0x2E) else Color.Transparent
