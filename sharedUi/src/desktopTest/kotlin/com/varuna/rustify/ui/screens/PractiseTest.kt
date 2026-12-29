package com.varuna.rustify.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsChain
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.platform.MemoryStore
import com.varuna.rustify.player.AbRepeat
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.studio.Clicks
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.Microphone
import com.varuna.rustify.ui.Sound
import com.varuna.rustify.ui.theme.RustifyTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The stand and the tuner, drawn whole and with a microphone that hears one note. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PractiseTest {
    private inline fun <reified T : Any> fake(crossinline answer: (String, Array<Any?>) -> Any?): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
        InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> T::class.simpleName
                else -> null
            } ?: answer(method.name, args ?: emptyArray()) ?: if (method.isDefault) InvocationHandler.invokeDefault(proxy, method, *(args ?: emptyArray())) else Unit
        },
    ) as T

    private val folder = File("build/tmp/practise").also { it.deleteRecursively(); it.mkdirs() }
    private val store = MemoryStore()
    private val platform: AppPlatform = fake { name, _ ->
        when (name) {
            "prefs" -> store
            "getFilesDir" -> folder
            else -> null
        }
    }
    private val ears = object : Microphone {
        var hz = 110f
        override fun hear() = flow {
            var at = 0
            while (true) {
                emit(Sound(ShortArray(800) { (sin(2 * PI * hz * (at + it) / 16_000) * 12_000).toInt().toShort() }, 16_000))
                at += 800
                delay(5)
            }
        }
    }
    private val services: AppServices = fake { name, _ -> 
        when (name) {
            "rememberMicrophone" -> ears
            "getLyrics" -> LyricsChain(store)
            "can" -> true
            else -> null
        }
    }
    private val song = FullTrack(id = "abc", name = "Practised", artists = listOf(SimpleArtist(id = "a", name = "Somebody")), durationMs = 32_000)
    private val state = MutableStateFlow(AudioPlayerState(currentTrack = song, isPlaying = true, positionMs = 4_200, durationMs = 32_000))
    private val loop = MutableStateFlow(AbRepeat())
    private val asked = mutableListOf<String>()
    private val player: PlayerController = fake { name, args ->
        when (name) {
            "getState" -> state
            "getAbRepeat" -> loop
            "can" -> true
            "setAbRepeat" -> { loop.value = AbRepeat("abc", args[0] as Long?, args[1] as Long?); Unit }
            else -> { asked += name + args.joinToString(",", "(", ")"); null }
        }
    }

    /** Four in a bar at 120, a chord a bar: Am F C G. */
    private val insight = SongInsight(
        durationMs = 32_000, bpm = 120f, key = 21, beats = (0L until 64).map { it * 500 }, meter = 4, bars = (0L until 64 step 4).map { it * 500 },
        chords = (0L until 16).map { listOf(it * 2_000, listOf(21L, 5L, 0L, 7L)[(it % 4).toInt()]) },
    )

    private fun texts(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + node.children.flatMap(::texts)

    private val language = Locale.getDefault()

    @BeforeTest
    fun inEnglish() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun asItWas() = Locale.setDefault(language)

    private fun drawn(file: String, width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit): List<String> {
        val scene = ImageComposeScene(width, height, Density(1.5f)) {
            CompositionLocalProvider(LocalAppPlatform provides platform, LocalAppServices provides services) { RustifyTheme { content() } }
        }
        repeat(40) { scene.render(it * 16_000_000L); Thread.sleep(25) }
        File("build/$file.png").writeBytes(scene.render(700_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        return scene.semanticsOwners.flatMap { texts(it.rootSemanticsNode) }.also { scene.close() }
    }

    @Test
    fun `the stand shows the bars and how to press the chord`() {
        for ((file, size) in mapOf("practise-phone" to (620 to 1300), "practise-wide" to (1800 to 1100))) {
            val said = drawn(file, size.first, size.second) { Practising(player, insight, {}, {}) }
            assertTrue(listOf("Am", "F", "C", "G").all { it in said }, "$said")
        }
        assertEquals(null, Clicks.now.value)
    }

    @Test
    fun `the tuner says the string and which way`() {
        ears.hz = 110f
        val right = drawn("tuner", 620, 1300) { TunerScreen(player) {} }
        assertTrue("A" in right && "In tune" in right, "$right")
        assertTrue(asked.any { it.startsWith("pause") })
        ears.hz = 106f
        val low = drawn("tuner-low", 620, 1300) { TunerScreen(player) {} }
        assertTrue("A" in low && "Tighten: too low" in low, "$low")
    }

    @Test
    fun `a pedal turns four bars and plays`() {
        asked.clear()
        val scene = ImageComposeScene(620, 1300, Density(1.5f)) {
            CompositionLocalProvider(LocalAppPlatform provides platform, LocalAppServices provides services) { RustifyTheme { Practising(player, insight, {}, {}) } }
        }
        repeat(5) { scene.render(it * 16_000_000L) }
        for (key in listOf(Key.PageDown, Key.PageUp, Key.Spacebar)) scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.close()
        // The third bar sounds: the seventh, and the first.
        assertEquals(listOf("seekTo(12000)", "seekTo(0)", "togglePlayPause()"), asked.filter { it.startsWith("seekTo") || it.startsWith("toggle") })
    }
}
