package com.dhruvaapp.kt.auto

import com.dhruvaapp.kt.fusion.NavigationMode
import com.dhruvaapp.kt.navigation.Destination
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteData
import com.dhruvaapp.kt.navigation.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarNavigationMapperTest {

    private fun step(type: String, modifier: String? = null, street: String = "") =
        RouteStep(type, modifier, street, LatLon(18.52, 73.85))

    @Test
    fun `maps route step types and modifiers to Android Auto maneuver kinds`() {
        assertEquals(CarManeuverKind.DEPART, CarNavigationMapper.mapManeuver(step("depart")))
        assertEquals(CarManeuverKind.ARRIVE, CarNavigationMapper.mapManeuver(step("arrive")))
        assertEquals(CarManeuverKind.ROUNDABOUT, CarNavigationMapper.mapManeuver(step("roundabout")))
        assertEquals(CarManeuverKind.MERGE, CarNavigationMapper.mapManeuver(step("merge")))
        assertEquals(CarManeuverKind.FORK_LEFT, CarNavigationMapper.mapManeuver(step("fork", "slight left")))
        assertEquals(CarManeuverKind.FORK_RIGHT, CarNavigationMapper.mapManeuver(step("fork", "right")))
        assertEquals(CarManeuverKind.TURN_LEFT, CarNavigationMapper.mapManeuver(step("turn", "left")))
        assertEquals(CarManeuverKind.SLIGHT_LEFT, CarNavigationMapper.mapManeuver(step("turn", "slight left")))
        assertEquals(CarManeuverKind.SHARP_LEFT, CarNavigationMapper.mapManeuver(step("turn", "sharp left")))
        assertEquals(CarManeuverKind.TURN_RIGHT, CarNavigationMapper.mapManeuver(step("turn", "right")))
        assertEquals(CarManeuverKind.SLIGHT_RIGHT, CarNavigationMapper.mapManeuver(step("turn", "slight right")))
        assertEquals(CarManeuverKind.SHARP_RIGHT, CarNavigationMapper.mapManeuver(step("turn", "sharp right")))
        assertEquals(CarManeuverKind.UTURN, CarNavigationMapper.mapManeuver(step("turn", "uturn")))
        assertEquals(CarManeuverKind.STRAIGHT, CarNavigationMapper.mapManeuver(step("continue", "straight")))
    }

    @Test
    fun `formats distances in meters below 1 km and kilometers at or above 1 km`() {
        val m = CarNavigationMapper.formatDistance(246.0)
        assertFalse(m.isKilometers)
        assertEquals(250.0, m.value, 1e-9)

        val km = CarNavigationMapper.formatDistance(1460.0)
        assertTrue(km.isKilometers)
        assertEquals(1.5, km.value, 1e-9)

        val zero = CarNavigationMapper.formatDistance(Double.NaN)
        assertFalse(zero.isKilometers)
        assertEquals(0.0, zero.value, 1e-9)
    }

    @Test
    fun `estimates remaining duration proportionally from fetched route`() {
        val route = RouteData(
            destination = Destination("1", "Pune Station", "Pune", 18.5289, 73.8744),
            distanceKm = 10.0,
            durationMin = 20,
            coordinates = emptyList(),
        )
        assertEquals(600L, CarNavigationMapper.estimateRemainingDurationSec(route, 5000.0))
        assertEquals(1200L, CarNavigationMapper.estimateRemainingDurationSec(route, 10000.0))
        assertEquals(0L, CarNavigationMapper.estimateRemainingDurationSec(route, 0.0))
    }

    @Test
    fun `formats free-roam titles clearly for all three navigation modes`() {
        assertEquals(
            "36 km/h · GNSS + Car speed",
            CarNavigationMapper.formatFreeRoamTitle(NavigationMode.GNSS_PRIMARY, 36.2, hasOrigin = true, hasCarSpeed = true),
        )
        assertEquals(
            "GNSS LOST · 42 km/h (Car speed)",
            CarNavigationMapper.formatFreeRoamTitle(NavigationMode.VEHICLE_SPEED_ASSISTED, 42.1, hasOrigin = true, hasCarSpeed = true),
        )
        assertEquals(
            "GNSS LOST · 0 km/h (Phone)",
            CarNavigationMapper.formatFreeRoamTitle(NavigationMode.PHONE_INERTIAL_FALLBACK, 1.2, hasOrigin = true, hasCarSpeed = false),
        )
        assertEquals(
            "DHRUVA · Waiting for GPS",
            CarNavigationMapper.formatFreeRoamTitle(NavigationMode.PHONE_INERTIAL_FALLBACK, null, hasOrigin = false, hasCarSpeed = false),
        )
    }

    @Test
    fun `throttles Android Auto template invalidations cleanly`() {
        assertTrue(CarNavigationMapper.shouldInvalidateTemplate(1000L, 0L, null, "a"))
        assertFalse(CarNavigationMapper.shouldInvalidateTemplate(1500L, 1000L, "a", "a"))
        assertFalse(CarNavigationMapper.shouldInvalidateTemplate(1500L, 1000L, "a", "b"))
        assertTrue(CarNavigationMapper.shouldInvalidateTemplate(2000L, 1000L, "a", "b"))
    }
}
