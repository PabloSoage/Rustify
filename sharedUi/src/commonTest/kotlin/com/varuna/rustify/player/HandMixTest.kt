package com.varuna.rustify.player

import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongMix
import kotlin.test.Test
import kotlin.test.assertEquals

class HandMixTest {
    private val start = HandMix.of(SongMix(170_000, 2_000, 8_000, 1f), 180_000, 200_000)

    @Test
    fun `it is always one that can be played`() {
        assertEquals(172_000, start.leaveAt(500_000).mix.outMs, "there has to be sound to the end of it")
        assertEquals(0, start.leaveAt(-5).mix.outMs)
        assertEquals(184_000, start.enterAt(500_000).mix.inMs, "and song left after it")
        val long = start.lasting(20_000).mix
        assertEquals(20_000 to 160_000L, long.lengthMs.toInt() to long.outMs, "longer, it starts sooner")
        assertEquals(500, start.lasting(0).mix.lengthMs)
        assertEquals(10_000, HandMix.of(null, 30_000, 30_000).lasting(30_000).mix.lengthMs, "short songs are not all transition")
        assertEquals(163_600, start.atRate(2.05f).mix.outMs, "played faster it uses up more song")
    }

    @Test
    fun `it goes from beat to beat where they are known`() {
        val heard = SongInsight(beats = listOf(169_500, 170_000, 170_500, 171_000))
        assertEquals(170_500, start.leaveBeat(heard, 1).mix.outMs)
        assertEquals(169_500, start.leaveBeat(heard, -1).mix.outMs)
        assertEquals(170_100, start.leaveBeat(null, 1).mix.outMs)
        assertEquals(170_500, HandMix.onBeat(170_290, heard))
        assertEquals(20, HandMix.onBeat(20, heard), "none near")
    }
}
