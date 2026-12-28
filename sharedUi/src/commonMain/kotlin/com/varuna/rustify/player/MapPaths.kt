package com.varuna.rustify.player

import com.varuna.rustify.bridge.MapSong
import kotlin.math.hypot

/** Ways to hear the map: around a place, or along a line. The map is 1 by 1. */
object MapPaths {
    /** How far from the line a song can be. */
    private const val BESIDE = 0.06f

    fun nearest(songs: List<MapSong>, x: Float, y: Float): MapSong? = songs.minByOrNull { hypot(it.x - x, it.y - y) }

    /** The [most] songs closest to the place, the closest first. */
    fun around(songs: List<MapSong>, x: Float, y: Float, most: Int): List<MapSong> =
        songs.sortedBy { hypot(it.x - x, it.y - y) }.take(most)

    /** The songs beside the line, in the order it passes them; [most] of them spread all along it. */
    fun along(songs: List<MapSong>, line: List<Pair<Float, Float>>, most: Int): List<MapSong> {
        val lengths = line.zipWithNext { a, b -> hypot(b.first - a.first, b.second - a.second) }
        val whole = lengths.sum()
        if (whole <= 0f) return line.firstOrNull()?.let { around(songs, it.first, it.second, most) }.orEmpty()
        val left = songs.toMutableList()
        val out = mutableListOf<MapSong>()
        var part = 0
        var before = 0f
        for (i in 0 until most) {
            val at = whole * i / (most - 1).coerceAtLeast(1)
            while (part < lengths.lastIndex && before + lengths[part] < at) before += lengths[part++]
            val t = if (lengths[part] > 0f) ((at - before) / lengths[part]).coerceIn(0f, 1f) else 0f
            val (a, b) = line[part] to line[part + 1]
            val x = a.first + (b.first - a.first) * t
            val y = a.second + (b.second - a.second) * t
            val song = nearest(left, x, y) ?: break
            if (hypot(song.x - x, song.y - y) > BESIDE) continue
            left -= song
            out += song
        }
        return out
    }
}
