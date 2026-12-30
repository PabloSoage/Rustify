@file:Suppress("SpellCheckingInspection")
@file:SuppressLint("UseKtx")

package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import android.annotation.SuppressLint
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.varuna.rustify.R
import com.varuna.rustify.Screen
import com.varuna.rustify.ui.SettingsSlot
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.resources.Res as SharedRes
import com.varuna.rustify.ui.resources.smart_downloads
import com.varuna.rustify.ui.resources.suitcase
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Settings sections only Android has, at the shared screen's slots (docs serie-4.x/27, phase E):
 * what SettingsScreen drew inline before its frame, the menu and the portable sections (language,
 * Rustify link, session, version) moved to :sharedUi.
 */
@Composable
fun AndroidSettingsSections(slot: SettingsSlot, host: ShellHost) {
    val context = LocalContext.current
    when (slot) {
        SettingsSlot.LOOK -> HomeIconSection(context)
        SettingsSlot.PLAYBACK -> {
            // First: without the Doze exemption nothing below matters, because playback stops
            // between songs with the screen off no matter which backend resolves the stream.
            BatteryOptimizationSection(context)
            BetweenSongs()
            QueueEnd()
            SettingsTitle(stringResource(R.string.settings_headphones))
            DisconnectSection(context)
            HeadsetButtonSection(context)
            VideoSection(context)
        }
        SettingsSlot.SOUND -> {
            NormalizeVolumeSection()
            EqualizerSection()
            AutoEqSection()
            StereoToolsSection()
            BitPerfectSection(context)
            AudioOffloadSection(context)
        }
        SettingsSlot.SOURCES -> {
            AudioSourcesOrderSection()
            LocalMusicSection()
            // The same decision as the chain ("what plays my music"), though it cannot live inside it.
            WebPlayerSection(context)
            InvidiousBackendSection()
            DeezerBackendSection()
            SubsonicBackendSection()
            ExtractionEngineSection(context)
        }
        SettingsSlot.DOWNLOADS -> {
            DownloadFolderSection { DownloadMp3Switch(context) }
            CustomDownloadSection(com.varuna.rustify.ui.LocalAppServices.current.customDownloads!!) { host.navigate(Screen.CustomDownload) }
            StreamCacheSection(context)
        }
        SettingsSlot.STORAGE -> StorageSection(context)
        SettingsSlot.DEVICES -> {
            CastingSection()
            com.varuna.rustify.watch.WatchSection()
            AndroidAutoPreviewSection(context)
        }
        SettingsSlot.ADVANCED -> {
            UpdatesSection(context)
            LoggingSection(context) { host.navigate(Screen.LogViewer) }
            TravelMapSection(context)
            SpotifyHashInspectorSection()
        }
        else -> Unit
    }
}

/** What only the phone has, by name, for the search over all the settings. */
@Composable
fun androidSettingsIndex(): List<Pair<String, SettingsSlot>> = listOf(
    R.string.settings_battery_title to SettingsSlot.PLAYBACK,
    R.string.settings_disconnect to SettingsSlot.PLAYBACK,
    R.string.settings_headset to SettingsSlot.PLAYBACK,
    R.string.settings_silent_pause to SettingsSlot.PLAYBACK,
    R.string.settings_home_icon to SettingsSlot.LOOK,
    R.string.settings_max_video_quality to SettingsSlot.PLAYBACK,
    R.string.settings_canvas_fit_title to SettingsSlot.PLAYBACK,
    R.string.settings_bitperfect to SettingsSlot.SOUND,
    R.string.settings_offload to SettingsSlot.SOUND,
    R.string.settings_playback_engine to SettingsSlot.SOURCES,
    R.string.settings_extraction_engine to SettingsSlot.SOURCES,
    R.string.settings_stream_cache to SettingsSlot.DOWNLOADS,
    R.string.settings_storage to SettingsSlot.DOWNLOADS,
    R.string.settings_watch to SettingsSlot.DEVICES,
    R.string.settings_debug to SettingsSlot.DEVICES,
    R.string.update_check to SettingsSlot.ADVANCED,
    R.string.travel_title to SettingsSlot.ADVANCED,
).map { (name, slot) -> stringResource(name) to slot }

