package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals

class ThumbnailTest {
    @Test
    fun aCoverIsAskedForLarge() {
        assertEquals("https://lh3.googleusercontent.com/x=w720-h720-l90-rj", maximiseThumbnail("https://lh3.googleusercontent.com/x=w120-h120-l90-rj"))
        assertEquals("", maximiseThumbnail(""))
    }

    @Test
    fun anOldVideosPictureIsNotChangedForOneThatDoesNotExist() {
        val url = "https://i.ytimg.com/vi/azdwsXLmrHE/hqdefault.jpg?sqp=-oay&rs=AMzJ"
        assertEquals(url, maximiseThumbnail(url))
    }
}
