// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/components/ServiceLogos.kt
package com.varuna.rustify.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FeedProvider

val SpotifyBrandColor = Color(0xFF1DB954)
val YouTubeMusicBrandColor = Color(0xFFFF0033)

/** Crisp vector Spotify emblem: green circle with three signature soundwave arcs. */
@Composable
fun SpotifyLogo(modifier: Modifier = Modifier, size: Dp = 28.dp) {
    Canvas(modifier = modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        drawCircle(color = SpotifyBrandColor, radius = r, center = Offset(cx, cy))

        fun wave(yOffset: Float, span: Float, bend: Float, strokeFraction: Float) {
            val path = Path().apply {
                moveTo(cx - r * span, cy + r * yOffset)
                quadraticTo(cx, cy + r * (yOffset - bend), cx + r * span, cy + r * (yOffset + 0.06f))
            }
            drawPath(
                path = path,
                color = Color(0xFF121212),
                style = Stroke(width = r * strokeFraction, cap = StrokeCap.Round),
            )
        }
        wave(yOffset = -0.22f, span = 0.56f, bend = 0.22f, strokeFraction = 0.17f)
        wave(yOffset = 0.06f, span = 0.48f, bend = 0.18f, strokeFraction = 0.15f)
        wave(yOffset = 0.32f, span = 0.38f, bend = 0.14f, strokeFraction = 0.13f)
    }
}

/** Crisp vector YouTube Music emblem: red circle, inner white ring, centered play triangle. */
@Composable
fun YouTubeMusicLogo(modifier: Modifier = Modifier, size: Dp = 28.dp) {
    Canvas(modifier = modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        drawCircle(color = YouTubeMusicBrandColor, radius = r, center = Offset(cx, cy))
        drawCircle(
            color = Color.White,
            radius = r * 0.62f,
            center = Offset(cx, cy),
            style = Stroke(width = r * 0.11f),
        )
        val triangle = Path().apply {
            moveTo(cx - r * 0.18f, cy - r * 0.28f)
            lineTo(cx + r * 0.32f, cy)
            lineTo(cx - r * 0.18f, cy + r * 0.28f)
            close()
        }
        drawPath(path = triangle, color = Color.White)
    }
}

@Composable
fun ProviderLogo(provider: FeedProvider, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    when (provider) {
        FeedProvider.SPOTIFY -> SpotifyLogo(modifier = modifier, size = size)
        FeedProvider.YOUTUBE_MUSIC -> YouTubeMusicLogo(modifier = modifier, size = size)
    }
}

/** Compact pill identifying which music service an item belongs to (used in Mix mode). */
@Composable
fun ProviderBadge(
    provider: FeedProvider,
    label: String,
    modifier: Modifier = Modifier,
) {
    val bg = when (provider) {
        FeedProvider.SPOTIFY -> Color(0xCC122819)
        FeedProvider.YOUTUBE_MUSIC -> Color(0xCC2C1116)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ProviderLogo(provider = provider, size = 12.dp)
        Text(
            text = label,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** Distinct provider section header with logo, title, and independent refresh control. */
@Composable
fun ProviderSectionHeader(
    provider: FeedProvider,
    title: String,
    refreshing: Boolean,
    refreshContentDescription: String,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderLogo(provider = provider, size = 24.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        if (refreshing) {
            CircularProgressIndicator(
                color = if (provider == FeedProvider.SPOTIFY) SpotifyBrandColor else YouTubeMusicBrandColor,
                strokeWidth = 2.dp,
                modifier = Modifier.padding(12.dp).size(18.dp),
            )
        } else {
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = refreshContentDescription,
                    tint = Color.LightGray,
                )
            }
        }
    }
}
