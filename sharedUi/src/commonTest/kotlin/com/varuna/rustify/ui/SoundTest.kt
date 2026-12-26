package com.varuna.rustify.ui

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class SoundTest {
    @Test
    fun aSecondIsASecondWhateverTheRate() {
        for (rate in listOf(8_000, 16_000, 44_100, 48_000)) assertEquals(32_000, Sound(ShortArray(rate), rate).at16k().size, "$rate")
    }

    @Test
    fun samplesAreLittleEndianAndAveraged() {
        assertContentEquals(byteArrayOf(0x34, 0x12, -2, -1), Sound(shortArrayOf(0x1234, -2), 16_000).at16k())
        assertContentEquals(byteArrayOf(20, 0), Sound(shortArrayOf(10, 20, 30), 48_000).at16k())
    }
}
