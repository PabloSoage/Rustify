package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PublicHomeTest {
    @Test
    fun aCountryWithoutAChartIsNotAskedFor() {
        for (code in listOf("ES", "US", "GB", "JP", "BR", "es")) assertTrue(PublicHome.hasChart(code), code)
        for (code in listOf("RU", "CN", "", "001")) assertFalse(PublicHome.hasChart(code), code)
    }
}
