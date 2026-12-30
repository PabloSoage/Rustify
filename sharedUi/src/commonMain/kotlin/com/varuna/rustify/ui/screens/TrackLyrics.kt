package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.playPauseLabel
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.sungUntil
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.LyricsTranslation
import com.varuna.rustify.ui.appString
import com.varuna.rustify.ui.languageDisplayName
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.launch

/**
 * Lyrics from another provider by swiping sideways (5.0.1). Reported: some songs showed another
 * song's lyrics, and nothing said where they came from or offered another source.
 *
 * One dot per enabled provider (the file's own first, for a local track), white for the one shown,
 * grey for the rest, with its name beside them. A swipe or a tap on a dot asks that provider alone;
 * when it has the song, it is remembered for this track ([com.varuna.rustify.bridge.LyricsChain.choose]) and opens with
 * it next time. When it has nothing, it says so and the lines shown stay.
 */
@Composable
internal fun LyricsProviderSwitcher(
    track: FullTrack,
    current: LyricsResult?,
    onChange: (LyricsResult?) -> Unit,
    content: @Composable () -> Unit
) {
    val lyrics = LocalAppServices.current.lyrics
    val trackId = track.id
    val providers = remember(trackId, current?.providerId) { trackId?.let { lyrics.providersFor(it) }.orEmpty() }
    if (trackId == null || providers.size < 2) {
        content()
        return
    }
    val scope = rememberCoroutineScope()
    var asking by remember(trackId) { mutableStateOf<String?>(null) }
    var nothingFrom by remember(trackId) { mutableStateOf<String?>(null) }
    val shown = current?.providerId
    val index = providers.indexOf(shown).coerceAtLeast(0)
    val names = com.varuna.rustify.bridge.lyricsProviderNames()
    fun nameOf(id: String): String = names[id] ?: id
    fun open(target: Int) {
        val id = providers.getOrNull(target.mod(providers.size)) ?: return
        if (id == shown || asking != null) return
        asking = id
        nothingFrom = null
        scope.launch {
            val r = lyrics.fetchFrom(
                trackId, id, track.artists.firstOrNull()?.name ?: "", track.name, track.durationMs / 1000
            )
            asking = null
            if (r != null) {
                lyrics.choose(trackId, id)
                onChange(r)
            } else {
                nothingFrom = id
            }
        }
    }
    Column(
        modifier = Modifier.pointerInput(trackId, shown) {
            var dragged = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragged = 0f },
                onHorizontalDrag = { _, dx -> dragged += dx },
                onDragEnd = {
                    if (dragged < -120f) open(index + 1) else if (dragged > 120f) open(index - 1)
                }
            )
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            providers.forEachIndexed { i, id ->
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .size(if (i == index) 8.dp else 7.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(if (i == index) Color.White else Color.Gray.copy(alpha = 0.6f))
                        .clickable { open(i) }
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    asking != null -> stringResource(Res.string.lyrics_provider_asking, nameOf(asking!!))
                    nothingFrom != null -> stringResource(Res.string.lyrics_provider_nothing, nameOf(nothingFrom!!))
                    else -> nameOf(providers[index])
                },
                color = Color.Gray,
                fontSize = 12.sp
            )
        }
        content()
    }
}

private const val KEY_TRANSLATE = "lyrics_translate"