/** The update check in Settings' top bar (only in the root menu), with the dialog it opens. */
@Composable
fun AndroidSettingsActions() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // State for the update checker (refresh icon in the top bar).
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var manualUpdate by remember { mutableStateOf<com.varuna.rustify.update.AppUpdate.UpdateInfo?>(null) }
    val updateUpToDateMsg = stringResource(R.string.update_up_to_date)
    val updateCheckFailedMsg = stringResource(R.string.update_check_failed)

    manualUpdate?.let { info ->
        com.varuna.rustify.update.UpdateAvailableDialog(info = info, onDismiss = { manualUpdate = null })
    }
    if (isCheckingUpdate) {
        CircularProgressIndicator(
            color = AccentColor, strokeWidth = 2.dp,
            modifier = Modifier.size(20.dp).padding(end = 4.dp)
        )
        Spacer(Modifier.width(8.dp))
    } else {
        IconButton(onClick = {
            isCheckingUpdate = true
            coroutineScope.launch {
                val res = runCatching { com.varuna.rustify.update.AppUpdate.check(context) }
                isCheckingUpdate = false
                res.onSuccess { info ->
                    if (info != null) manualUpdate = info
                    else Toast.makeText(context, updateUpToDateMsg, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, updateCheckFailedMsg, Toast.LENGTH_SHORT).show()
                }
            }
        }) {
            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.update_check), tint = Color.White)
        }
    }
}

/** yt-dlp: its version, its update and which channel it follows. */
@Composable
internal fun ExtractionEngineSection(context: Context) {
    val coroutineScope = rememberCoroutineScope()
    val prefs = context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE)
    var isUpdatingYtDlp by remember { mutableStateOf(false) }
    var ytDlpVersion by remember { mutableStateOf(YoutubeDL.getInstance().version(context) ?: "Unknown") }
    var isNightly by remember { mutableStateOf(prefs.getString("ytdlp_channel", "NIGHTLY") == "NIGHTLY") }
    val ytDlpUpdatedMsg = stringResource(R.string.settings_ytdlp_updated)
    SettingsTitle(stringResource(R.string.settings_extraction_engine))

    SettingsCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("yt-dlp", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.settings_ytdlp_current_version, ytDlpVersion), color = Color.Gray, fontSize = 14.sp)
            }
            IconButton(
                onClick = {
                    if (isUpdatingYtDlp) return@IconButton
                    isUpdatingYtDlp = true
                    coroutineScope.launch {
                        withContext(Dispatchers.IO) {
                            try {
                                val channel = if (isNightly) YoutubeDL.UpdateChannel.NIGHTLY else YoutubeDL.UpdateChannel.STABLE
                                YoutubeDL.getInstance().updateYoutubeDL(context, channel)
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                        ytDlpVersion = YoutubeDL.getInstance().version(context) ?: "Unknown"
                        isUpdatingYtDlp = false
                        Toast.makeText(context, ytDlpUpdatedMsg, Toast.LENGTH_SHORT).show()
                    }
                }
            ) {
                if (isUpdatingYtDlp) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = AccentColor,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.update_check), tint = Color.White)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingSwitchRow(stringResource(R.string.settings_nightly_version), stringResource(R.string.settings_nightly_desc), isNightly) { on ->
            isNightly = on
            prefs.edit { putString("ytdlp_channel", if (on) "NIGHTLY" else "STABLE") }
        }
        Spacer(Modifier.height(8.dp))
        Hint(stringResource(R.string.settings_ytdlp_desc))
    }
}

/** How music videos and Canvas loops are shown. */
@Composable
internal fun VideoSection(context: Context) {
    val prefs = context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE)
    var high by remember { mutableStateOf(prefs.getBoolean("high_quality_video", true)) }
    var fit by remember { mutableStateOf(prefs.getBoolean("canvas_fit_width", true)) }
    SettingsTitle(stringResource(R.string.settings_video))
    SettingsCard {
        SettingSwitchRow(stringResource(R.string.settings_max_video_quality), stringResource(R.string.settings_max_video_quality_desc), high) {
            high = it; prefs.edit { putBoolean("high_quality_video", it) }
        }
        SettingSwitchRow(stringResource(R.string.settings_canvas_fit_title), stringResource(R.string.settings_canvas_fit_desc), fit) {
            fit = it; prefs.edit { putBoolean("canvas_fit_width", it) }
        }
    }
}

