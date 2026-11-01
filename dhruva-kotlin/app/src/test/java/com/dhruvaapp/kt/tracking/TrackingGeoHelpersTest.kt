package com.dhruvaapp.kt.tracking

import com.dhruvaapp.kt.navigation.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of the "pure geo helpers" describe block in
 * useDhruvaFusion.test.tsx — the only part of that 37-case file portable
 * without RN's full jest.mock() harness (react-native-sensors,
 * @react-native-community/geolocation, react-native-nitro-modules).
 *
 * The other ~28 cases in that file test the tick-loop's behavior against
 * mocked sensor/GPS streams via renderHook() + act() — TrackingService.kt
 * has no equivalent seam: it constructs FusedLocationProviderClient,
 * SensorManager, and SpeedModel directly rather than through an
 * injectable interface, so there's no way to substitute fakes without a
 * real architectural refactor (extract LocationRepository/
 * SensorRepository/SpeedModel interfaces, inject them). Not attempted
 * this pass — TrackingService is the single most safety-critical, already
 * field-validated code path in the app; refactoring it for testability
 * under deadline pressure risks the thing it's supposed to protect more
 * than the missing coverage costs. Tracked as a known gap in
 * TEST_PLAN.md, not silently dropped.
 */
class TrackingGeoHelpersTest {

    @Test
    fun `localXYToLatLon offsets in the expected direction from the origin`() {
        // Not a true round-trip inversion (RN's own test name is a slight
        // misnomer — it never calls the inverse projection either,
        // confirmed by reading useDhruvaFusion.test.tsx directly): a
        // positive x,y offset should land at a greater lat/lon than the
        // origin, which is what's actually asserted.
        val origin = LatLon(12.9, 77.6)
        val result = localXYToLatLon(100.0, 50.0, origin.lat, origin.lon)
        assertTrue(result.lat > origin.lat)
        assertTrue(result.lon > origin.lon)
    }

    @Test
    fun `localXYToLatLon at 0,0 returns the origin exactly`() {
        val result = localXYToLatLon(0.0, 0.0, 12.9, 77.6)
        assertEquals(12.9, result.lat, 1e-10)
        assertEquals(77.6, result.lon, 1e-10)
    }

    @Test
    fun `haversineDistanceM returns approximately 0 for identical points`() {
        assertEquals(0.0, haversineDistanceM(12.9, 77.6, 12.9, 77.6), 1e-6)
    }

    @Test
    fun `haversineDistanceM returns a sane positive distance for distinct points`() {
        val d = haversineDistanceM(12.9, 77.6, 12.91, 77.6)
        assertTrue(d > 1000)
        assertTrue(d < 2000)
    }

    @Test
    fun `calculateBearing returns approximately 0 for due-north displacement`() {
        val b = calculateBearing(12.9, 77.6, 12.91, 77.6)
        assertTrue(b >= 0)
        assertTrue(b < 5)
    }

    @Test
    fun `calculateBearing returns approximately 90 for due-east displacement`() {
        val b = calculateBearing(12.9, 77.6, 12.9, 77.61)
        assertTrue(b > 85)
        assertTrue(b < 95)
    }

    @Test
    fun `angleDiffDeg wraps positive overflow past 180`() {
        assertEquals(-20.0, angleDiffDeg(350.0, 10.0), 1e-5)
    }

    @Test
    fun `angleDiffDeg wraps negative overflow past minus 180`() {
        assertEquals(20.0, angleDiffDeg(10.0, 350.0), 1e-5)
    }

    @Test
    fun `angleDiffDeg handles equal angles as zero`() {
        assertEquals(0.0, angleDiffDeg(45.0, 45.0), 0.0)
    }
}
