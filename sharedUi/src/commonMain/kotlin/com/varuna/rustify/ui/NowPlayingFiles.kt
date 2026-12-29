// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/NowPlayingFiles.kt
package com.varuna.rustify.ui

import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.player.PlayerController
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What plays, in files other programs read: a text and a cover for OBS, and a small page that is drawn over a stream as it
 * is. On the computer only; a phone's apps cannot read one another's.
 */
object NowPlayingFiles {
    private const val KEY = "now_playing_files"

    val on = MutableStateFlow(false)

    fun offered(platform: AppPlatform) = platform.kind == AppPlatform.Kind.DESKTOP
    fun folder(platform: AppPlatform): AppFile = platform.filesDir.child("now-playing")

    fun choose(prefs: KeyValueStore, chosen: Boolean) {
        prefs.putBoolean(KEY, chosen)
        on.value = chosen
    }

    suspend fun follow(player: PlayerController, platform: AppPlatform) {
        if (!offered(platform)) return
        on.value = platform.prefs().getBoolean(KEY, false)
        val folder = folder(platform)
        val songs = player.state.map { s -> s.currentTrack?.let { Song(it.name, it.artists.joinToString(", ") { a -> a.name }, it.album?.name.orEmpty(), it.effectiveCoverUrl().orEmpty(), s.isPlaying) } }
        var cover: String? = null
        combine(on, songs.distinctUntilChanged()) { wanted, song -> song.takeIf { wanted } }.collectLatest { song ->
            song ?: return@collectLatest
            try {
                folder.makeDirs()
                folder.child("overlay.html").let { if (it.readTextOrNull() != OVERLAY) it.writeTextAtomically(OVERLAY) }
                if (song.cover != cover) {
                    val bytes = if (song.cover.startsWith("http")) httpClient().use { it.get(song.cover).readRawBytes() } else ByteArray(0)
                    folder.child("cover.jpg").writeAllBytes(bytes)
                    cover = song.cover
                }
                folder.child("song.txt").writeTextAtomically(if (song.playing) "${song.artist} – ${song.title}" else "")
                val told = buildJsonObject { put("title", song.title); put("artist", song.artist); put("album", song.album); put("playing", song.playing); put("cover", song.cover) }.toString()
                folder.child("song.json").writeTextAtomically(told)
                // A page opened from the disk may not read a file, but it may run one.
                folder.child("song.js").writeTextAtomically("song($told)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("NowPlayingFiles", "not written", e)
            }
        }
    }

    private data class Song(val title: String, val artist: String, val album: String, val cover: String, val playing: Boolean)

    private val OVERLAY = """
        <!doctype html><meta charset="utf-8"><title>Rustify</title>
        <style>
        body { margin: 0; font: 600 26px system-ui, sans-serif; color: #fff; text-shadow: 0 1px 6px #000a; }
        #card { display: inline-flex; align-items: center; gap: 18px; padding: 14px 26px 14px 14px; border-radius: 20px; background: #000b; transition: opacity .6s; opacity: 0; }
        #cover { width: 96px; height: 96px; border-radius: 12px; object-fit: cover; }
        #artist { font-weight: 400; font-size: 20px; opacity: .8; }
        </style>
        <div id="card"><img id="cover" alt=""><div><div id="title"></div><div id="artist"></div></div></div>
        <script>
        let last = '';
        function song(s) {
          document.getElementById('card').style.opacity = s.playing ? 1 : 0;
          const now = JSON.stringify(s); if (now === last) return; last = now;
          document.getElementById('title').textContent = s.title;
          document.getElementById('artist').textContent = s.artist;
          document.getElementById('cover').src = 'cover.jpg?' + Date.now();
        }
        setInterval(() => { const js = document.createElement('script'); js.src = 'song.js?' + Date.now(); js.onload = js.onerror = () => js.remove(); document.head.append(js); }, 1000);
        </script>
    """.trimIndent()
}
