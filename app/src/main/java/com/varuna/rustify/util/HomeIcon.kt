package com.varuna.rustify.util

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import com.varuna.rustify.MainActivity
import com.varuna.rustify.R

/**
 * Rustify's icon in other colours, put on the home screen beside the app's own (6.0).
 *
 * A pinned shortcut, not another launcher entry (`activity-alias`): changing which entry is enabled takes the icon off the home
 * screen of whoever had it there, loses the pinned shortcuts and kills the app on some phones.
 */
object HomeIcon {
    /** Two colours from corner to corner, and the drawing's. */
    enum class Look(val from: Int, val to: Int, val ink: Int) {
        GREEN(0xFF1DB954.toInt(), 0xFF0B5C2B.toInt(), 0xFFFFFFFF.toInt()),
        RUST(0xFFE0561B.toInt(), 0xFF6E1F05.toInt(), 0xFFFFFFFF.toInt()),
        NIGHT(0xFF2B3A8C.toInt(), 0xFF0A0F2C.toInt(), 0xFFBFD0FF.toInt()),
        VIOLET(0xFFB14CF0.toInt(), 0xFF3A0F66.toInt(), 0xFFFFFFFF.toInt()),
        GOLD(0xFF1A1A1A.toInt(), 0xFF000000.toInt(), 0xFFE7B94A.toInt()),
        PAPER(0xFFFFFFFF.toInt(), 0xFFE4E4E4.toInt(), 0xFF111111.toInt()),
    }

    private const val SIDE = 432

    /** The whole adaptive square, of which a launcher shows the middle two thirds. */
    fun draw(context: Context, look: Look) = createBitmap(SIDE, SIDE).also { bitmap ->
        val canvas = Canvas(bitmap)
        val size = SIDE.toFloat()
        canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, size, size, look.from, look.to, Shader.TileMode.CLAMP) })
        ContextCompat.getDrawable(context, R.mipmap.rustify_foreground)?.mutate()?.apply {
            colorFilter = PorterDuffColorFilter(look.ink, PorterDuff.Mode.SRC_IN)
            setBounds(0, 0, SIDE, SIDE)
            draw(canvas)
        }
    }

    fun canPin(context: Context): Boolean = runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }.getOrDefault(false)

    /** Android asks the person before adding it. */
    fun pin(context: Context, look: Look): Boolean = runCatching {
        val open = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        ShortcutManagerCompat.requestPinShortcut(
            context,
            ShortcutInfoCompat.Builder(context, "icon-${look.name.lowercase()}")
                .setShortLabel(context.getString(R.string.app_name))
                .setIcon(IconCompat.createWithAdaptiveBitmap(draw(context, look)))
                .setIntent(open)
                .build(),
            null,
        )
    }.getOrDefault(false)
}
