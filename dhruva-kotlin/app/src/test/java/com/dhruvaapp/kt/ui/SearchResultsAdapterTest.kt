package com.dhruvaapp.kt.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchResultsAdapterTest {

    @Test
    fun `formatDistance formats sub-kilometer in meters rounded to tens`() {
        assertEquals("350 m", formatDistance(352.4))
        assertEquals("50 m", formatDistance(48.0))
        assertEquals("990 m", formatDistance(994.0))
    }

    @Test
    fun `formatDistance formats kilometers with single decimal`() {
        assertEquals("1.2 km", formatDistance(1234.0))
        assertEquals("2.3 km", formatDistance(2256.0))
        assertEquals("10.5 km", formatDistance(10500.0))
    }

    @Test
    fun `urban circuity factor turns 1600m straight line into 2_3 km road estimate`() {
        val straightLineMeters = 1600.0
        val estimatedRoadMeters = straightLineMeters * URBAN_ROAD_CIRCUITY_FACTOR
        val formatted = formatDistance(estimatedRoadMeters)
        assertEquals("2.3 km", formatted)
    }
}
