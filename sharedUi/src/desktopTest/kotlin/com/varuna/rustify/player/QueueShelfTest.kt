package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

class QueueShelfTest {
    private val dir = java.nio.file.Files.createTempDirectory("shelf").toFile()
    private var at = 5L
    private val played = mutableListOf<SavedQueues.SavedQueue>()
    private fun queue(name: String) = SavedQueues.SavedQueue(name, listOf(FullTrack(id = name, name = name)), positionMs = at)
    private fun shelf() = QueueShelf(CoroutineScope(SupervisorJob() + Dispatchers.Default), dir, ::queue) { played += it }
    private suspend fun until(what: () -> Boolean) = withTimeout(5_000) { while (!what()) delay(5) }

    @Test
    fun `saving before the list was read keeps the ones there were`() = runBlocking {
        SavedQueues.store(dir, listOf(queue("Old")))
        val shelf = shelf()
        shelf.save("New", "Queue")
        until { shelf.active.value == "New" && shelf.queues.value.size == 2 }
        assertEquals(listOf("New", "Old"), SavedQueues.load(dir).map { it.name })
    }

    @Test
    fun `the one being left keeps where it got to`() = runBlocking {
        SavedQueues.store(dir, listOf(queue("A"), queue("B")))
        val shelf = shelf()
        shelf.switchTo("a")
        until { shelf.active.value == "A" && played.size == 1 }
        at = 99
        shelf.switchTo("B")
        until { played.size == 2 }
        assertEquals(99, SavedQueues.load(dir).first { it.name == "A" }.positionMs)
        shelf.delete("B")
        until { shelf.active.value == null }
        assertEquals(listOf("A"), SavedQueues.load(dir).map { it.name })
    }
}
