package com.varuna.rustify.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.varuna.rustify.bridge.SoundsMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** From where the map is seen: the place in the middle of the window, how close, and how much it is turned. */
internal data class MapEye(
    val x: Float = 0.5f, val y: Float = 0.5f, val z: Float = 0.5f, val scale: Float = 1f, val yaw: Float = 0f, val pitch: Float = 0f,
) {
    fun towards(to: MapEye, t: Float): MapEye {
        fun mix(a: Float, b: Float) = a + (b - a) * t
        // Twice as close takes as long from near as from far.
        return MapEye(mix(x, to.x), mix(y, to.y), mix(z, to.z), scale * (to.scale / scale).pow(t), mix(yaw, to.yaw), mix(pitch, to.pitch))
    }
}

/**
 * A song in the middle and those that go with it around: the nearer, the more alike; and beyond each, those that go with that one.
 * [slot] says which of the [songs] each of the map's is, or -1; [places] are three numbers each, 1 being the window's edge.
 */
internal class Constellation(val songs: IntArray, val slot: IntArray, val places: FloatArray, val lines: List<Line>) {
    class Line(val from: Int, val to: Int, val mixes: Boolean, val first: Boolean)

    companion object {
        private const val BEYOND = 3

        fun of(map: SoundsMap, middle: Int): Constellation {
            val songs = mutableListOf(middle)
            val places = mutableListOf(0f, 0f, 0f)
            val lines = mutableListOf<Line>()
            val slot = IntArray(map.songs.size) { -1 }
            slot[middle] = 0
            fun put(song: Int, angle: Double, far: Double) {
                slot[song] = songs.size
                songs += song
                places += listOf((cos(angle) * far).toFloat(), (sin(angle) * far).toFloat(), (0.45 * far * sin(angle * 3)).toFloat())
            }
            val near = map.songs[middle].near
            val apart = 2 * PI / near.size.coerceAtLeast(1)
            near.forEachIndexed { rank, song ->
                put(song, apart * rank - PI / 2, 0.49 + 0.1 * rank / near.size)
                lines += Line(middle, song, song in map.songs[middle].mixes, first = true)
            }
            near.forEachIndexed { rank, song ->
                val beyond = map.songs[song].near.filter { slot[it] < 0 }.take(BEYOND)
                beyond.forEachIndexed { i, other ->
                    put(other, apart * (rank + (i - (beyond.size - 1) / 2.0) / BEYOND) - PI / 2, if (i % 2 == 0) 0.88 else 0.97)
                    lines += Line(song, other, other in map.songs[song].mixes, first = false)
                }
                near.drop(rank + 1).filter { it in map.songs[song].near }.forEach { lines += Line(song, it, it in map.songs[song].mixes, first = false) }
            }
            return Constellation(songs.toIntArray(), slot, places.toFloatArray(), lines)
        }
    }
}

/** Where everything on the map is drawn, from above or turned around, and on its way from one to the other. */
internal class SoundsScene(val map: SoundsMap) {
    private val count = map.songs.size
    private val flat = FloatArray(count * 3).also { all -> map.songs.forEachIndexed { i, s -> all[i * 3] = s.x; all[i * 3 + 1] = s.y; all[i * 3 + 2] = 0.5f } }
    private val deep = FloatArray(count * 3).also { all -> map.songs.forEachIndexed { i, s -> for (k in 0..2) all[i * 3 + k] = s.deep.getOrElse(k) { 0.5f } } }

    var size by mutableStateOf(IntSize(1, 1))
    var eye by mutableStateOf(MapEye())
        private set

    /** 0 from above, 1 to turn around. */
    var depth by mutableFloatStateOf(0f)
        private set

    /** The region one is in; the others are dimmed. */
    var open by mutableStateOf<Int?>(null)
    var around by mutableStateOf<Constellation?>(null)
        private set
    private var before: Constellation? = null
    private var turn by mutableFloatStateOf(1f)

