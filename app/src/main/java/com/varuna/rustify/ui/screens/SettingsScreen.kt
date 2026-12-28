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
            JamSection(context)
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
    R.string.jam_title to SettingsSlot.DEVICES,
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
        // Measured off the main thread, once per visit (4.7). It walks every file the app
        // keeps - the yt-dlp Python install alone is thousands of them - and opens the APK
        // as a zip. Done inline in composition, as it was, that ran on the main thread on
        // every recomposition: most of the seconds this screen took to appear.
        val sizes by androidx.compose.runtime.produceState<StorageSizes?>(null) {
            value = withContext(Dispatchers.IO) { measureStorage(context) }
        }
        val measured = sizes ?: StorageSizes()
        val ytdlpBinaryBytes = measured.ytdlp
        val ffmpegBinaryBytes = measured.ffmpeg
        val ffprobeBinaryBytes = measured.ffprobe
        val localMusicCacheBytes = measured.localMusic
        val spotifyCacheBytes = measured.spotify
        val userDataBytes = measured.userData
        val audioCacheBytes = measured.audioCache
        val imageCacheBytes = measured.imageCache
        val totalBytes = measured.total

        fun formatBytesLocal(bytes: Long): String = when {
            bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
            bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
            bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }

        // Storage breakdown rows
        @Composable
        fun StorageRow(label: String, bytes: Long, color: Color) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(color))
                    Spacer(modifier = Modifier.padding(start = 8.dp).width(8.dp))
                    Text(label, color = Color.LightGray, fontSize = 13.sp)
                }
                Text(formatBytesLocal(bytes), color = Color.White, fontSize = 13.sp)
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        if (ytdlpBinaryBytes > 0) StorageRow("yt-dlp (Python Env)", ytdlpBinaryBytes, Color(0xFFE91E63))
        if (ffmpegBinaryBytes > 0) StorageRow("FFmpeg Binary", ffmpegBinaryBytes, Color(0xFF9C27B0))
        if (ffprobeBinaryBytes > 0) StorageRow("FFprobe Binary", ffprobeBinaryBytes, Color(0xFF673AB7))
        if (localMusicCacheBytes > 0) StorageRow("Local Music Cache", localMusicCacheBytes, Color(0xFF00BCD4))
        if (spotifyCacheBytes > 0) StorageRow("Spotify Cache", spotifyCacheBytes, Color(0xFF8BC34A))
        StorageRow("Other User Data", userDataBytes, AccentColor)
        StorageRow("Audio Cache", audioCacheBytes, Color(0xFFFF9800))
        StorageRow("Image Cache", imageCacheBytes, Color(0xFF2196F3))
        Spacer(modifier = Modifier.height(4.dp))
        StorageRow("Total", totalBytes, Color.White)

        Spacer(modifier = Modifier.height(16.dp))
        // Storage donut chart.
        val chartColors = listOf(Color(0xFFE91E63), Color(0xFF9C27B0), Color(0xFF673AB7), Color(0xFF00BCD4), Color(0xFF8BC34A), Color(0xFF1DB954), Color(0xFFFF9800), Color(0xFF2196F3))
        val chartValues = listOf(ytdlpBinaryBytes.toFloat(), ffmpegBinaryBytes.toFloat(), ffprobeBinaryBytes.toFloat(), localMusicCacheBytes.toFloat(), spotifyCacheBytes.toFloat(), userDataBytes.toFloat(), audioCacheBytes.toFloat(), imageCacheBytes.toFloat())
        val totalForChart = chartValues.sum()
        if (totalForChart > 0) {
            Box(
                modifier = Modifier.fillMaxWidth().height(160.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(140.dp)) {
                    val strokeWidth = 14.dp.toPx()
                    val radius = (size.minDimension - strokeWidth) / 2
                    val topLeft = Offset(
                        (size.width - radius * 2) / 2,
                        (size.height - radius * 2) / 2
                    )
                    val arcSize = Size(radius * 2, radius * 2)
                    var startAngle = -90f
                    for (i in chartValues.indices) {
                        if (chartValues[i] > 0) {
                            val sweep = (chartValues[i] / totalForChart) * 360f
                            drawArc(
                                color = chartColors[i],
                                startAngle = startAngle,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokeWidth)
                            )
                            startAngle += sweep
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(formatBytesLocal(totalBytes), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Hint(stringResource(R.string.common_total))
                }
            }
        }
    }
}

/** What the storage breakdown in General shows, in bytes. All zero until measured. */
private data class StorageSizes(
    val ytdlp: Long = 0, val ffmpeg: Long = 0, val ffprobe: Long = 0,
    val localMusic: Long = 0, val spotify: Long = 0, val userData: Long = 0,
    val audioCache: Long = 0, val imageCache: Long = 0, val total: Long = 0,
)

/** Walks the app's directories and reads the bundled binaries' sizes. Disk-heavy: call it off the main thread. */
private fun measureStorage(context: Context): StorageSizes {
    fun File.dirSize(): Long {
        if (!exists()) return 0L
        return if (isDirectory) listFiles()?.sumOf { it.dirSize() } ?: 0L else length()
    }
    val filesDir = context.filesDir
    val cacheDir = context.cacheDir
    val ytdlp = File(context.noBackupFilesDir, "youtubedl-android").dirSize()
    var ffmpeg = 0L
    var ffprobe = 0L
    runCatching {
        java.util.zip.ZipFile(context.applicationInfo.sourceDir).use { apk ->
            for (entry in apk.entries()) {
                if (entry.name.endsWith("libffmpeg.zip.so")) ffmpeg = entry.size
                if (entry.name.endsWith("libffprobe.zip.so")) ffprobe = entry.size
            }
        }
    }
    val localMusic = File(filesDir, "covers").dirSize() + File(filesDir, "local_music_cache.json").length()
    val spotify = listOf(
        "spotify_liked_tracks_cache.json", "spotify_saved_playlists_cache.json",
        "spotify_saved_albums_cache.json", "spotify_followed_artists_cache.json"
    ).sumOf { File(filesDir, it).length() }
    val allFiles = filesDir.dirSize()
    val audio = File(cacheDir, "audio_cache").dirSize()
    val images = File(cacheDir, "image_cache").dirSize()
    return StorageSizes(
        ytdlp = ytdlp, ffmpeg = ffmpeg, ffprobe = ffprobe,
        localMusic = localMusic, spotify = spotify,
        userData = maxOf(0L, allFiles - (localMusic + spotify)),
        audioCache = audio, imageCache = images,
        total = allFiles + audio + images + ytdlp + ffmpeg,
    )
}
