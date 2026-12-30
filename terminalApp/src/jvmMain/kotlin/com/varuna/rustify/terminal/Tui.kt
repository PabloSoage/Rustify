package com.varuna.rustify.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.BrowseSection
import com.varuna.rustify.bridge.BrowseSectionItem
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.PublicHome
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackFavorites
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.bridge.YtmAlbumSlim
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.bridge.decodeWire
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.engine.EffectsConfig
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.engine.VolumeLevel
import com.varuna.rustify.cast.CastDiscovery
import com.varuna.rustify.metrics.PlayStats
import com.varuna.rustify.player.PlaybackContext
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.DesktopAppServices
import com.varuna.rustify.ui.StringEnvironment
import com.varuna.rustify.ui.downloadToFolder
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.screens.label
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** A text in the interface's language, read from the program's own files once. */
object Words {
    private val read = ConcurrentHashMap<StringResource, String>()
    fun forget() = read.clear()
    operator fun get(resource: StringResource): String = read.getOrPut(resource) { runBlocking { getString(StringEnvironment.current!!, resource) } }
    fun of(resource: StringResource, vararg args: Any): String =
        args.foldIndexed(this[resource]) { i, text, arg -> text.replace("%${i + 1}\$s", arg.toString()).replace("%${i + 1}\$d", arg.toString()) }
}

enum class Place(val key: Char, val word: StringResource) {
    HOME('1', Res.string.nav_home), SEARCH('2', Res.string.nav_search), LIBRARY('3', Res.string.nav_library),
    QUEUE('4', Res.string.queue_title), LYRICS('5', Res.string.tui_lyrics), DOWNLOADS('6', Res.string.settings_cat_downloads),
    STATS('7', Res.string.tui_stats), SETTINGS('8', Res.string.settings_title),
}

/** Something being written at the foot of the screen. */
class Prompt(val label: String, text: String = "", val secret: Boolean = false, val live: (String) -> Unit = {}, val done: (String) -> Unit) {
    var text by mutableStateOf(text)
}