/** What each part of the app takes up. */
@Composable
internal fun StorageSection(context: Context) {
    SettingsTitle(stringResource(R.string.settings_storage))
    SettingsCard {
        val smart = org.jetbrains.compose.resources.stringResource(SharedRes.string.smart_downloads)
        // Off the main thread, once per visit: it walks every file the app keeps, and yt-dlp's Python alone is thousands.
        val packed = org.jetbrains.compose.resources.stringResource(SharedRes.string.suitcase)
        val parts by androidx.compose.runtime.produceState(emptyList<StoragePart>()) {
            value = withContext(Dispatchers.IO) { measureStorage(context, smart, packed) }
        }
        val cache by androidx.compose.runtime.produceState(0L) { value = withContext(Dispatchers.IO) { sizeOf(context.cacheDir) } }
        val total = parts.sumOf { it.bytes }
        parts.forEach { part ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(part.color))
                Text(part.name ?: stringResource(part.title), color = Color.LightGray, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                Text(android.text.format.Formatter.formatShortFileSize(context, part.bytes), color = Color.White, fontSize = 13.sp)
            }
        }
        if (total == 0L) return@SettingsCard
        Box(Modifier.fillMaxWidth().height(172.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(140.dp)) {
                val stroke = 14.dp.toPx()
                val across = Size(size.minDimension - stroke, size.minDimension - stroke)
                var from = -90f
                parts.forEach { part ->
                    val sweep = 360f * part.bytes / total
                    drawArc(part.color, from, sweep, useCenter = false, topLeft = Offset(stroke / 2, stroke / 2), size = across, style = Stroke(stroke))
                    from += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(android.text.format.Formatter.formatShortFileSize(context, total), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Hint(stringResource(R.string.common_total))
            }
        }
        Hint(stringResource(R.string.storage_of_cache, android.text.format.Formatter.formatShortFileSize(context, cache)))
    }
}

/** [name] when it is a program's and has no translation. */
private class StoragePart(val title: Int, val bytes: Long, val color: Color, val name: String? = null)

private fun sizeOf(vararg files: File): Long = files.sumOf { top -> top.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

/** Everything the app has on the disk, the largest first. Walks its folders: call it off the main thread. */
private fun measureStorage(context: Context, smart: String, packed: String): List<StoragePart> {
    val files = context.filesDir
    val cache = context.cacheDir
    val known = listOf(
        StoragePart(R.string.storage_apart, sizeOf(File(files, "singing")), Color(0xFFFFC107)),
        StoragePart(R.string.settings_stream_cache, sizeOf(File(com.varuna.rustify.audio.StreamRouting.cacheRoot(context))), Color(0xFFFF9800)),
        StoragePart(0, sizeOf(File(files, "offline")), Color(0xFF9C27B0), name = smart),
        StoragePart(0, sizeOf(File(files, "suitcase")), Color(0xFF673AB7), name = packed),
        StoragePart(R.string.storage_streamed, sizeOf(File(cache, "audio_cache")), Color(0xFFFF5722)),
        StoragePart(R.string.storage_images, sizeOf(File(cache, "image_cache"), File(files, "covers")), Color(0xFF2196F3)),
        StoragePart(R.string.storage_languages, sizeOf(File(context.noBackupFilesDir, "com.google.mlkit.translate.models")), Color(0xFF00BCD4)),
        StoragePart(R.string.storage_lists, files.listFiles { f -> f.name.endsWith("_cache.json") }.orEmpty().sumOf { it.length() }, Color(0xFF8BC34A)),
        StoragePart(0, sizeOf(File(context.noBackupFilesDir, "youtubedl-android")), Color(0xFFE91E63), name = "yt-dlp"),
        StoragePart(0, sizeOf(File(context.dataDir, "app_webview"), File(cache, "WebView")), Color(0xFF607D8B), name = "WebView"),
        StoragePart(0, sizeOf(File(context.applicationInfo.sourceDir).parentFile!!), Color(0xFF795548), name = "Rustify"),
    )
    // Of the whole folder, so that nothing the app keeps goes unsaid.
    val rest = sizeOf(context.dataDir, File(context.applicationInfo.sourceDir).parentFile!!) - known.sumOf { it.bytes }
    return (known.sortedByDescending { it.bytes } + StoragePart(R.string.storage_other, rest.coerceAtLeast(0), Color(0xFF1DB954))).filter { it.bytes >= 1024 }
}
