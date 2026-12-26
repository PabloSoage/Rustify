package com.varuna.rustify.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The miniplayer's seek bar, 400 px wide over a song of 200 s: half a second a pixel. */
@OptIn(ExperimentalComposeUiApi::class)
class MiniSeekBarTest {
    private val seek = MiniSeek()
    private val sought = mutableListOf<Long>()
    private var opened = 0
    private var position by mutableStateOf(20_000L)
    private var duration by mutableStateOf(200_000L)
    private var now = 0L

    private val scene = ImageComposeScene(400, 14) {
        // As in the miniplayer: what is around the bar opens the player.
        Box(Modifier.fillMaxSize().clickable { opened++ }) {
            MiniSeekBar(seek, { position }, duration, { sought += it }, Modifier.fillMaxSize())
        }
    }

    @AfterTest
    fun close() = scene.close()

    private fun frame(ms: Long = 16) = scene.render((now + ms).also { now = it } * 1_000_000)

    private fun send(type: PointerEventType, x: Float, by: PointerType) {
        now += 16
        scene.sendPointerEvent(
            type, Offset(x, 6f), timeMillis = now, type = by,
            buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release),
            button = if (type == PointerEventType.Move) null else PointerButton.Primary,
        )
        frame()
    }

    /** How far the green goes, in pixels. */
    private fun green(): Int {
        val pixels = frame().toComposeImageBitmap().toPixelMap()
        return (0 until 400).count { pixels[it, 1].let { c -> c.alpha > 0.9f && c.green > 0.6f && c.red < 0.3f } }
    }

    @Test
    fun aClickJumpsThereAndDoesNotOpenThePlayer() {
        frame()
        send(PointerEventType.Press, 100f, PointerType.Mouse)
        send(PointerEventType.Release, 100f, PointerType.Mouse)
        assertEquals(listOf(50_000L), sought)
        assertEquals(0, opened)
    }

    @Test
    fun aMouseDragShowsTheTimeAndSeeksOnceOnRelease() {
        frame()
        send(PointerEventType.Press, 100f, PointerType.Mouse)
        send(PointerEventType.Move, 200f, PointerType.Mouse)
        assertEquals(100_000L, seek.dragMs)
        assertTrue(sought.isEmpty())
        send(PointerEventType.Move, 900f, PointerType.Mouse)
        send(PointerEventType.Release, 900f, PointerType.Mouse)
        assertEquals(listOf(200_000L), sought)
        assertNull(seek.dragMs)
    }

    @Test
    fun aFingersTapStillOpensThePlayer() {
        frame()
        send(PointerEventType.Press, 300f, PointerType.Touch)
        send(PointerEventType.Release, 300f, PointerType.Touch)
        assertTrue(sought.isEmpty())
        assertEquals(1, opened)
    }

    @Test
    fun aFingersDragSeeks() {
        frame()
        send(PointerEventType.Press, 100f, PointerType.Touch)
        for (x in 110..300 step 10) send(PointerEventType.Move, x.toFloat(), PointerType.Touch)
        assertEquals(150_000L, seek.dragMs)
        send(PointerEventType.Release, 300f, PointerType.Touch)
        assertEquals(listOf(150_000L), sought)
        assertEquals(0, opened)
    }

    @Test
    fun theBarStaysWhereItWasSentUntilThePlayerGetsThere() {
        frame()
        assertEquals(40, green(), "at 20 s")
        send(PointerEventType.Press, 200f, PointerType.Mouse)
        send(PointerEventType.Release, 200f, PointerType.Mouse)
        assertTrue(green() in 198..202, "the player still says 20 s")
        position = 100_200L
        repeat(3) { frame() }
        assertNull(seek.askedMs)
        position = 150_000L
        assertTrue(green() in 298..302, "follows it again")
    }

    @Test
    fun withNoLengthThereIsNowhereToGo() {
        duration = 0L
        frame()
        send(PointerEventType.Press, 100f, PointerType.Mouse)
        send(PointerEventType.Release, 100f, PointerType.Mouse)
        assertTrue(sought.isEmpty())
        assertEquals(0L, seekTargetMs(10f, 0, 200_000L))
    }
}