/** Everything the screens show and what the keys do. All of it on the player's thread. */
class Tui(
    val platform: AppPlatform,
    val services: DesktopAppServices,
    val queue: QueuePlayer,
    val player: PlayerController,
    val repo: SpotifyRepository,
    val scope: CoroutineScope,
    private val onLanguage: (String) -> Unit,
) {
    val ytm = YtMusicRepository(platform.filesDir)
    val covers = Covers(scope)
    var place by mutableStateOf(Place.HOME)
    var prompt by mutableStateOf<Prompt?>(null)
    var help by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    var spotify by mutableStateOf(false)
    var quit by mutableStateOf(false)

    // Set by the view as it draws: where things are, for the mouse, and how many rows a page has.
    var height = 10
    var hits: (Int, Int) -> Hit? = { _, _ -> null }

    sealed interface Hit {
        data class Row(val index: Int) : Hit
        data class Go(val place: Place) : Hit
        data class Seek(val part: Float) : Hit
        data object PlayPause : Hit
    }

    private val stacks = Place.entries.associateWith { mutableStateOf(listOf(root(it))) }
    val page: Page get() = stacks.getValue(place).value.last()
    val path: List<String> get() = stacks.getValue(place).value.map { it.title }

    private val prefs get() = platform.prefs()
    private val track: FullTrack? get() = player.state.value.currentTrack

    fun say(text: String) { note = text }

    fun open(page: Page) { stacks.getValue(place).let { it.value += page } }

    fun back(): Boolean = stacks.getValue(place).let { stack ->
        when {
            page.filter.isNotEmpty() -> { page.filter = ""; true }
            stack.value.size > 1 -> { stack.value = stack.value.dropLast(1); true }
            else -> false
        }
    }

    /** Called when a page is on the screen: asks for what it needs, once. */
    fun ask(page: Page) {
        val load = page.load ?: return
        if (page.asked) return
        page.asked = true
        page.problem = null
        scope.launch {
            try {
                page.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                page.problem = e.message ?: e.toString()
            }
        }
    }

    // --- pages

    private fun root(place: Place): Page = when (place) {
        Place.HOME -> home()
        Place.SEARCH -> Page(Words[Res.string.nav_search], live = { listOf(Entry("/  " + Words[Res.string.tui_search_hint], run = ::startSearch)) })
        Place.LIBRARY -> library()
        Place.QUEUE -> Page(Words[Res.string.queue_title], live = {
            val st = player.state.value
            st.queue.mapIndexed { i, t -> song(t, mark = i == player.currentQueuePosition(st)) }
        })
        Place.LYRICS -> Page(Words[Res.string.tui_lyrics])
        Place.DOWNLOADS -> Page(Words[Res.string.settings_cat_downloads], live = {
            services.downloads.value.map { d ->
                Entry(d.title, d.artist, d.errorMessage ?: if (d.progress in 1..99) "${d.progress} %" else d.status.name.lowercase(), track = d.track, cover = d.track?.effectiveCoverUrl(), run = {})
            }
        })
        Place.STATS -> stats(30)
        Place.SETTINGS -> settings()
    }

    private fun home(): Page = Page(Words[Res.string.nav_home], load = {
        coroutineScope {
            val sections = async { if (spotify) repo.getBrowseSections() else PublicHome.sections(platform, repo) }
            val music = async { if (prefs.getBoolean("enable_ytm_music", true)) runCatching { ytm.ensureHome(com.varuna.rustify.ui.screens.ytmHomeSeeds(track?.id, ytm.allFavorites)) } }
            val again = runCatching { CoreRequests.listenAgain(deviceZoneOffsetsJson(), 12, 0) }.getOrNull()
            val mine = again?.songs.orEmpty().map { song(it.toFullTrack()) }
            music.await()
            loaded = titled(Words[Res.string.tui_again], mine.take(12)) + sections.await().flatMap(::section) + youtubeHome()
        }
    })

    private fun youtubeHome(): List<Entry> = ytm.home?.shelves.orEmpty().flatMap { shelf ->
        titled(
            "YouTube Music · " + (com.varuna.rustify.ui.screens.shelfTitle(shelf.id)?.let { Words[it] } ?: shelf.title),
            shelf.tracks.map { song(it.toFullTrack()) } + shelf.albums.map(::ytmAlbum) + shelf.artists.map { ytmArtist(it.id, it.name) } +
                shelf.playlists.map { ytmPlaylist(it.playlistId, it.title, it.author.orEmpty(), it.thumbnailUrl) },
        )
    }

    private fun titled(title: String, rows: List<Entry>) = if (rows.isEmpty()) rows else listOf(Entry(title, heading = true)) + rows

    private fun section(s: BrowseSection) = titled(s.title, s.items.map {
        when (it) {
            is BrowseSectionItem.AlbumItem -> album(it.album.id, it.album.name, it.album.artists.joinToString(", ") { a -> a.name }, it.album.images)
            is BrowseSectionItem.PlaylistItem -> playlist(it.playlist.id, it.playlist.name, it.playlist.owner?.name ?: it.playlist.description.orEmpty(), it.playlist.images)
        }
    })

    private fun library(): Page = Page(Words[Res.string.nav_library], live = {
        fun count(n: Int) = if (n == 0) "" else "$n"
        val liked = Words[Res.string.library_tab_liked_tracks]
        val own = buildList {
            if (repo.likedTracks.isNotEmpty() || spotify) add(Entry("♥ $liked", "Spotify", count(repo.likedTracks.size), open = {
                Page(liked, PlaybackContext(PlaybackContext.LIKED_SONGS_ID, liked), live = { repo.likedTracks.map { song(it) } })
            }))
            val hearts = ytm.allFavorites
            if (hearts.isNotEmpty()) add(Entry("♥ $liked", "YouTube Music", count(hearts.size), open = {
                Page(liked, live = { ytm.allFavorites.map { song(it.toFullTrack()) } })
            }))
            add(Entry("▤ " + Words[Res.string.settings_local_music], right = count(repo.localTracks.size), open = {
                Page(Words[Res.string.settings_local_music], live = {
                    if (repo.localTracks.isEmpty()) listOf(Entry(Words[Res.string.tui_local_hint], run = { place = Place.SETTINGS }))
                    else repo.localTracks.map { song(it) }
                })
            }))
        }
        own + titled(Words[Res.string.search_filter_playlists],
            repo.savedPlaylists.map { playlist(it.id, it.name, it.owner?.name.orEmpty(), it.images) } +
                YtmAccountSession.library.playlists.map { ytmPlaylist(it.playlistId, it.title, "YouTube Music", it.thumbnailUrl) } +
                ytm.playlists.map { list -> Entry(list.name, "YouTube Music", count(list.items.size), cover = list.items.firstOrNull()?.thumbnailUrl, open = { Page(list.name, live = { list.items.map { song(it.toFullTrack()) } }) }) } +
                repo.localPlaylists.map { list -> Entry(list.name, Words[Res.string.auto_section_local], count(list.trackIds.size), open = { Page(list.name, live = { repo.localPlaylistTracks(list.id).map { song(it) } }) }) },
        ) + titled(Words[Res.string.search_filter_albums],
            repo.savedAlbums.map { a -> album(a.id, a.name, a.artists.joinToString(", ") { it.name }, a.images) } + ytm.savedAlbums.map(::ytmAlbum),
        ) + titled(Words[Res.string.search_filter_artists],
            repo.followedArtists.map { artist(it.id, it.name, it.images) } + ytm.savedArtists.map { ytmArtist(it.id, it.name) },
        )
    })

    private fun stats(days: Int): Page = Page(Words[Res.string.tui_stats], load = {
        val now = System.currentTimeMillis()
        val s = decodeWire<PlayStats>(NativeEngine.playStats(if (days == 0) 0 else now - days * 86_400_000L, now, deviceZoneOffsetsJson()))
        val hours = s.playsByHour.let { h -> val most = (h.maxOrNull() ?: 0).coerceAtLeast(1); h.joinToString("") { "▁▂▃▄▅▆▇█"[it * 7 / most].toString() } }
        fun top(title: StringResource, rows: List<com.varuna.rustify.metrics.TopRow>, open: ((com.varuna.rustify.metrics.TopRow) -> (() -> Unit)?)) =
            titled(Words[title], rows.take(25).mapIndexed { i, r -> Entry("%2d  %s".format(i + 1, r.name), r.subtitle, "${r.plays} · ${r.ms / 60_000} min", run = open(r) ?: {}) })
        loaded = titled(Words[Res.string.tui_stats], listOf(7 to Res.string.metrics_range_week, 30 to Res.string.metrics_range_month, 365 to Res.string.metrics_range_year, 0 to Res.string.metrics_all_time).map { (d, word) ->
            Entry((if (d == days) "● " else "○ ") + Words[word], run = { stacks.getValue(Place.STATS).value = listOf(stats(d)) })
        }) + listOf(
            Entry("${s.totalPlays} ${Words[Res.string.metrics_clock_plays]} · ${s.totalMs / 3_600_000} h ${s.totalMs / 60_000 % 60} min", heading = true),
            Entry("0h $hours 23h", heading = true),
        ) + top(Res.string.metrics_top_tracks, s.topTracks) { { search("${it.name} ${it.subtitle}") } } +
            top(Res.string.metrics_top_artists, s.topArtists) { { search(it.name) } } +
            top(Res.string.metrics_top_albums, s.topAlbums) { { search("${it.name} ${it.subtitle}") } }
    })

    private fun settings(): Page = Page(Words[Res.string.settings_title], live = {
        changes.value
        fun toggle(word: StringResource, key: String, default: Boolean) = Entry(Words[word], right = if (prefs.getBoolean(key, default)) "●" else "○", run = {
            prefs.putBoolean(key, !prefs.getBoolean(key, default)); applied()
        })
        val accounts = listOf(
            if (spotify) Entry("Spotify", Words[Res.string.onboarding_connected], Words[Res.string.settings_listenbrainz_disconnect], run = { scope.launch { repo.logout(); spotify = false; again() } })
            else Entry("Spotify", Words[Res.string.tui_cookie_hint].replace("%1\$s", "sp_dc"), Words[Res.string.spotify_sign_in], run = ::connectSpotify),
            YtmAccountSession.account.let { a ->
                if (a != null) Entry("YouTube Music", a.name.ifBlank { Words[Res.string.onboarding_connected] }, Words[Res.string.settings_listenbrainz_disconnect], run = { scope.launch { YtmAccountSession.disconnect(); again() } })
                else Entry("YouTube Music", Words[Res.string.tui_cookie_hint].replace("%1\$s", "Cookie"), Words[Res.string.onboarding_start_login], run = ::connectYtm)
            },
        )
        fun folder(word: StringResource, key: String, after: () -> Unit = {}) = Entry(Words[word], prefs.getString(key).orEmpty(), run = {
            prompt = Prompt(Words[word], prefs.getString(key).orEmpty()) { typed ->
                val path = typed.trim().let { if (it.startsWith("~")) System.getProperty("user.home") + it.drop(1) else it }
                when {
                    path.isEmpty() -> prefs.remove(key)
                    File(path).isDirectory || File(path).mkdirs() -> prefs.putString(key, File(path).absolutePath)
                    else -> return@Prompt say(Words.of(Res.string.tui_no_folder, path))
                }
                changes.value++; after()
            }
        })
        val language = prefs.getString("app_language") ?: "system"
        titled(Words[Res.string.tui_accounts], accounts) +
            titled(Words[Res.string.settings_cat_downloads], listOf(folder(Res.string.settings_download_dir, "download_directory"))) +
            titled(Words[Res.string.settings_local_music], listOf(Entry(Words[Res.string.tui_add_folder], prefs.getStringSet(LOCAL_FOLDERS, emptySet()).joinToString(", "), if (repo.isScanningLocalTracks) "…" else "", run = ::addLocalFolder))) +
            titled(Words[Res.string.tui_sound], listOf(
                toggle(Res.string.settings_normalize_volume, EffectsConfig.KEY_NORMALIZE, true),
                *(if (!prefs.getBoolean(EffectsConfig.KEY_NORMALIZE, true)) emptyArray() else arrayOf(VolumeLevel.of(prefs).let { level ->
                    Entry("  " + Words[level.label], "", "›", run = {
                        prefs.putString(EffectsConfig.KEY_LEVEL, VolumeLevel.entries[(level.ordinal + 1) % VolumeLevel.entries.size].name); applied()
                    })
                })),
                toggle(Res.string.settings_equalizer, EffectsConfig.KEY_EQ_ENABLED, false),
                Entry(Words[Res.string.settings_casting], if (player.isCasting) "●" else "", open = ::devices),
            )) +
            titled(Words[Res.string.settings_language], LANGUAGES.map { (code, name) -> Entry((if (code == language) "● " else "○ ") + name, run = { prefs.putString("app_language", code); onLanguage(code); renew() }) })
    })

    /** Where there is no sound card, or for the speaker of another room. */
    private fun devices(): Page = Page(Words[Res.string.settings_casting], load = {
        val found = CastDiscovery.search()
        loaded = buildList {
            if (player.isCasting) add(Entry("■ " + Words[Res.string.tui_stop_casting], run = { player.stopCasting(); back() }))
            found.forEach { d -> add(Entry(d.friendlyName, d.address, run = { scope.launch { player.startCastingTo(d)?.let(::say) ?: say(Words.of(Res.string.settings_casting_to, d.friendlyName)) } })) }
        }
    })

    private val changes = mutableStateOf(0)
    private fun applied() { changes.value++; queue.setEffects(EffectsConfig.fromSettings(prefs)) }

    /** Every place from its beginning: another account, another language. */
    private fun renew() { Words.forget(); Place.entries.forEach { stacks.getValue(it).value = listOf(root(it)) } }
    fun again() { stacks.getValue(Place.HOME).value = listOf(home()); changes.value++ }

    // --- rows

    private fun song(t: FullTrack, mark: Boolean = false) = Entry(
        (if (mark) "♪ " else "") + t.name, t.artists.joinToString(", ") { it.name }, if (t.durationMs > 0) clock(t.durationMs.toLong()) else "", track = t, cover = t.effectiveCoverUrl(),
    )

    private fun album(id: String, name: String, by: String, images: List<SpotifyImage>): Entry = images.firstOrNull()?.url.let { cover ->
        Entry(name, by, "›", cover = cover, open = { Page(name, PlaybackContext("album:$id", name, by, cover.orEmpty()), load = { loaded = repo.albumToPlay(id).map { song(it) } }) })
    }

    private fun playlist(id: String, name: String, by: String, images: List<SpotifyImage>): Entry = images.firstOrNull()?.url.let { cover ->
        Entry(name, by, "›", cover = cover, open = { Page(name, PlaybackContext("playlist:$id", name, by, cover.orEmpty()), load = { loaded = repo.playlistToPlay(id).map { song(it) } }) })
    }

    private fun artist(id: String, name: String, images: List<SpotifyImage>): Entry = Entry(name, "", "›", cover = images.firstOrNull()?.url, open = {
        Page(name, load = {
            coroutineScope {
                val songs = async { repo.getArtistTopTracks(id).items }
                val albums = async { repo.getArtistAlbums(id, limit = 50).items }
                loaded = titled(Words[Res.string.metrics_top_tracks], songs.await().map { song(it) }) +
                    titled(Words[Res.string.search_filter_albums], albums.await().map { a -> album(a.id, a.name, a.releaseDate?.take(4).orEmpty(), a.images) })
            }
        })
    })

    private fun ytmAlbum(a: YtmAlbumSlim) = Entry(a.title, a.year?.toString().orEmpty(), "›", cover = a.thumbnailUrl, open = {
        Page(a.title, load = { loaded = ytm.getAlbum(a.browseId)?.tracks.orEmpty().map { song(it.toFullTrack()) } })
    })

    private fun ytmPlaylist(id: String, name: String, by: String, cover: String) = Entry(name, by, "›", cover = cover, open = {
        Page(name, load = { loaded = (YtmAccountSession.playlist(id)?.let { YtmAccountSession.songsOf(id) } ?: ytm.getPlaylist(id))?.tracks.orEmpty().map { song(it.toFullTrack()) } })
    })

    private fun ytmArtist(id: String, name: String) = Entry(name, "YouTube Music", "›", open = {
        Page(name, load = {
            val a = ytm.getArtist(id)
            loaded = titled(Words[Res.string.metrics_top_tracks], a?.topTracks.orEmpty().map { song(it.toFullTrack()) }) + titled(Words[Res.string.search_filter_albums], a?.albums.orEmpty().map(::ytmAlbum))
        })
    })

    // --- what is done

    private fun startSearch() {
        prompt = Prompt(Words[Res.string.nav_search]) { search(it) }
    }

    fun search(text: String) {
        if (text.isBlank()) return
        place = Place.SEARCH
        open(Page("“$text”", plays = false, load = {
            coroutineScope {
                val music = async { runCatching { ytm.search(text) } }
                val catalogue = async { if (spotify) runCatching { repo.searchAll(text, 10) } else null }
                val local = repo.localTracks.filter { t -> fold("${t.name} ${t.artists.joinToString(" ") { it.name }}").let { all -> fold(text).split(' ').all { it in all } } }
                val s = catalogue.await()
                val y = music.await()
                if (s?.isSuccess != true && y.isFailure && local.isEmpty()) throw (y.exceptionOrNull() ?: return@coroutineScope)
                val tracks = Words[Res.string.search_filter_tracks]
                loaded = titled(Words[Res.string.auto_section_local], local.take(10).map { song(it) }) +
                    s?.getOrNull()?.let { r ->
                        titled("$tracks · Spotify", r.tracks.map { song(it) }) +
                            titled("${Words[Res.string.search_filter_artists]} · Spotify", r.artists.take(5).map { artist(it.id, it.name, it.images) }) +
                            titled("${Words[Res.string.search_filter_albums]} · Spotify", r.albums.take(8).map { a -> album(a.id, a.name, a.artists.joinToString(", ") { it.name }, a.images) }) +
                            titled("${Words[Res.string.search_filter_playlists]} · Spotify", r.playlists.take(8).map { playlist(it.id, it.name, it.owner?.name.orEmpty(), it.images) })
                    }.orEmpty() +
                    y.getOrNull()?.let { r ->
                        titled("$tracks · YouTube Music", r.tracks.take(20).map { song(it.toFullTrack()) }) +
                            titled("${Words[Res.string.search_filter_artists]} · YouTube Music", r.artists.take(5).map { ytmArtist(it.id, it.name) }) +
                            titled("${Words[Res.string.search_filter_albums]} · YouTube Music", r.albums.take(8).map(::ytmAlbum)) +
                            titled("${Words[Res.string.search_filter_playlists]} · YouTube Music", r.playlists.take(8).map { ytmPlaylist(it.playlistId, it.title, it.author.orEmpty(), it.thumbnailUrl) })
                    }.orEmpty()
            }
        }))
    }

    /** A link given to the program: what it names is opened, and a song sounds. */
    fun follow(link: LinkTarget): Boolean {
        fun show(page: Page): Boolean { place = Place.SEARCH; open(page); return true }
        return when (link) {
            is LinkTarget.SpotifyTrack, is LinkTarget.YtmTrack -> {
                scope.launch {
                    val t = runCatching { if (link is LinkTarget.YtmTrack) CoreRequests.ytmRadio(link.id).firstOrNull { it.videoId == link.id }?.toFullTrack() else repo.getTrack(link.id) }.getOrNull()
                    if (t != null) player.loadPlaylist(listOf(t)) else say(Words[Res.string.ytm_no_results])
                }
                true
            }
            is LinkTarget.SpotifyAlbum -> show(album(link.id, "Spotify", "", emptyList()).open!!())
            is LinkTarget.SpotifyPlaylist -> show(playlist(link.id, "Spotify", "", emptyList()).open!!())
            is LinkTarget.SpotifyArtist -> show(artist(link.id, "Spotify", emptyList()).open!!())
            is LinkTarget.YtmAlbum -> show(ytmAlbum(YtmAlbumSlim(browseId = link.id, title = "YouTube Music")).open!!())
            is LinkTarget.YtmArtist -> show(ytmArtist(link.id, "YouTube Music").open!!())
            is LinkTarget.YtmPlaylist -> show(ytmPlaylist(link.id, "YouTube Music", "", "").open!!())
        }
    }

    private fun connectSpotify() {
        prompt = Prompt("sp_dc", secret = true) { cookie ->
            if (cookie.isBlank()) return@Prompt
            scope.launch {
                say(Words[Res.string.tui_checking])
                val answer = runCatching { repo.login(cookie.trim().removePrefix("sp_dc=")) }
                spotify = answer.getOrNull()?.success == true
                say(if (spotify) Words[Res.string.onboarding_connected] else answer.getOrNull()?.error ?: answer.exceptionOrNull()?.message ?: Words[Res.string.general_error])
                again()
            }
        }
    }

    private fun connectYtm() {
        prompt = Prompt("Cookie", secret = true) { cookie ->
            if (cookie.isBlank()) return@Prompt
            scope.launch {
                say(Words[Res.string.tui_checking])
                say(if (runCatching { YtmAccountSession.connect(cookie.trim()) }.getOrDefault(false)) Words[Res.string.onboarding_connected] else Words[Res.string.tui_refused])
                again()
            }
        }
    }

    private fun addLocalFolder() {
        prompt = Prompt(Words[Res.string.tui_add_folder]) { typed ->
            val dir = File(typed.trim().let { if (it.startsWith("~")) System.getProperty("user.home") + it.drop(1) else it })
            if (!dir.isDirectory) return@Prompt say(Words.of(Res.string.tui_no_folder, dir.path))
            prefs.putStringSet(LOCAL_FOLDERS, prefs.getStringSet(LOCAL_FOLDERS, emptySet()) + dir.absolutePath)
            repo.scanLocalMusic()
            changes.value++
        }
    }

    fun choose(shuffled: Boolean = false) {
        val row = page.selected ?: return
        val t = row.track
        when {
            t != null && place == Place.QUEUE -> player.playSpecificTrackInQueue(t.id ?: return, queueIndex = queueIndex())
            t != null -> {
                val rows = page.rows().orEmpty()
                val songs = if (page.plays) rows.mapNotNull { it.track } else listOf(t)
                if (shuffled) player.shufflePlay(songs, page.context)
                else player.loadPlaylist(songs, songs.indexOfFirst { it === t }.coerceAtLeast(0), context = page.context)
            }
            row.open != null -> open(row.open.invoke())
            else -> row.run?.invoke()
        }
    }

    /** With a filter the rows are fewer than the queue: a song may be in it twice, so by its row and never by its id. */
    private fun queueIndex(): Int {
        val chosen = page.selected?.track
        return if (page.filter.isBlank()) page.cursor else player.state.value.queue.indexOfFirst { it === chosen }
    }

    private fun aimed(): FullTrack? = if (place == Place.LYRICS) track else page.selected?.track ?: track

    private fun like() {
        val t = aimed() ?: return
        if (!TrackFavorites.canSave(t)) return
        scope.launch { TrackFavorites.toggle(platform.filesDir, t) }
    }

    fun isLiked(t: FullTrack) = TrackFavorites.isSaved(platform.filesDir, t)

    private fun download() {
        val t = aimed() ?: return
        say(if (services.downloadToFolder(listOf(t), platform)) "↓ ${t.name}" else Words[Res.string.settings_no_dir_configured])
    }

    private fun radio() {
        val t = aimed() ?: return
        scope.launch {
            say("${Words[Res.string.common_loading]} ${t.name}")
            val songs = runCatching {
                when (val ref = TrackRef.parse(t.id)) {
                    is TrackRef.Ytm -> CoreRequests.ytmRadio(ref.videoId).map { it.toFullTrack() }
                    is TrackRef.Spotify -> repo.getTrackRadio(ref.id)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
            if (songs.isEmpty()) say(Words[Res.string.ytm_no_results])
            else { player.loadPlaylist(listOf(t) + songs.filter { it.id != t.id }); say("∞ ${t.name}") }
        }
    }

    private fun add() {
        val t = page.selected?.track ?: return
        player.enqueue(t); say("+ ${t.name}")
    }

    fun volume(by: Float) { queue.setVolume((queue.ui.value.volume + by).coerceIn(0f, 1f)) }
    private fun seek(by: Long) { player.state.value.let { player.seekTo((it.positionMs + by).coerceIn(0, it.durationMs.coerceAtLeast(0))) } }

    private fun ends() {
        prompt = null; quit = true
    }

    fun on(input: Input) {
        note = null
        when (input) {
            is Input.Paste -> prompt?.let { it.text += input.text.filter { c -> !c.isISOControl() }; it.live(it.text) }
            is Input.Wheel -> page.move(if (input.up) -3 else 3, height)
            is Input.Click -> when (val hit = hits(input.x, input.y)) {
                is Tui.Hit.Go -> place = hit.place
                is Tui.Hit.Row -> if (page.cursor == hit.index) choose() else { page.cursor = hit.index; page.move(0, height) }
                is Tui.Hit.Seek -> player.seekTo((player.state.value.durationMs * hit.part).toLong())
                Tui.Hit.PlayPause -> player.togglePlayPause()
                null -> Unit
            }
            is Input.Key -> key(input)
        }
    }

    private fun key(k: Input.Key) {
        if (k.ctrl && k.name == "c") return ends()
        prompt?.let { return write(it, k) }
        if (help) { help = false; return }
        when (k.name) {
            "q" -> ends()
            "?", "F1" -> help = true
            " " -> player.togglePlayPause()
            "n", ">" -> player.skipToNext()
            "p", "<" -> player.skipToPrevious()
            "s" -> player.cyclePlaybackMode()
            "+", "=" -> volume(0.05f)
            "-" -> volume(-0.05f)
            "Left" -> if (k.shift) seek(-30_000) else seek(-5_000)
            "Right" -> if (k.shift) seek(30_000) else seek(5_000)
            "Up", "k" -> page.move(-1, height)
            "Down", "j" -> page.move(1, height)
            "PageUp" -> page.move(-height, height)
            "PageDown" -> page.move(height, height)
            "Home", "g" -> page.move(-1_000_000, height)
            "End", "G" -> page.move(1_000_000, height)
            "Enter" -> choose()
            "S" -> choose(shuffled = true)
            "Escape", "Backspace", "h" -> back()
            "Tab" -> place = Place.entries[(place.ordinal + (if (k.shift) Place.entries.size - 1 else 1)) % Place.entries.size]
            "/" -> if (place == Place.SEARCH || place == Place.HOME) startSearch() else page.let { p -> prompt = Prompt("/", p.filter, live = { p.filter = it; p.cursor = 0; p.top = 0; p.show(height) }) { p.filter = it } }
            "f" -> startSearch()
            "a" -> add()
            "l" -> like()
            "d" -> download()
            "r" -> radio()
            "R" -> { page.asked = false; page.loaded = null; ask(page) }
            "x", "Delete" -> if (place == Place.QUEUE && page.selected != null) player.removeFromQueue(queueIndex())
            "X" -> if (place == Place.QUEUE) player.clearUpcoming()
            "u" -> if (place == Place.QUEUE) player.undoRemoval()
            else -> Place.entries.firstOrNull { it.key.toString() == k.name }?.let { place = it }
        }
    }

    private fun write(p: Prompt, k: Input.Key) {
        when {
            k.name == "Escape" -> { prompt = null; if (p.label == "/") p.live("") }
            k.name == "Enter" -> { prompt = null; p.done(p.text) }
            k.name == "Backspace" -> if (p.text.isNotEmpty()) { p.text = p.text.dropLast(if (p.text.length > 1 && p.text.last().isLowSurrogate()) 2 else 1); p.live(p.text) }
            k.ctrl && k.name == "u" -> { p.text = ""; p.live("") }
            k.text != null -> { p.text += k.text; p.live(p.text) }
        }
    }

    // --- the words of what plays

    val lyrics = mutableStateMapOf<String, LyricsResult?>()

    fun askLyrics(t: FullTrack) {
        val id = t.id ?: return
        if (id in lyrics) return
        lyrics[id] = null
        scope.launch {
            runCatching { services.lyrics.getLyrics(id, t.artists.firstOrNull()?.name.orEmpty(), t.name, t.durationMs / 1000) }.getOrNull()?.let { lyrics[id] = it }
        }
    }

    companion object {
        const val LOCAL_FOLDERS = "local_music_directories"
        val LANGUAGES = listOf(
            "system" to "System", "en" to "English", "es" to "Español", "de" to "Deutsch", "fr" to "Français",
            "it" to "Italiano", "pt" to "Português", "pl" to "Polski", "tr" to "Türkçe", "id" to "Bahasa Indonesia", "ru" to "Русский", "ja" to "日本語", "zh" to "中文",
        )
    }
}
