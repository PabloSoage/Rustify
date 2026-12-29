package com.varuna.rustify.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.BrowseSection
import com.varuna.rustify.bridge.BrowseSectionItem
import com.varuna.rustify.bridge.HomeFeedMode
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtmAlbumSlim
import com.varuna.rustify.bridge.YtmArtistRef
import com.varuna.rustify.bridge.YtmHome
import com.varuna.rustify.bridge.YtmHomeShelf
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.ui.screens.HomeScreen
import com.varuna.rustify.ui.screens.HomeYouTube
import com.varuna.rustify.ui.screens.OnboardingScreen
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertNotEquals

/** Home with two services and the first run, drawn; the pictures are left in `build/` to be looked at. */
@OptIn(ExperimentalComposeUiApi::class)
class HomeByServiceTest {
    /** Answers the only thing Home asks for without being touched. */
    private inline fun <reified T> stub(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        if (method.name == "getActiveDownloadCount") MutableStateFlow(0) else null
    } as T

    private fun draw(name: String, width: Int = 720, height: Int = 1500, content: @Composable () -> Unit): Image {
        val scene = ImageComposeScene(width, height, Density(1.75f)) {
            CompositionLocalProvider(LocalAppPlatform provides stub(), LocalAppServices provides stub()) {
                MaterialTheme(darkColorScheme(primary = AccentColor)) { Surface(color = AppBackground, content = content) }
            }
        }
        // The texts are read from their files a moment after the first frame.
        var image = scene.render(0)
        repeat(30) { image = scene.render(it * 32_000_000L); Thread.sleep(10) }
        File("build/$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        return image
    }

    // Two sections of one name and no id, as the public home answers: they are not one.
    private val sections = List(2) {
        BrowseSection(title = "New releases", items = List(6) { i ->
            BrowseSectionItem.AlbumItem(SimpleAlbum(id = "a$i", name = "Album $i", artists = listOf(SimpleArtist("x", "Someone", "", null))))
        })
    }
    private val songs = List(8) { YtmTrack(videoId = "v$it", title = "Song $it", artists = listOf(YtmArtistRef("c", "Björk")), durationSec = 200 + 20 * it) }
    private val youtube = YtmHome(shelves = listOf(
        YtmHomeShelf(id = "quick_picks", kind = "quick_picks", tracks = songs),
        YtmHomeShelf(id = "new_albums", kind = "albums", albums = List(6) { YtmAlbumSlim(browseId = "b$it", title = "Record $it", year = 2026) }),
    ))

    @Composable
    private fun Home(mode: HomeFeedMode, connected: Boolean = false) = HomeScreen(
        spotifyRepo = nobody, browseSections = sections, isRunning = false, errorMessage = null, onRetry = {}, onItemClick = {}, onSettingsClick = {},
        onToolsClick = {}, onDownloadsClick = {}, onNewReleasesClick = {}, onMetricsClick = {},
        feedMode = mode,
        youtube = HomeYouTube(youtube, false, false, connected, null, {}, {}, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }),
    )

    /** Only the year's recap uses it, and nobody opens it here. */
    private val nobody: SpotifyRepository by lazy {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
        unsafe.allocateInstance(SpotifyRepository::class.java) as SpotifyRepository
    }

    @Test
    fun `each way of seeing Home draws something of its own`() {
        val seen = HomeFeedMode.entries.associateWith { draw("home-${it.prefValue}", height = 2600) { Home(it) }.encodeToData()!!.bytes.contentHashCode() }
        for ((mode, picture) in seen) for ((other, its) in seen) if (mode != other) assertNotEquals(picture, its, "$mode and $other")
    }

    @Test
    fun `the first run fits a phone and a window`() {
        for ((name, width) in listOf("phone" to 720, "window" to 1600)) draw("first-run-$name", width) {
            OnboardingScreen(spotifyConnected = name == "window", spotifyBusy = false, spotifyError = null, {}, {}, {})
        }
    }
}
