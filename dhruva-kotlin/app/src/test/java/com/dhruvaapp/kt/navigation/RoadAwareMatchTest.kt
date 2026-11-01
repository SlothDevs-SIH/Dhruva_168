package com.dhruvaapp.kt.navigation

import com.dhruvaapp.kt.tracking.roadAlignedHeadingDeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 2026-09-27 Katraj drive: driving south on NH48 at ~50 km/h with GPS
 * lost, the dead-reckoned position drifted a few tens of metres sideways and
 * the icon was snapped onto lanes beside the highway.
 */
class RoadAwareMatchTest {

    // ~0.00001 deg lat = 1.1 m. Roads run north-south along lon 73.8600.
    private val lat0 = 18.4500
    private fun ns(lon: Double, cls: RoadClass) =
        RoadLine(listOf(lon to lat0 - 0.01, lon to lat0 + 0.01), cls)

    private val highway = ns(73.8600, RoadClass.TRUNK)
    private val serviceLane = ns(73.8606, RoadClass.SERVICE) // ~63 m east
    private val gully = RoadLine(listOf(73.8595 to lat0, 73.8625 to lat0), RoadClass.MINOR) // east-west, crosses

    private val deadReckoning = MatchContext(speedMs = 14.0, headingDeg = 180.0, searchRadiusM = 150.0, positionSigmaM = 60.0)

    @Test
    fun `drifted towards a service lane, still matched to the highway`() {
        // Estimate 55 m east of NH48, only 8 m from the service lane.
        val drifted = LatLon(lat0 + 0.0003, 73.86052)
        val m = HmmMapMatcher().matchRoad(drifted, listOf(highway, serviceLane), deadReckoning)
        assertNotNull(m)
        assertEquals(RoadClass.TRUNK, m!!.roadClass)
    }

    @Test
    fun `a crossing gully is not taken while driving along the highway`() {
        val nearCrossing = LatLon(lat0 + 0.00005, 73.8604) // 5 m from the gully, 42 m from NH48
        val m = HmmMapMatcher().matchRoad(nearCrossing, listOf(highway, gully), deadReckoning)
        assertEquals(RoadClass.TRUNK, m!!.roadClass)
    }

    @Test
    fun `footpaths are never candidates at driving speed`() {
        val path = ns(73.86005, RoadClass.PATH)
        val onPath = LatLon(lat0, 73.86005)
        val m = HmmMapMatcher().matchRoad(onPath, listOf(path), deadReckoning)
        assertNull(m)
    }

    @Test
    fun `walking pace keeps the old behaviour - nearest road wins`() {
        val slow = MatchContext(speedMs = 1.0, headingDeg = 90.0)
        val m = HmmMapMatcher().matchRoad(LatLon(lat0 + 0.0003, 73.86058), listOf(highway, serviceLane), slow)
        assertEquals(RoadClass.SERVICE, m!!.roadClass)
    }

    @Test
    fun `road class weight grows with speed`() {
        assertEquals(0.0, roadClassLogPrior(RoadClass.SERVICE, 2.0), 1e-9)
        assertTrue(roadClassLogPrior(RoadClass.SERVICE, 14.0) < roadClassLogPrior(RoadClass.PRIMARY, 14.0))
        assertEquals(0.0, roadClassLogPrior(RoadClass.MOTORWAY, 30.0), 1e-9)
    }

    @Test
    fun `heading agreement treats roads as two-way`() {
        assertEquals(0.0, headingToRoadDeg(180.0, 0.0), 1e-9)
        assertEquals(90.0, headingToRoadDeg(180.0, 90.0), 1e-9)
        assertEquals(10.0, headingToRoadDeg(355.0, 185.0), 1e-9)
    }

    @Test
    fun `heading pull goes to the road direction nearest the vehicle`() {
        assertEquals(180.0, roadAlignedHeadingDeg(170.0, 0.0), 1e-9)
        assertEquals(0.0, roadAlignedHeadingDeg(350.0, 180.0), 1e-9)
    }

    @Test
    fun `road correction is sideways only - never pulls the vehicle back along the road`() {
        // Road runs north (bearing 0). Estimate 8 m east of it: pull 8 m west.
        val (cx, cy) = com.dhruvaapp.kt.tracking.crossTrackOffsetM(-8.0, 0.0, 0.0)!!
        assertEquals(-8.0, cx, 1e-9)
        assertEquals(0.0, cy, 1e-9)
        // Matched point 30 m behind (end of a road piece): no correction at all.
        assertNull(com.dhruvaapp.kt.tracking.crossTrackOffsetM(-2.0, -30.0, 0.0))
        // Small along-road part is dropped, sideways part kept (road east-west).
        val (ex, ey) = com.dhruvaapp.kt.tracking.crossTrackOffsetM(3.0, 6.0, 90.0)!!
        assertEquals(0.0, ex, 1e-9)
        assertEquals(6.0, ey, 1e-9)
    }

    @Test
    fun `tile classes map to road classes`() {
        assertEquals(RoadClass.MOTORWAY, RoadClass.fromTileClass("motorway"))
        assertEquals(RoadClass.PATH, RoadClass.fromTileClass("path"))
        assertEquals(RoadClass.UNKNOWN, RoadClass.fromTileClass(null))
    }
}
