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
<<<<<<< Updated upstream
=======

    // --- snapToRoute ---------------------------------------------------

    @Test
    fun `snapToRoute returns null with fewer than 2 route coordinates`() {
        assertNull(snapToRoute(LatLon(19.0, 73.0), emptyList()))
        assertNull(snapToRoute(LatLon(19.0, 73.0), listOf(73.0 to 19.0)))
    }

    @Test
    fun `snapToRoute snaps onto the nearest segment with no hint`() {
        val route = listOf(73.0 to 19.0, 73.001 to 19.0, 73.002 to 19.0, 73.003 to 19.0)
        val result = snapToRoute(LatLon(19.00001, 73.0015), route)
        assertTrue(result != null)
        assertEquals(1, result!!.segmentIndex)
    }

    @Test
    fun `snapToRoute returns null when the point is farther than maxSnapDistanceM from every segment`() {
        val route = listOf(73.0 to 19.0, 73.001 to 19.0)
        assertNull(snapToRoute(LatLon(25.0, 80.0), route, 35.0))
    }

    @Test
    fun `snapToRoute uses a stale hint window then falls back to a full-route search`() {
        val route = (0 until 40).map { i -> (73.0 + i * 0.0001) to 19.0 }
        // Point actually nearest around index 35, but hint points the
        // windowed search at index 0 (window only covers a handful of
        // segments around it).
        val result = snapToRoute(LatLon(19.0, 73.0035), route, 35.0, 0)
        assertTrue(result != null)
        assertTrue("segmentIndex should be > 12, got ${result!!.segmentIndex}", result!!.segmentIndex > 12)
    }

    @Test
    fun `snapToRoute uses the windowed hint directly when it already lands within range`() {
        val route = (0 until 40).map { i -> (73.0 + i * 0.0001) to 19.0 }
        val result = snapToRoute(LatLon(19.0, 73.002), route, 35.0, 20)
        assertTrue(result != null)
        // Point sits exactly on the vertex shared by segments 19 and 20;
        // the scan picks the first strictly-closer match, i.e. segment 19.
        assertEquals(19, result!!.segmentIndex)
    }

    // --- snapToNearestRoad -----------------------------------------------

    @Test
    fun `snapToNearestRoad returns null when there are no road lines`() {
        assertNull(snapToNearestRoad(LatLon(19.0, 73.0), emptyList()))
    }

    @Test
    fun `snapToNearestRoad skips lines shorter than 2 points and finds the nearest across remaining lines`() {
        val tooShort = listOf(73.0 to 19.0)
        val near = listOf(73.0 to 19.0, 73.0005 to 19.0)
        val far = listOf(74.0 to 20.0, 74.001 to 20.0)
        val result = snapToNearestRoad(LatLon(19.0, 73.00025), listOf(tooShort, near, far))
        assertTrue(result != null)
        assertEquals(19.0, result!!.lat, 1e-3)
    }

    @Test
    fun `snapToNearestRoad returns null when every candidate is farther than maxSnapDistanceM`() {
        val far = listOf(74.0 to 20.0, 74.001 to 20.0)
        assertNull(snapToNearestRoad(LatLon(19.0, 73.0), listOf(far), 25.0))
    }

    // --- parseTomTomSearchResults ---------------------------------------

    @Test
    fun `parseTomTomSearchResults extracts POIs with categories and location coordinates`() {
        val sampleJson = """
            {
                "results": [
                    {
                        "type": "POI",
                        "id": "poi-123",
                        "poi": {
                            "name": "Shaniwar Wada",
                            "categories": ["monument", "tourist attraction"]
                        },
                        "address": {
                            "freeformAddress": "Shaniwar Peth, Pune, Maharashtra 411030",
                            "municipality": "Pune"
                        },
                        "position": {
                            "lat": 18.5195,
                            "lon": 73.8553
                        }
                    }
                ]
            }
        """.trimIndent()
        val results = parseTomTomSearchResults(sampleJson)
        assertEquals(1, results.size)
        assertEquals("Shaniwar Wada", results[0].name)
        assertEquals("Shaniwar Peth, Pune, Maharashtra 411030", results[0].address)
        assertEquals("monument", results[0].category)
        assertEquals(18.5195, results[0].lat, 1e-4)
        assertEquals(73.8553, results[0].lon, 1e-4)
    }

    // --- parsePhotonResults ----------------------------------------------

    @Test
    fun `parsePhotonResults extracts landmarks with OSM categories and coordinates`() {
        val sampleJson = """
            {
                "features": [
                    {
                        "type": "Feature",
                        "geometry": {
                            "coordinates": [73.8553, 18.5195],
                            "type": "Point"
                        },
                        "properties": {
                            "osm_id": 123456,
                            "osm_key": "historic",
                            "osm_value": "monument",
                            "name": "Shaniwar Wada",
                            "city": "Pune",
                            "state": "Maharashtra"
                        }
                    }
                ]
            }
        """.trimIndent()
        val results = parsePhotonResults(sampleJson)
        assertEquals(1, results.size)
        assertEquals("Shaniwar Wada", results[0].name)
        assertEquals("Pune, Maharashtra", results[0].address)
        assertEquals("monument", results[0].category)
        assertEquals(18.5195, results[0].lat, 1e-4)
        assertEquals(73.8553, results[0].lon, 1e-4)
    }

    // --- TravelMode speeds & vehicle sizing --------------------------------

    @Test
    fun `two wheeler fallback speed is higher than car reflecting traffic lane filtering`() {
        assertTrue(TravelMode.TWO_WHEELER.fallbackKmh > TravelMode.CAR.fallbackKmh)
        assertEquals(34.0, TravelMode.TWO_WHEELER.fallbackKmh, 0.1)
        assertEquals(22.0, TravelMode.CAR.fallbackKmh, 0.1)
        assertEquals(4.5, TravelMode.WALK.fallbackKmh, 0.1)
    }
>>>>>>> Stashed changes
}