    val side get() = min(size.width, size.height).toFloat().coerceAtLeast(1f)

    /** How many pixels there are from one song to the next. */
    val spacing get() = gap(depth) * eye.scale * side

    private fun gap(depth: Float) = map.gap[0] + (map.gap[1] - map.gap[0]) * depth

    /** As close as one may get, so that [widest] pixels are between songs. */
    fun closest(widest: Float) = max(4f, widest / (gap(depth) * side))

    fun room(i: Int): Float = map.songs[i].room.let { it[0] + (it[1] - it[0]) * depth }

    private var turned: MapEye? = null
    private var turnedDepth = -1f
    private var cosYaw = 1f
    private var sinYaw = 0f
    private var cosPitch = 1f
    private var sinPitch = 0f

    private fun turn() {
        if (turned === eye && turnedDepth == depth) return
        turned = eye
        turnedDepth = depth
        cosYaw = cos(eye.yaw * depth)
        sinYaw = sin(eye.yaw * depth)
        cosPitch = cos(eye.pitch * depth)
        sinPitch = sin(eye.pitch * depth)
    }

    /** In [out]: where in the window ([X], [Y]), how large it looks ([NEAR], less when far) and how solid ([SOLID]). */
    fun put(i: Int, out: FloatArray) {
        turn()
        val t = turn
        one(around, i, out)
        if (t >= 1f || before === around) return
        val (x, y, near) = out
        val solid = out[SOLID]
        one(before, i, out)
        out[X] += (x - out[X]) * t
        out[Y] += (y - out[Y]) * t
        out[NEAR] += (near - out[NEAR]) * t
        out[SOLID] += (solid - out[SOLID]) * t
    }

    private fun one(within: Constellation?, i: Int, out: FloatArray) {
        val slot = within?.slot?.get(i) ?: -1
        if (within != null && slot >= 0) {
            seen(within.places[slot * 3], within.places[slot * 3 + 1], within.places[slot * 3 + 2] * depth, out)
            // The window is seldom square: the circle takes some of what there is to spare.
            val wide = min(size.width.toFloat(), side * SPREAD) / 2 * EDGE
            val high = min(size.height.toFloat(), side * SPREAD) / 2 * EDGE
            out[X] = size.width / 2f + out[X] * out[NEAR] * wide
            out[Y] = size.height / 2f + out[Y] * out[NEAR] * high
            out[SOLID] = 1f
            return
        }
        val at = i * 3
        world(flat[at], flat[at + 1], flat[at + 2], deep[at], deep[at + 1], deep[at + 2], out)
        val open = open
        out[SOLID] = when {
            within != null -> 0.05f
            open != null && map.songs[i].region != open -> 1f - 0.8f * closeness()
            else -> 1f
        }
    }

    private fun world(fx: Float, fy: Float, fz: Float, dx: Float, dy: Float, dz: Float, out: FloatArray) {
        val eye = eye
        seen(fx + (dx - fx) * depth - eye.x, fy + (dy - fy) * depth - eye.y, fz + (dz - fz) * depth - eye.z, out)
        val wide = side * eye.scale * out[NEAR]
        out[X] = size.width / 2f + out[X] * wide
        out[Y] = size.height / 2f + out[Y] * wide
    }

    private fun seen(x: Float, y: Float, z: Float, out: FloatArray) {
        val aside = x * cosYaw + z * sinYaw
        val away = z * cosYaw - x * sinYaw
        out[X] = aside
        out[Y] = y * cosPitch - away * sinPitch
        out[NEAR] = 1f / (1f + 0.6f * depth * (y * sinPitch + away * cosPitch))
    }

    /** The middle of region [r], as [put]. */
    fun putRegion(r: Int, out: FloatArray) {
        turn()
        val region = map.regions[r]
        world(region.at[0], region.at[1], 0.5f, region.deep[0], region.deep[1], region.deep[2], out)
    }

    /** 0 seeing it all, 1 when one is close enough to tell the songs. */
    fun closeness(): Float = ((eye.scale - 1.1f) / 0.4f).coerceIn(0f, 1f)

