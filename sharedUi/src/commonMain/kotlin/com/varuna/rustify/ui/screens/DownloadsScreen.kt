package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.material.icons.filled.Refresh
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.util.RecentDownloads
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.bridge.FullTrack
import coil3.compose.AsyncImage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.DownloadStatus
import com.varuna.rustify.bridge.DownloadTask

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onPlay: (List<FullTrack>, Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenCustom: () -> Unit = {}
) {
    val services = com.varuna.rustify.ui.LocalAppServices.current
    val downloads by services.downloads.collectAsState()
    val prefs = com.varuna.rustify.ui.LocalAppPlatform.current.prefs()
    var kept by remember { mutableStateOf(RecentDownloads.list(prefs)) }
    val ended = downloads.count { it.status == DownloadStatus.COMPLETE }
    LaunchedEffect(ended) { kept = RecentDownloads.list(prefs) }
    // One that ended is among the kept ones, unless nothing but its name was known.
    val tasks = downloads.filter { it.status != DownloadStatus.COMPLETE || it.track == null }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                title = { Text(stringResource(Res.string.home_downloads), color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                actions = {
                    if (kept.isNotEmpty() || downloads.any { it.status == DownloadStatus.COMPLETE || it.status == DownloadStatus.ERROR }) {
                        TextButton(onClick = { services.clearCompleted(); RecentDownloads.clear(prefs); kept = emptyList() }) {
                            Text(stringResource(Res.string.downloads_clear), color = AccentColor)
                        }
                    }
                    // Custom download by URL: paste any link to choose video/audio qualities.
                    IconButton(onClick = onOpenCustom) {
                        Icon(Icons.Default.AddLink, contentDescription = stringResource(Res.string.cd_title), tint = AccentColor)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground)
            )
        },
        containerColor = PageBackground,
        modifier = modifier
    ) { innerPadding ->
        if (tasks.isEmpty() && kept.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                Text(stringResource(Res.string.downloads_no_active), color = Color.Gray, style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(
                contentPadding = innerPadding,
                modifier = Modifier.fillMaxSize()
            ) {
                items(tasks, key = { "task:${it.id}" }) { task ->
                    val folder = prefs.getString("download_directory")
                    val again = task.track?.let { track ->
                        folder?.let { { services.enqueueDownload(task.id, task.title, task.artist, it, track = track) } }
                    }
                    DownloadRow(task, Modifier.animateItem(), again, { services.cancelDownload(task.id) }) { task.track?.let { onPlay(listOf(it), 0) } }
                }
                if (kept.isNotEmpty()) item(key = "recent") {
                    Text(
                        stringResource(Res.string.downloads_recent), color = Color.White, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                itemsIndexed(kept, key = { _, track -> "kept:${track.id}" }) { index, track ->
                    SearchResultRow(
                        track.name, track.artists.joinToString(", ") { it.name }, track.effectiveCoverUrl(),
                        onClick = { onPlay(kept, index) }, modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(task: DownloadTask, modifier: Modifier, onRetry: (() -> Unit)?, onCancel: () -> Unit, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(enabled = task.track != null, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(56.dp).clip(rounded(4.dp)).background(tone(0x28)), contentAlignment = Alignment.Center) {
            val cover = task.track?.effectiveCoverUrl()
            if (cover != null) AsyncImage(cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(if (cover == null) Modifier else Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                when (task.status) {
                    DownloadStatus.COMPLETE -> Icon(Icons.Default.CheckCircle, contentDescription = stringResource(Res.string.track_menu_download_complete), tint = AccentColor)
                    DownloadStatus.ERROR -> Icon(Icons.Default.Error, contentDescription = stringResource(Res.string.general_error), tint = Color(0xFFFF6B6B))
                    else -> Icon(Icons.Default.FileDownload, contentDescription = stringResource(Res.string.a11y_downloading), tint = Color.White)
                }
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = task.title,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = task.artist,
                    color = Color.LightGray,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                
                if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.RESOLVING) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when(task.status) {
                            DownloadStatus.QUEUED -> stringResource(Res.string.track_menu_connecting)
                            DownloadStatus.RESOLVING -> stringResource(Res.string.track_menu_getting_url)
                            DownloadStatus.DOWNLOADING -> stringResource(Res.string.track_menu_download_progress, task.progress)
                        },
                        color = AccentColor,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            if (task.status == DownloadStatus.ERROR && task.errorMessage != null) Text(
                text = task.errorMessage.orEmpty(),
                color = Color(0xFFFF6B6B),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.RESOLVING) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { if (task.status == DownloadStatus.DOWNLOADING) task.progress / 100f else 0f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = AccentColor,
                    trackColor = tone(0x33),
                )
            }
        }
        if (task.status == DownloadStatus.ERROR && onRetry != null) IconButton(onClick = onRetry) {
            Icon(Icons.Default.Refresh, contentDescription = stringResource(Res.string.general_retry), tint = Color.White)
        }
        // Stops one that is going, and takes a failed one off the list.
        if (task.status != DownloadStatus.COMPLETE) IconButton(onClick = onCancel) {
            Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.cancel), tint = Color.LightGray)
        }
    }
}