@Composable
fun LyricsView(
    lyricsResult: LyricsResult?,
    isLoading: Boolean,
    currentPositionMs: Long,
    offsetMs: Long = 0L,
    listState: LazyListState,
    /** Identifies the track for the translation cache. */
    trackKey: String? = null,
    /** The song, for sharing some of its lines; without it they are not offered. */
    track: FullTrack? = null,
    /** Whether the song is sounding: timed words fill in between two of the player's positions. */
    playing: Boolean = false,
    /** Goes to a line that is tapped; without it a tap does nothing. */
    onSeek: ((Long) -> Unit)? = null,
    /** The whole screen's: bigger letters, no box around them. */
    large: Boolean = false,
    /** Opens the editor of the lyrics' times ([LyricsTimer]); without it the button is not there. */
    onEdit: (() -> Unit)? = null,
    /** Opens the whole screen's; without it the button is not there. */
    onExpand: (() -> Unit)? = null,
) {
    val spotifyGreen = AccentColor
    // Translation (4.7): off until asked for, then one line under each line. See AppServices.translateLyrics.
    val services = LocalAppServices.current
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    // Remembered, like the romanised lines: whoever wants to understand one song wants it with the next.
    val prefs = remember { platform.prefs() }
    var translateOn by remember { mutableStateOf(prefs.getBoolean(KEY_TRANSLATE, false)) }
    // Only what was asked for by hand says why nothing came.
    var askedNow by remember(trackKey) { mutableStateOf(false) }
    val sourceLines = remember(lyricsResult) {
        lyricsResult?.synced?.takeIf { it.isNotEmpty() }?.map { it.text }
            ?: lyricsResult?.plain?.lines()
            ?: emptyList()
    }
    var translation by remember(sourceLines) { mutableStateOf<LyricsTranslation?>(null) }
    var partialTranslation by remember(sourceLines) { mutableStateOf<LyricsTranslation?>(null) }
    LaunchedEffect(translateOn, sourceLines) {
        if (translateOn && translation == null && sourceLines.isNotEmpty()) {
            val kept = com.varuna.rustify.ui.KeptTranslations(platform.cacheDir)
            val target = services.translationTarget()
            val sung = lyricsResult?.synced?.indexOfLast { it.timeMs <= currentPositionMs - offsetMs }?.coerceAtLeast(0) ?: 0
            translation = kept.of(sourceLines, target) ?: services.translateLyrics(
                "${trackKey.orEmpty()}#${sourceLines.hashCode()}", sourceLines, sung,
                onProgress = { partial -> partialTranslation = partial }
            ).also { if (it is LyricsTranslation.Translated) kept.keep(sourceLines, target, it) }
        }
    }
    val translated = ((translation ?: partialTranslation) as? LyricsTranslation.Translated)?.lines?.takeIf { translateOn }
    // Romanised lines (5.8.1), by the core and offline. Remembered for every song: whoever wants to read
    // along with one Japanese song wants it with the next.
    var romanizeOn by remember { mutableStateOf(prefs.getBoolean("lyrics_romanize", false)) }
    var romanized by remember(sourceLines) { mutableStateOf<List<String?>?>(null) }
    LaunchedEffect(sourceLines) {
        // Greek is the first script the core reads: a song in Latin letters costs no call.
        if (sourceLines.any { line -> line.any { it.code >= 0x370 && it.isLetter() } }) {
            romanized = runCatching { com.varuna.rustify.bridge.CoreRequests.romanize(sourceLines) }.getOrNull()
                ?.takeIf { lines -> lines.any { it != null } }
        }
    }
    // The kanji's own reading, over them (6.3).
    var furiganaOn by remember { mutableStateOf(prefs.getBoolean("lyrics_furigana", false)) }
    var furigana by remember(sourceLines) { mutableStateOf<List<List<com.varuna.rustify.bridge.KanjiSaid>>?>(null) }
    LaunchedEffect(sourceLines) {
        if (sourceLines.any { line -> line.any { it.code in 0x3041..0x30FA } }) {
            furigana = runCatching { com.varuna.rustify.bridge.CoreRequests.furigana(sourceLines) }.getOrNull()?.takeIf { lines -> lines.any { it.isNotEmpty() } }
        }
    }
    val over = furigana?.takeIf { furiganaOn }
    // What goes under each line: how it is said, then what it means.
    val under: List<List<String>>? = listOfNotNull(romanized?.takeIf { romanizeOn }, translated)
        .takeIf { it.isNotEmpty() }
        ?.let { sets -> sourceLines.indices.map { i -> sets.mapNotNull { it.getOrNull(i)?.takeIf(String::isNotBlank) } } }    // Say why nothing appeared (4.7.1): the icon only turning grey read as "the button does nothing".
    LaunchedEffect(translation, partialTranslation, translateOn) {
        if (!translateOn || !askedNow) return@LaunchedEffect
        fun name(code: String) = languageDisplayName(code.substringBefore('-'))
        val msg = when (val o = translation ?: partialTranslation) {
            is LyricsTranslation.Downloading ->
                appString(Res.string.lyrics_translate_downloading, name(o.language))
            is LyricsTranslation.NotNeeded -> when {
                o.language == "und" -> appString(Res.string.lyrics_translate_unknown)
                o.language.endsWith("-Latn") -> appString(Res.string.lyrics_translate_romanised, name(o.language))
                o.language == services.translationTarget() ->
                    appString(Res.string.lyrics_translate_same)
                else -> appString(Res.string.lyrics_translate_unsupported, name(o.language))
            }
            is LyricsTranslation.Failed ->
                if (o.reason == LyricsTranslation.UNAVAILABLE) appString(Res.string.feature_not_on_platform)
                else appString(Res.string.lyrics_translate_failed, o.reason)
            else -> null
        }
        msg?.let { platform.toast(it, long = true) }
    }
    Box(
        modifier = if (large) Modifier.fillMaxSize() else Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp, max = 350.dp)
            .clip(rounded(16.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        when {
            isLoading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = spotifyGreen, modifier = Modifier.size(32.dp))
                }
            }
            lyricsResult == null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(Res.string.lyrics_not_found),
                        color = Color.Gray,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
            lyricsResult.synced.isNotEmpty() -> {
                val synced = lyricsResult.synced
                val currentIdx = synced.indexOfLast { it.timeMs <= currentPositionMs + offsetMs }.coerceAtLeast(0)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    // Clear of the translate button in the top corner, on both sides to stay centred:
                    // a long active line ran under it.
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 28.dp, vertical = if (large) 120.dp else 0.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    itemsIndexed(synced) { index, line ->
                        val isActive = index == currentIdx
                        SyncedLine(
                            line = line,
                            isActive = isActive,
                            positionMs = currentPositionMs + offsetMs,
                            playing = playing,
                            large = large,
                            readings = over?.getOrNull(index).orEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (onSeek == null) Modifier else Modifier.clip(rounded(8.dp)).clickable { onSeek((line.timeMs - offsetMs).coerceAtLeast(0)) })
                                .padding(top = if (isActive) 8.dp else 4.dp, bottom = if (!under?.getOrNull(index).isNullOrEmpty()) 0.dp else if (isActive) 8.dp else 4.dp)
                        )
                        under?.getOrNull(index)?.takeIf { it.isNotEmpty() }?.joinToString("\n")?.let { t ->
                            Text(
                                text = t,
                                color = if (isActive) spotifyGreen else Color.Gray.copy(alpha = 0.45f),
                                fontSize = if (large) 17.sp else 13.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(bottom = if (isActive) 8.dp else 4.dp)
                            )
                        }
                    }
                }
            }
            lyricsResult.plain != null -> {
                val scrollState = rememberScrollState()
                // Where each line's kanji are once the lines, and what goes under them, are one text.
                val readings = mutableListOf<com.varuna.rustify.bridge.KanjiSaid>()
                val whole = buildString {
                    lyricsResult.plain.orEmpty().lines().forEachIndexed { i, l ->
                        if (i > 0) append('\n')
                        over?.getOrNull(i)?.mapTo(readings) { it.copy(at = it.at + length) }
                        append(l)
                        under?.getOrNull(i).orEmpty().joinToString("\n").let { if (it.isNotBlank()) append("\n(").append(it).append(')') }
                    }
                }
                val measurer = rememberTextMeasurer()
                var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                Text(
                    text = whole,
                    onTextLayout = { layout = it },
                    style = if (readings.isEmpty()) LocalTextStyle.current else LocalTextStyle.current.copy(lineHeightStyle = ROOM_ABOVE),
                    color = Color.LightGray,
                    fontSize = if (large) 20.sp else 14.sp,
                    lineHeight = (if (large) 32.sp else 22.sp) * (if (readings.isEmpty()) 1f else 1.25f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(horizontal = 28.dp)
                        .drawWithContent {
                            drawContent()
                            // A layout of the text before this one would put them over other words.
                            layout?.takeIf { readings.isNotEmpty() && it.layoutInput.text.text == whole }?.let { drawFurigana(it, readings, measurer, Color.LightGray) }
                        }
                )
            }
            else -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(Res.string.lyrics_not_found),
                        color = Color.Gray,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        var sharing by remember(trackKey) { mutableStateOf<Int?>(null) }
        if (track != null && sourceLines.any { it.isNotBlank() } && !isLoading) {
            IconButton(
                onClick = { sharing = lyricsResult?.synced?.indexOfLast { it.timeMs <= currentPositionMs + offsetMs }?.coerceAtLeast(0) ?: 0 },
                modifier = Modifier.align(Alignment.BottomEnd).size(32.dp)
            ) {
                Icon(
                    Icons.Default.Share, contentDescription = stringResource(Res.string.lyrics_card_share),
                    tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(20.dp)
                )
            }
            sharing?.let { LyricsCardDialog(track, sourceLines, it) { sharing = null } }
        }
        if (onExpand != null && sourceLines.isNotEmpty() && !isLoading) {
            IconButton(onClick = onExpand, modifier = Modifier.align(Alignment.BottomStart).size(32.dp)) {
                Icon(
                    Icons.Default.Fullscreen, contentDescription = stringResource(Res.string.lyrics_full_screen),
                    tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(22.dp)
                )
            }
        }
        if (onEdit != null && !isLoading) {
            // Above the one that shares, at the side: in the middle it was over the words.
            IconButton(onClick = onEdit, modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 36.dp).size(32.dp)) {
                Icon(
                    Icons.Default.Edit, contentDescription = stringResource(Res.string.lyrics_time),
                    tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(20.dp)
                )
            }
        }
        if (romanized != null && !isLoading) {
            val label = stringResource(Res.string.lyrics_romanize)
            androidx.compose.material3.TextButton(
                onClick = { romanizeOn = !romanizeOn; prefs.putBoolean("lyrics_romanize", romanizeOn) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                modifier = Modifier.align(Alignment.TopStart).size(32.dp)
                    .semantics { contentDescription = label }
            ) {
                Text("Aa", color = if (romanizeOn) spotifyGreen else Color.White.copy(alpha = 0.7f), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (furigana != null && !isLoading) {
            val label = stringResource(Res.string.lyrics_furigana)
            androidx.compose.material3.TextButton(
                onClick = { furiganaOn = !furiganaOn; prefs.putBoolean("lyrics_furigana", furiganaOn) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(top = 36.dp).size(32.dp)
                    .semantics { contentDescription = label }
            ) {
                Text("あ", color = if (furiganaOn) spotifyGreen else Color.White.copy(alpha = 0.7f), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (sourceLines.isNotEmpty() && !isLoading) {
            val notNeeded = translation is LyricsTranslation.NotNeeded
            val failed = translation is LyricsTranslation.Failed
            IconButton(
                onClick = {
                    translateOn = !translateOn
                    askedNow = translateOn
                    prefs.putBoolean(KEY_TRANSLATE, translateOn)
                    if (failed) translation = null
                },
                modifier = Modifier.align(Alignment.TopEnd).size(32.dp)
            ) {
                if (translateOn && translation == null) CircularProgressIndicator(color = spotifyGreen, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                else Icon(
                    Icons.Default.Translate,
                    contentDescription = stringResource(Res.string.lyrics_translate),
                    tint = when {
                        translateOn && translated != null -> spotifyGreen
                        translateOn && (notNeeded || failed) -> Color.Gray
                        else -> Color.White.copy(alpha = 0.7f)
                    }
                )
            }
        }
    }
}

/** One synced line: bright when it is being sung, and filling in word by word when the source times them. */
@Composable
internal fun SyncedLine(line: LyricLine, isActive: Boolean, positionMs: Long, playing: Boolean, large: Boolean, modifier: Modifier, readings: List<com.varuna.rustify.bridge.KanjiSaid> = emptyList()) {
    val measurer = rememberTextMeasurer()
    val timed = isActive && line.words.isNotEmpty()
    val position = if (timed) rememberSmoothPosition(positionMs, playing) else null
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val dim = Color.Gray.copy(alpha = 0.5f)
    val size = if (large) (if (isActive) 30.sp else 24.sp) else if (isActive) 18.sp else 15.sp
    val colour = if (timed) Color.White.copy(alpha = 0.45f) else if (isActive) Color.White else dim
    Text(
        text = line.text.ifBlank { "♪" },
        color = colour,
        fontSize = size,
        style = if (readings.isEmpty()) LocalTextStyle.current else LocalTextStyle.current.copy(lineHeightStyle = ROOM_ABOVE),
        lineHeight = if (readings.isNotEmpty()) size * WITH_READING else if (large) 38.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
        textAlign = TextAlign.Center,
        onTextLayout = { if (timed || readings.isNotEmpty()) layout = it },
        // The padding of [modifier] is outside the text, so the text's own coordinates are the drawing's.
        modifier = if (position == null && readings.isEmpty()) modifier else modifier.drawWithContent {
            drawContent()
            val text = layout ?: return@drawWithContent
            if (readings.isNotEmpty()) drawFurigana(text, readings, measurer, if (isActive) Color.White else dim)
            val sung = line.sungUntil((position ?: return@drawWithContent).value)
            if (sung > 0f) clipPath(sungPath(text, sung)) { drawText(text, color = Color.White) }
        },
    )
}

/** The area of the first [sung] characters, the last of them in part. */
private fun sungPath(text: TextLayoutResult, sung: Float): Path {
    val length = text.layoutInput.text.length
    val whole = sung.toInt().coerceIn(0, length)
    val path = if (whole > 0) text.getPathForRange(0, whole) else Path()
    val part = sung - whole
    if (part > 0f && whole < length) {
        val box = text.getBoundingBox(whole)
        path.addRect(
            if (text.getBidiRunDirection(whole) == ResolvedTextDirection.Rtl) Rect(box.right - box.width * part, box.top, box.right, box.bottom)
            else Rect(box.left, box.top, box.left + box.width * part, box.bottom)
        )
    }
    return path
}

/** The lyrics on the whole screen, which stays on while they are there. */
@Composable
internal fun LyricsFullScreen(track: FullTrack, lines: List<LyricLine>, playing: Boolean, onPlayPause: () -> Unit, onDismiss: () -> Unit, lyrics: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(com.varuna.rustify.ui.theme.AppBackground).keepScreenOn()
                .safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(track.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(track.artists.joinToString(", ") { it.name }, color = Color.LightGray, fontSize = 14.sp, maxLines = 1)
                }
                IconButton(onClick = onPlayPause) {
                    Icon(
                        if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, tint = Color.White,
                        contentDescription = playPauseLabel(playing),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.lyrics_close), tint = Color.White)
                }
            }
            KaraokeBar(Modifier.padding(top = 4.dp))
            KaraokeScore(track.id, lines)
            Box(Modifier.weight(1f).fillMaxWidth()) { lyrics() }
        }
    }
}
