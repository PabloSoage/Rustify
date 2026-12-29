package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongMix
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MixSetsTest {
    private val songs = listOf("a", "b", "c").map { FullTrack(id = it, name = it) }

    @Test
    fun `a set carries its mixes to whoever opens it`() {
        val mix = SongMix(170_000, 2_000, 8_000, 1.02f)
        val back = MixSet.read(MixSet(name = "Friday", songs = songs, mixes = listOf(mix, null)).write())!!
        assertEquals(listOf("a", "b", "c"), back.songs.map { it.id })
        val dir = File("build/tmp/sets").also { it.deleteRecursively(); it.mkdirs() }
        GivenMixes.keep(dir, back)
        assertEquals(mix, GivenMixes.of(songs[0], songs[1]))
        assertNull(GivenMixes.of(songs[1], songs[2]))
    }

    @Test
    fun `what is not a set is refused and a mix that makes no sense is dropped`() {
        assertNull(MixSet.read("""{"songs":[]}"""))
        assertNull(MixSet.read("not json"))
        val odd = MixSet(songs = songs, mixes = listOf(SongMix(-1, 0, 8_000, 1f), SongMix(1, 1, 8_000, 9f)))
        assertEquals(listOf(null, null), MixSet.read(odd.write())!!.mixes)
    }
}