    /** The place on the flat map that is at [at] in the window. */
    fun placeOf(at: Offset): Pair<Float, Float> =
        eye.x + (at.x - size.width / 2f) / (side * eye.scale) to eye.y + (at.y - size.height / 2f) / (side * eye.scale)

    fun windowOf(x: Float, y: Float) = Offset((x - eye.x) * side * eye.scale + size.width / 2f, (y - eye.y) * side * eye.scale + size.height / 2f)

    /** The song drawn closest to [at], no further than [within] pixels; of a constellation, only its songs. */
    fun songAt(at: Offset, within: Float): Int? {
        val out = FloatArray(4)
        var best: Int? = null
        var far = within
        fun look(i: Int) {
            put(i, out)
            val d = hypot(out[X] - at.x, out[Y] - at.y)
            if (d < far) { far = d; best = i }
        }
        around?.songs?.forEach(::look) ?: repeat(count, ::look)
        return best
    }

    fun move(by: Offset, zoom: Float, at: Offset, widest: Float) {
        val to = (eye.scale * zoom).coerceIn(1f, closest(widest))
        eye = if (depth > 0.5f) eye.copy(scale = to, yaw = eye.yaw - by.x / side * 3f, pitch = (eye.pitch + by.y / side * 3f).coerceIn(-1.4f, 1.4f))
        else {
            // What is under the finger stays under it.
            val (x, y) = placeOf(at)
            val middle = Offset(size.width / 2f, size.height / 2f)
            val nextX = x - (at.x + by.x - middle.x) / (side * to)
            val nextY = y - (at.y + by.y - middle.y) / (side * to)
            val loose = 0.5f - 0.5f / to
            eye.copy(x = nextX.coerceIn(0.5f - loose, 0.5f + loose), y = nextY.coerceIn(0.5f - loose, 0.5f + loose), scale = to)
        }
    }

    fun spin(by: Float) { eye = eye.copy(yaw = eye.yaw + by) }

    /** Region [r] filling the window; without one, the whole map. */
    fun eyeOn(r: Int?, deep: Boolean, widest: Float): MapEye {
        val turned = if (deep && eye.pitch == 0f) eye.copy(yaw = 0.5f, pitch = 0.35f) else eye
        if (r == null) return turned.copy(x = 0.5f, y = 0.5f, z = 0.5f, scale = 1f)
        val region = map.regions[r]
        val (x, y, z) = if (deep) region.deep else region.at + 0.5f
        val far = map.songs.filter { it.region == r }.maxOfOrNull {
            if (deep) hypot(hypot(it.deep[0] - x, it.deep[1] - y), it.deep[2] - z) else hypot(it.x - x, it.y - y)
        } ?: 0.5f
        return turned.copy(x = x, y = y, z = z, scale = (0.48f / (far + 0.6f * map.gap[if (deep) 1 else 0])).coerceIn(1.6f, closest(widest)))
    }

    suspend fun fly(to: MapEye, deep: Boolean = depth > 0.5f) {
        val from = eye
        val depthFrom = depth
        val depthTo = if (deep) 1f else 0f
        animate(0f, 1f, animationSpec = tween(650, easing = FastOutSlowInEasing)) { t, _ ->
            eye = from.towards(to, t)
            depth = depthFrom + (depthTo - depthFrom) * t
        }
    }

    /** The songs around [song] come to it, or go back to their places when there is none. */
    suspend fun gather(song: Int?) {
        val next = song?.let { Constellation.of(map, it) }
        before = around
        turn = 0f
        around = next
        animate(0f, 1f, animationSpec = tween(700, easing = FastOutSlowInEasing)) { t, _ -> turn = t }
        before = null
    }

    companion object {
        const val X = 0
        const val Y = 1
        const val NEAR = 2
        const val SOLID = 3
        private const val EDGE = 0.92f
        private const val SPREAD = 1.7f
    }
}
