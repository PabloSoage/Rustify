package com.varuna.rustify

import com.varuna.rustify.travel.CountryPlaces
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CountryPlacesTest {
    @Test
    fun every_place_is_on_the_map() {
        assertTrue(CountryPlaces.codes.size > 230)
        CountryPlaces.codes.forEach { code ->
            val at = assertNotNull(CountryPlaces.of(code))
            assertTrue(at.lat in -85.0..85.0 && at.lon in -180.0..180.0, code)
            assertEquals(2, code.length, code)
        }
    }

    @Test
    fun they_are_where_they_should_be() {
        assertEquals(40.0, CountryPlaces.of("es")!!.lat)
        assertTrue(CountryPlaces.of("AU")!!.lat < 0 && CountryPlaces.of("BR")!!.lon < 0 && CountryPlaces.of("JP")!!.lon > 130)
        assertNull(CountryPlaces.of("XW"))
    }
}
