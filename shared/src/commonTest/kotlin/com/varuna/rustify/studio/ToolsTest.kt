package com.varuna.rustify.studio

import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.engine.EarFilter
import com.varuna.rustify.engine.Hearing
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolsTest {
    @Test
    fun every_beat_falls_in_its_own_band() = BrainWave.entries.forEach { assertEquals(it, BrainWave.of(it.beatHz)) }

    @Test
    fun ears_alike_need_nothing_and_a_worse_one_gets_the_most() {
        val usual = listOf(-51f, -58f, -60f, -64f, -68f, -50f)
        assertNull(Hearing.read(Hearing.write(Hearing.gains(usual, usual))))
        val worse = usual.mapIndexed { i, x -> if (i == 4) x + 16 else x }
        val gains = assertNotNull(Hearing.read(Hearing.write(Hearing.gains(usual, worse))))
        assertEquals(0f, gains[1][4])
        assertTrue(gains[0].all { it == -8f } && gains[1][0] == -8f, "$gains")
    }

    @Test
    fun the_softest_that_is_heard_is_found() {
        for (threshold in listOf(-72f, -35f, -12f)) {
            val steps = Hearing.Steps()
            var asked = 0
            while (steps.found == null) { steps.answer(steps.level >= threshold); asked++ }
            assertTrue(abs(steps.found!! - threshold) < 5f && asked < 20, "$threshold ${steps.found} $asked")
        }
        val deaf = Hearing.Steps()
        while (deaf.found == null) deaf.answer(false)
        assertEquals(Hearing.Steps.LOUDEST, deaf.found)
    }

    @Test
    fun an_ear_is_corrected_at_its_pitch_alone() {
        val filter = EarFilter(listOf(List(6) { 0f }, listOf(0f, 0f, 0f, 0f, 6f, 0f)), 48_000)
        val samples = FloatArray(96_000) { (sin(it / 2 * 4_000.0 / 48_000 * 2 * PI) * 0.25).toFloat() }
        filter.process(samples)
        fun peak(ear: Int) = (48_000 + ear until 96_000 step 2).maxOf { abs(samples[it]) }
        assertTrue(abs(peak(0) - 0.25f) < 0.005f && abs(peak(1) - 0.499f) < 0.01f, "${peak(0)} ${peak(1)}")
    }

    @Test
    fun twelve_of_sixteen_is_seldom_luck() {
        assertEquals(1.0, Abx.byChance(0, 16), 1e-9)
        assertEquals(0.0384, Abx.byChance(12, 16), 0.0001)
        assertEquals(0.5, Abx.byChance(1, 1), 1e-9)
    }

    @Test
    fun a_song_gives_its_words_and_gaps() {
        val lines = listOf(LyricLine(0, "Je ne regrette rien"), LyricLine(1, "Non, rien de rien"), LyricLine(2, "l'amour"))
        val words = Study.words(lines)
        assertEquals("rien" to 3, words.first().let { it.word to it.times })
        assertTrue(words.any { it.word == "l'amour" })
        val (shown, hidden) = assertNotNull(Study.gap(lines[0].text, 1))
        assertEquals(lines[0].text, shown.replace(Regex("_+"), hidden))
        assertTrue(Study.right(" RIEN ", "rien"))
        assertNull(Study.gap("a b", 0))
        assertEquals("\"rien\"\t\"nothing\"\t\"Je ne regrette rien\"\t\"Non\"", Study.anki("Non", listOf(words.first() to "nothing")).lines()[3])
        assertTrue(!Study.canSplit(listOf(LyricLine(0, "夜に駆ける"))) && Study.canSplit(lines))
    }

    @Test
    fun a_concert_is_a_calendars_event() {
        val file = Ics.of(listOf(Ics.Show("Muse, live", "Coliseum; A Coruña", "2027-03-04T21:30:00+01:00"), Ics.Show("x".repeat(90), "", "2027-05-01"), Ics.Show("?", "", "soon")), "20270101T000000Z")
        assertTrue("DTSTART:20270304T213000\r\n" in file && "SUMMARY:Muse\\, live\r\n" in file && "LOCATION:Coliseum\\; A Coruña\r\n" in file)
        assertTrue("DTSTART;VALUE=DATE:20270501\r\n" in file)
        assertEquals(2, Regex("BEGIN:VEVENT").findAll(file).count())
        assertTrue(file.lines().all { it.encodeToByteArray().size <= 76 })
    }
}
