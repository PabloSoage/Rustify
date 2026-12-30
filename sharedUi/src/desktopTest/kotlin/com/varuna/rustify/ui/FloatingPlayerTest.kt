package com.varuna.rustify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.platform.MemoryStore
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.theme.RustifyTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import java.awt.Dimension
import java.awt.Rectangle
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FloatingPlayerTest {
    private val room = Rectangle(0, 0, 1920, 1040)

    @Test
    fun `the corner it is in stays through every size and back`() {
        for ((right, low) in listOf(true to true, true to false, false to true, false to false)) {
            val sizes = FloatingPlayer.Size.entries.map { it.awt }
            var at = Rectangle(if (right) 1920 - sizes[0].width else 0, if (low) 1040 - sizes[0].height else 0, sizes[0].width, sizes[0].height)
            val first = Rectangle(at)
            for (new in sizes.drop(1) + sizes.first()) {
                at = FloatingPlayer.resized(at, new, room)
                assertEquals(if (right) 1920 else 0, if (right) at.x + at.width else at.x)
                assertEquals(if (low) 1040 else 0, if (low) at.y + at.height else at.y)
            }
            assertEquals(first, at)
        }
    }

    @Test
    fun `nothing of it ends outside`() {
        val now = Rectangle(900, 900, 420, 116)
        assertTrue(room.contains(FloatingPlayer.resized(now, Dimension(1000, 300), room)))
    }

    private inline fun <reified T : Any> fake(crossinline answer: (String) -> Any?): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
        InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                else -> null
            } ?: answer(method.name) ?: if (method.isDefault) InvocationHandler.invokeDefault(proxy, method, *(args ?: emptyArray())) else null
        },
    ) as T

    /** Leaves each size as a picture in `build/floating`, to be looked at. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `it is drawn at every size`() {
        val track = FullTrack(id = "t1", name = "A Song With Quite a Long Name for a Small Window", artists = listOf(SimpleArtist(name = "Somebody"), SimpleArtist(name = "Somebody Else")), durationMs = 210_000)
        val state = MutableStateFlow(AudioPlayerState(currentTrack = track, isPlaying = true, isShuffle = true, positionMs = 71_000))
        val store = MemoryStore()
        val files = AppFile(File("build/floating").apply { mkdirs() }.absolutePath)
        val platform: AppPlatform = fake { if (it == "prefs") store else if (it == "getKind") AppPlatform.Kind.DESKTOP else if (it == "getFilesDir") files else null }
        val services: AppServices = fake { null }
        val player: PlayerController = fake { if (it == "getState") state else null }
        for (size in FloatingPlayer.Size.entries) {
            val scene = ImageComposeScene(size.awt.width, size.awt.height, Density(size.scale)) {
                CompositionLocalProvider(LocalAppPlatform provides platform, LocalAppServices provides services) {
                    RustifyTheme { FloatingPlayer.Player(player, size, {}, {}, {}, WORDS) }
                }
            }
            repeat(5) { scene.render(it * 16_000_000L) }
            File("build/floating/${size.name}.png").writeBytes(scene.render(100_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
    }

    private companion object {
        val WORDS = listOf(LyricLine(60_000, "The line that went before"), LyricLine(70_000, "The line that is being sung just now, a long one"), LyricLine(75_000, "The one that comes after it"))
    }
}
