package com.varuna.rustify.util

import kotlin.test.Test
import kotlin.test.assertEquals

class PicturesTest {
    @Test
    fun aNameIsOneEverySystemTakes() {
        assertEquals("AC_DC - What_ _live_.jpg", Pictures.fileName("AC/DC", "What? \"live\".", "jpg"))
        assertEquals("a_b.mp4", Pictures.fileName("", "a\\b", "mp4"))
        assertEquals("Rustify.jpg", Pictures.fileName("", " ", "jpg"))
    }

    @Test
    fun theLargestCoverIsAskedForFirst() {
        val cover = "https://i.scdn.co/image/ab67616d0000b2731234"
        assertEquals(listOf("https://i.scdn.co/image/ab67616d000082c11234", cover), Pictures.sizes(cover))
        assertEquals(listOf("https://x/y.jpg"), Pictures.sizes("https://x/y.jpg"))
    }
}
