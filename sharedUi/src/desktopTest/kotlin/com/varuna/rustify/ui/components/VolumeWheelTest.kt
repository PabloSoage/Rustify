package com.varuna.rustify.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.varuna.rustify.platform.MemoryStore
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.theme.Look
import com.varuna.rustify.ui.theme.RustifyTheme
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalComposeUiApi::class)
class VolumeWheelTest {
    private inline fun <reified T : Any> fake(crossinline answer: (String, Array<Any?>) -> Any?): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
        InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                else -> null
            } ?: answer(method.name, args ?: emptyArray()) ?: if (method.isDefault) InvocationHandler.invokeDefault(proxy, method, *(args ?: emptyArray())) else null
        },
    ) as T

    private val store = MemoryStore()
    private val platform: AppPlatform = fake { name, _ -> if (name == "prefs") store else if (name == "getKind") AppPlatform.Kind.DESKTOP else null }
    private val services: AppServices = fake { _, _ -> null }

    @Test
    fun `the wheel over the volume turns it up and down`() {
        val volume = MutableStateFlow(0.5f)
        val player: PlayerController = fake { name, args ->
            when (name) {
                "getVolume" -> volume
                "setVolume" -> { volume.value = args[0] as Float; Unit }
                else -> null
            }
        }
        val scene = ImageComposeScene(300, 60, Density(1f)) {
            CompositionLocalProvider(LocalAppPlatform provides platform, LocalAppServices provides services) { RustifyTheme { VolumeControl(player) } }
        }
        fun turn(y: Float) {
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(20f, 20f), scrollDelta = Offset(0f, y))
            scene.render()
        }
        scene.render()
        turn(-1f)
        assertEquals(0.55f, volume.value, 0.001f)
        repeat(3) { turn(1f) }
        assertEquals(0.40f, volume.value, 0.001f)
        repeat(20) { turn(1f) }
        assertEquals(0f, volume.value)
        scene.close()
    }

    @Test
    fun `everything is as big as was asked and stays so`() {
        var seen = 0f
        val scene = ImageComposeScene(100, 100, Density(2f)) {
            CompositionLocalProvider(LocalAppPlatform provides platform, LocalAppServices provides services) {
                RustifyTheme { val now = LocalDensity.current.density; SideEffect { seen = now } }
            }
        }
        scene.render()
        assertEquals(2f, seen)
        Look.setSize(store, 125)
        Thread.sleep(50)
        scene.render(50_000_000)
        assertEquals(2.5f, seen)
        Look.setSize(store, 900)
        Look.load(store, null)
        assertEquals(150, Look.size)
        Look.setSize(store, 100)
        scene.close()
    }
}
