// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/PluginsSection.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.audio.AudioSourceRegistry
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.Plugin
import com.varuna.rustify.bridge.Plugins
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.rememberOpenFile
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.RustifySwitch
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource

/** Settings' plugins: what is installed, and a new one from an address or a file, shown before it is accepted. */
@Composable
internal fun PluginsSection(onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val all by Plugins.all.collectAsState()
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var looked by remember { mutableStateOf<Plugin?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun doing(change: Boolean, what: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                what()
                // The chain of sources is made of these too.
                if (change) { AudioSourceRegistry.refreshAddons(); Plugins.refresh(); onChanged() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { Plugins.ready() }
    val open = rememberOpenFile(listOf("application/wasm", "application/octet-stream", "*/*"), { _, bytes -> CoreRequests.pluginLook(file = bytes) }) { result ->
        result?.onSuccess { looked = it; error = null }?.onFailure { error = it.message }
    }

    SettingsFold(stringResource(Res.string.plugins)) {
        Hint(stringResource(Res.string.plugins_desc))
        all.forEach { plugin ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(plugin.manifest.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("${does(plugin)} · ${plugin.manifest.version}", color = Color.Gray, fontSize = 12.sp)
                }
                Switch(plugin.enabled, { on -> doing(true) { CoreRequests.pluginEnable(plugin.manifest.id, on) } }, colors = RustifySwitch.colors())
                IconButton(onClick = { doing(true) { CoreRequests.pluginUninstall(plugin.manifest.id) } }) {
                    Icon(Icons.Default.Delete, stringResource(Res.string.plugins_remove), tint = Color(0xFFAA4444))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(url, { url = it; error = null }, Modifier.fillMaxWidth(), enabled = !busy, label = { Text(stringResource(Res.string.plugins_url)) }, singleLine = true)
        error?.let { Text(it, Modifier.padding(top = 6.dp), color = Color(0xFFCC5555), fontSize = 12.sp) }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            Button({ doing(false) { looked = CoreRequests.pluginLook(url = url) } }, Modifier.weight(1f), enabled = !busy && url.isNotBlank()) { Text(stringResource(Res.string.plugins_look)) }
            OutlinedButton({ open() }, Modifier.weight(1f), enabled = !busy) { Text(stringResource(Res.string.plugins_file), color = Color.White) }
        }
    }

    looked?.let { plugin ->
        AlertDialog(
            onDismissRequest = { looked = null },
            containerColor = solid(0x28),
            title = { Text(plugin.manifest.name, color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${plugin.manifest.id} · ${plugin.manifest.version}\n${does(plugin)}", color = Color.LightGray, fontSize = 13.sp)
                    plugin.manifest.description?.let { Text(it, color = Color.White, fontSize = 14.sp) }
                    val hosts = plugin.manifest.hosts
                    Text(
                        if (hosts.isEmpty()) stringResource(Res.string.plugins_alone) else stringResource(Res.string.plugins_hosts, hosts.joinToString("\n")),
                        color = Color.White, fontSize = 14.sp,
                    )
                    // One that only draws is told nothing of the songs.
                    if (plugin.manifest.kinds.any { it != Plugins.VISUAL }) Text(stringResource(Res.string.plugins_told), color = Color.Gray, fontSize = 12.sp)
                    Text("SHA-256 ${plugin.sha256}", color = Color.Gray, fontSize = 10.sp)
                }
            },
            confirmButton = {
                TextButton({ looked = null; doing(true) { CoreRequests.pluginInstall(plugin.sha256); url = "" } }) { Text(stringResource(Res.string.plugins_install), color = AccentColor) }
            },
            dismissButton = { TextButton({ looked = null }) { Text(stringResource(Res.string.cancel), color = Color.LightGray) } },
        )
    }
}

@Composable
private fun does(plugin: Plugin): String = plugin.manifest.kinds.mapNotNull {
    when (it) {
        Plugins.STREAM -> Res.string.plugins_stream
        Plugins.LYRICS -> Res.string.plugins_lyrics
        Plugins.FACTS -> Res.string.plugins_facts
        Plugins.VISUAL -> Res.string.plugins_visual
        else -> null
    }
}.map { stringResource(it) }.joinToString(", ")

/** What a plugin draws of the song: a small picture, made larger. It knows what the song is doing and not which it is. */
@OptIn(DelicateCoroutinesApi::class)
@Composable
internal fun PluginPicture(plugin: Plugin, look: Look, position: State<Long>, insight: SongInsight?) {
    val id = plugin.manifest.id
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= maxHeight
        val short = if (wide) maxHeight / maxWidth else maxWidth / maxHeight
        val side = (LONG_SIDE * short).toInt().coerceIn(40, LONG_SIDE)
        val width = if (wide) LONG_SIDE else side
        val height = if (wide) side else LONG_SIDE
        var picture by remember(id) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(id, width, height, look) {
            try {
                var last = 0L
                var drawn = -1L
                while (true) {
                    // Thirty a second is smooth and half the work, and a song that is stopped has nothing new to show.
                    val now = withFrameMillis { it }
                    val ms = position.value
                    if (now - last < PICTURE_MS || ms == drawn) continue
                    last = now
                    drawn = ms
                    val colour = look.colour(ms)
                    picture = CoreRequests.pluginDraw(id, width, height, buildJsonObject {
                        put("ms", ms)
                        put("beat", look.push(ms))
                        put("level", look.level(ms))
                        put("bpm", insight?.bpm ?: 0f)
                        put("red", colour.red)
                        put("green", colour.green)
                        put("blue", colour.blue)
                    }).decodeToImageBitmap()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Plugins", "$id stopped drawing", e)
            }
        }
        // Outlives the screen, which is going when this is called.
        DisposableEffect(id) { onDispose { GlobalScope.launch { runCatching { CoreRequests.pluginRest(id) } } } }
        picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    }
}

private const val LONG_SIDE = 192

/** A little under a thirtieth of a second, so that a screen of 60 is drawn on every other frame. */
private const val PICTURE_MS = 30L
