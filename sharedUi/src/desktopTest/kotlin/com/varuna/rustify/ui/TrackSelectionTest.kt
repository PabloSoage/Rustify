package com.varuna.rustify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.ui.components.PlaylistHome
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.components.TrackSelection
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Choosing several songs: what a tap does then, and where what was chosen can go. */
class TrackSelectionTest {
    private fun song(id: String?) = FullTrack(
        id = id, name = "Song $id", externalUri = "", explicit = false, durationMs = 200_000, isrc = "", artists = emptyList(), album = null
    )

    @AfterTest
    fun nobodyChoosing() = TrackSelection.clear()

    @Test
    fun `songs stay in the order they were chosen`() {
        val ids = listOf("ytm:c", "4uLU6hMCjMI75M1A2tKUQC", "local:a")
        ids.forEach { TrackSelection.toggle(song(it)) }
        TrackSelection.toggle(song(null))
        assertEquals(ids, TrackSelection.tracks.map { it.id })
        ids.forEach { TrackSelection.toggle(song(it)) }
        assertFalse(TrackSelection.active)
    }

    @Test
    fun `a playlist holds the songs of one place`() {
        assertEquals(PlaylistHome.YTM, PlaylistHome.of(listOf(song("ytm:c"), song("ytm:d"))))
        assertEquals(PlaylistHome.SPOTIFY, PlaylistHome.of(song("4uLU6hMCjMI75M1A2tKUQC")))
        assertNull(PlaylistHome.of(listOf(song("ytm:c"), song("4uLU6hMCjMI75M1A2tKUQC"))))
        assertNull(PlaylistHome.of(emptyList()))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `a tap plays until songs are being chosen, and then it chooses`() {
        var played = 0
        val scene = ImageComposeScene(720, 260, Density(1.6f)) {
            Column(Modifier.background(Color(0xFF121212)).fillMaxSize()) {
                listOf("ytm:one", "ytm:two").forEachIndexed { i, id -> TrackRowItem(i + 1, song(id), null, onClick = { played++ }, onMoreClick = {}) }
            }
        }
        var clock = 0L
        fun frames() = repeat(4) { scene.render(clock.also { clock += 16_000_000 }) }
        fun tap(y: Float) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(200f, y))
            frames()
            scene.sendPointerEvent(PointerEventType.Release, Offset(200f, y))
            frames()
        }
        frames()
        tap(40f)
        assertEquals(1, played)
        TrackSelection.toggle(song("ytm:one"))
        frames()
        tap(130f)
        assertEquals(listOf<String?>("ytm:one", "ytm:two"), TrackSelection.tracks.map { it.id })
        tap(40f)
        assertEquals(listOf<String?>("ytm:two"), TrackSelection.tracks.map { it.id })
        assertEquals(1, played)
        File("build/selection.png").writeBytes(scene.render(clock).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
    }
}
