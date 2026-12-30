package com.varuna.rustify.engine

import com.varuna.rustify.platform.MemoryStore
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FineEqualizerTest {
    @Test
    fun the_curve_passes_through_a_point_alone() {
        val at = { kind: FilterKind, hz: Float -> FineEqualizer.response(listOf(EqBand(kind, 1_000f, 6f, 0.7f)), hz) }
        assertTrue(abs(at(FilterKind.PEAK, 1_000f) - 6f) < 0.01f && abs(at(FilterKind.PEAK, 20f)) < 0.1f)
        assertTrue(abs(at(FilterKind.LOW_SHELF, 20f) - 6f) < 0.1f && abs(at(FilterKind.LOW_SHELF, 20_000f)) < 0.1f)
        assertTrue(abs(at(FilterKind.HIGH_SHELF, 20f)) < 0.1f && abs(at(FilterKind.HIGH_SHELF, 20_000f) - 6f) < 0.1f)
    }

    @Test
    fun it_takes_the_place_of_the_simple_one_only_when_it_is_on() {
        val store = MemoryStore()
        store.putBoolean(EffectsConfig.KEY_EQ_ENABLED, true)
        val own = listOf(EqBand(FilterKind.LOW_SHELF, 90f, 4f, 0.7f), EqBand(FilterKind.PEAK, 3_000f, -2.5f, 3f))
        store.putString(FineEqualizer.KEY_POINTS, FineEqualizer.written(own))
        assertEquals(StandardEqualizer.centresHz, EffectsConfig.fromSettings(store).eq.bands.map { it.freqHz })
        store.putBoolean(FineEqualizer.KEY_ON, true)
        assertEquals(own, EffectsConfig.fromSettings(store).eq.bands)
        store.putString(FineEqualizer.KEY_POINTS, "not a list")
        assertEquals(FineEqualizer.HZ, EffectsConfig.fromSettings(store).eq.bands.map { it.freqHz })
    }

    @Test
    fun every_curve_has_its_twelve() = FineEqualizer.Shape.entries.forEach { assertEquals(12, it.db.size, it.name) }
}
