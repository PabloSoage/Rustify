package com.varuna.rustify.devices

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.player.PlaybackContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeviceModelsTest {
    private fun track(id: String) = FullTrack(id = id, name = id)

    @Test
    fun a_session_keeps_its_song_when_files_of_the_device_stay_behind() {
        val queue = listOf(track("a"), track("local:content://x/1"), track("b"), track("spotify:local:x:y:z:10"), track("ytm:v"))
        val s = HandedSession.of(queue, 2, 5_000, true, 1_000, PlaybackContext("album:1", "One"))!!
        assertEquals(listOf<String?>("a", "b", "ytm:v"), s.tracks.map { it.id })
        assertEquals("b", s.tracks[s.index].id)
        assertEquals("album:1", s.context()?.id)
        assertEquals(7_000, s.startAt(3_000))
        assertNull(HandedSession.of(queue, 1, 0, true, 0, null), "the song playing is a file here")
        assertNull(HandedSession.of(emptyList(), 0, 0, false, 0, null))
    }

    @Test
    fun a_long_queue_goes_with_the_song_in_it() {
        val queue = (0 until 3_000).map { track("t$it") }
        val s = HandedSession.of(queue, 2_000, 0, false, 0, null)!!
        assertEquals("t2000", s.tracks[s.index].id)
        assertEquals(501, s.tracks.size)
    }

    @Test
    fun a_position_moves_only_while_playing_and_never_past_the_end() {
        val d = DeviceStatus(id = "x", playing = true, positionMs = 10_000, durationMs = 60_000, atMs = 100_000)
        assertEquals(15_000, d.positionAt(105_000))
        assertEquals(60_000, d.positionAt(900_000))
        assertEquals(10_000, d.positionAt(50_000), "a clock behind")
        assertEquals(10_000, d.copy(playing = false).positionAt(105_000))
    }

    private fun member(id: String, host: Boolean = false, playing: Boolean = true, shared: Boolean = true, code: String = "AAAA-BBBB") =
        DeviceStatus(id = id, playing = playing, room = DeviceStatus.Room(code, host, shared))

    @Test
    fun exactly_one_carries_the_room_on() {
        val a = member("a", playing = false)
        val b = member("b")
        val c = member("c", code = "aaaabbbb")
        val moves = listOf(a, b, c).associate { me -> me.id to RoomKeeping.move(me, listOf(a, b, c).filter { it.id != me.id }) }
        assertEquals(mapOf("a" to RoomKeeping.Move.NOTHING, "b" to RoomKeeping.Move.TAKE_OVER, "c" to RoomKeeping.Move.NOTHING), moves)
    }

    @Test
    fun a_room_with_a_host_or_of_friends_is_left_alone_and_two_hosts_become_one() {
        assertEquals(RoomKeeping.Move.NOTHING, RoomKeeping.move(member("a"), listOf(member("b", host = true))))
        assertEquals(RoomKeeping.Move.NOTHING, RoomKeeping.move(member("a", shared = false), emptyList()))
        assertEquals(RoomKeeping.Move.STEP_DOWN, RoomKeeping.move(member("b", host = true), listOf(member("a", host = true))))
        assertEquals(RoomKeeping.Move.NOTHING, RoomKeeping.move(member("a", host = true), listOf(member("b", host = true))))
    }
}
