package com.varuna.rustify.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SleepTimerTest {
    private val levels = java.util.Collections.synchronizedList(mutableListOf<Float>())
    private val counts = mutableListOf<Int>()
    @Volatile private var paused = 0
    @Volatile private var clock = 0L

    private fun timer(fadeMs: Long = 100) =
        SleepTimer(CoroutineScope(SupervisorJob() + Dispatchers.Default), { paused++ }, { levels += it }, { counts += it }, { clock }, fadeMs)

    @Test
    fun `counting songs says which one is the last`() {
        val sleep = timer()
        sleep.setTracks(2)
        assertEquals(SleepTimer.AT_TRACK_END, sleep.until.value)
        assertFalse(sleep.trackEnded())
        assertTrue(sleep.trackEnded())
        assertNull(sleep.until.value)
        assertFalse(sleep.trackEnded(), "a timer that was used is not used again")
        assertEquals(listOf(0, 2, 1, 0), counts)
    }

    @Test
    fun `the end of this song is one song`() {
        val sleep = timer()
        sleep.setMinutes(PlayerController.SLEEP_MINUTES_TRACK_END)
        assertEquals(1, sleep.tracks.value)
    }

    @Test
    fun `the volume goes down then the music pauses and the volume is back`() = runBlocking {
        val sleep = timer()
        clock = -60_000
        sleep.setMinutes(1)
        assertEquals(0L, sleep.until.value)
        clock = 0
        sleep.setMinutes(0)
        assertNull(sleep.until.value)
        assertEquals(0, paused)
        // A minute that is nearly over by the time the wait starts.
        val quick = SleepTimer(CoroutineScope(SupervisorJob() + Dispatchers.Default), { paused++ }, { levels += it }, now = { (clock).also { clock = 59_900 } }, fadeMs = 100)
        levels.clear()
        quick.setMinutes(1)
        withTimeout(5_000) { while (quick.until.value != null) delay(5) }
        assertEquals(1, paused)
        assertEquals(1f, levels.first())
        assertEquals(1f, levels.last())
        assertTrue(levels[levels.size - 2] < 0.1f)
    }

    @Test
    fun `cancelling in the middle of the fade gives the volume back`() = runBlocking {
        val sleep = SleepTimer(CoroutineScope(SupervisorJob() + Dispatchers.Default), { paused++ }, { levels += it }, now = { (clock).also { clock = 60_000 } }, fadeMs = 2_000)
        sleep.setMinutes(1)
        withTimeout(5_000) { while (levels.size < 3) delay(5) }
        sleep.setMinutes(0)
        delay(150)
        assertEquals(1f, levels.last())
        assertEquals(0, paused)
    }
}
