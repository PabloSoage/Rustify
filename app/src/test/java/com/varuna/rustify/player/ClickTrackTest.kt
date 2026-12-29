package com.varuna.rustify.player

import com.varuna.rustify.studio.Clicks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickTrackTest {
    private val clicks = Clicks(listOf(100, 600), listOf(Clicks.FIRST, Clicks.BEAT), 0.5f)

    @Test
    fun `a click sounds the same whatever the buffers it falls in`() {
        val whole = clicks.wave(0.0, 48_000, 48_000)!!
        val pieces = (0 until 48).flatMap { i -> (clicks.wave(i * 1_000 * 1000.0 / 48_000, 1_000, 48_000) ?: FloatArray(1_000)).toList() }
        whole.forEachIndexed { i, x -> assertEquals("sample $i", x, pieces[i], 1e-3f) }
        assertEquals(0f, whole[4_000])
        assertTrue(whole.slice(4_800..5_500).max() > 0.2f)
    }

    @Test
    fun `there is nothing between them`() {
        assertNull(clicks.wave(200.0, 4_800, 48_000))
        assertNull(clicks.wave(5_000.0, 4_800, 48_000))
    }
}
