package com.varuna.rustify.mcp

import kotlin.test.Test
import kotlin.test.assertEquals

class SpokenTest {
    @Test
    fun aWordIsAButtonAndASentenceASong() {
        val said = mapOf(
            "Siguiente." to "next", "Next!" to "next", "zurück" to "previous", "Pausa" to "pause", "下一首" to "next", "me gusta" to "like",
            "Pon Despacito" to "play despacito", "ponme la canción Fix You" to "play fix you", "stop in the name of love" to "play stop in the name of love",
            "Play playlist Gym" to "playlist gym", "pon mi lista de correr" to "playlist de correr", "播放稻香" to "play 稻香", "夜に駆けるを再生して" to "play 夜に駆ける",
            "Bohemian Rhapsody" to "play bohemian rhapsody", "playa del inglés" to "play playa del inglés",
        )
        for ((words, order) in said) assertEquals(order, Spoken.order(words).joinToString(" "), words)
    }
}
