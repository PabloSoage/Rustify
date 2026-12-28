package com.varuna.rustify.watch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyColumnDefaults
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.varuna.rustify.bridge.sungUntil

/** How long the words stay where they were scrolled to by hand. */
private const val LEFT_ALONE_MS = 4_000L

@Composable
internal fun LyricsPage(s: Sounding?) {
    val app = WatchApplication.of(LocalContext.current)
    val lines = s?.lyrics?.synced.orEmpty()
    val plain = s?.lyrics?.plain
    if (lines.isEmpty() && plain.isNullOrBlank()) {
        Box(Modifier.fillMaxSize().padding(30.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(if (s != null && !s.lyricsAsked) R.string.loading else R.string.no_lyrics), color = Color.Gray, textAlign = TextAlign.Center)
        }
        return
    }
    val list = rememberScalingLazyListState(initialCenterItemIndex = 0)
    if (lines.isEmpty()) {
        ScreenScaffold(list) {
            ScalingLazyColumn(Modifier.fillMaxSize(), list) {
                itemsIndexed(plain!!.lines()) { _, line -> Text(line, color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center) }
            }
        }
        return
    }
    val position = rememberPosition(s)
    val now = lines.indexOfLast { it.timeMs <= position + 150 }
    var touchedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress && !following) touchedAt = System.currentTimeMillis() }
    LaunchedEffect(now) {
        if (now < 0 || System.currentTimeMillis() - touchedAt < LEFT_ALONE_MS) return@LaunchedEffect
        following = true
        try { list.animateScrollToItem(now) } finally { following = false }
    }
    ScreenScaffold(list) {
        ScalingLazyColumn(
            Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 18.dp),
            scalingParams = ScalingLazyColumnDefaults.scalingParams(edgeScale = 0.75f, edgeAlpha = 0.35f),
        ) {
            itemsIndexed(lines) { i, line ->
                val sung = if (i == now) line.sungUntil(position).toInt().coerceIn(0, line.text.length) else 0
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = Color.White)) { append(line.text.take(sung)) }
                        append(line.text.drop(sung))
                    }.takeIf { line.text.isNotBlank() } ?: buildAnnotatedString { append("♪") },
                    color = if (i == now) Color(0xFF9A9A9A) else Color(0xFF7A7A7A), fontSize = if (i == now) 19.sp else 15.sp,
                    fontWeight = if (i == now) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clickable { if (s!!.here) app.own.seek(line.timeMs) else app.phone.tell(WatchDo.SEEK, line.timeMs) }.padding(vertical = 3.dp),
                )
            }
        }
    }
}

/** The page is scrolling by itself, after the song. */
private var following = false
