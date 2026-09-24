package com.dhruvaapp.kt.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JUnit port of the pure-math scenarios in routing.test.ts's
 * `routeHeadingNear` describe block — this is what Track A's Tier-3
 * gyro-less fallback calls, so its compass-bearing convention (0=North,
 * clockwise) needs to be verified, not just trusted by inspection.
 * Network-dependent tests (Nominatim/Overpass/OSRM mocking) are not
 * ported here — lower priority per the migration plan, and would need
 * MockWebServer infra this pass doesn't have time for.
 */
class RoutingTest {

    @Test
    fun `returns null with fewer than 2 route coordinates`() {
        assertNull(routeHeadingNear(LatLon(19.0, 73.0), emptyList()))
    }

    @Test
    fun `a due-east segment reports a 90 degree compass bearing`() {
        val route = listOf(73.0 to 19.0, 73.001 to 19.0) // same lat, increasing lon = east
        val result = routeHeadingNear(LatLon(19.0, 73.0005), route)
        assertTrue(result != null)
        assertEquals(90.0, result!!.headingDeg, 1.0)
    }

    @Test
    fun `a due-north segment reports a 0 degree compass bearing`() {
        val route = listOf(73.0 to 19.0, 73.0 to 19.001) // same lon, increasing lat = north
        val result = routeHeadingNear(LatLon(19.0005, 73.0), route)
        assertTrue(result != null)
        assertEquals(0.0, result!!.headingDeg, 1.0)
    }

    @Test
    fun `a due-south segment reports a 180 degree compass bearing`() {
        val route = listOf(73.0 to 19.001, 73.0 to 19.0) // decreasing lat = south
        val result = routeHeadingNear(LatLon(19.0005, 73.0), route)
        assertTrue(result != null)
        assertEquals(180.0, result!!.headingDeg, 1.0)
    }

    @Test
    fun `returns null when farther than maxSnapDistanceM from every segment`() {
        val route = listOf(73.0 to 19.0, 73.001 to 19.0)
        assertNull(routeHeadingNear(LatLon(25.0, 80.0), route, 35.0))
    }

    @Test
    fun `uses a stale hint window then falls back to a full-route search`() {
        val route = (0 until 40).map { i -> (73.0 + i * 0.0001) to 19.0 }
        val result = routeHeadingNear(LatLon(19.0, 73.0035), route, 35.0, 0)
        assertTrue(result != null)
        assertTrue("segmentIndex should be > 12, got ${result!!.segmentIndex}", result!!.segmentIndex > 12)
        assertEquals(90.0, result.headingDeg, 1.0) // still heading east
    }
}
