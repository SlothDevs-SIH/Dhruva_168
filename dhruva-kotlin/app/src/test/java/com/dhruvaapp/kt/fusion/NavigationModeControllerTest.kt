package com.dhruvaapp.kt.fusion

import com.dhruvaapp.kt.auto.AndroidAutoConnectionState
import com.dhruvaapp.kt.auto.CarSpeedPermissionState
import com.dhruvaapp.kt.auto.VehicleSpeedAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationModeControllerTest {

    @Test
    fun `GNSS reliable selects GNSS_PRIMARY with or without vehicle speed`() {
        val noCar = NavigationModeController.selectMode(
            gnssReliable = true,
            hasEverHadGnssFix = true,
            connectionState = AndroidAutoConnectionState.DISCONNECTED,
            permissionState = CarSpeedPermissionState.UNKNOWN,
            vehicleSpeedAvailability = VehicleSpeedAvailability.UNAVAILABLE,
            hasFreshValidVehicleSpeed = false,
        )
        assertEquals(NavigationMode.GNSS_PRIMARY, noCar.mode)
        assertTrue(noCar.gnssReliable)
        assertEquals(VelocitySource.GNSS_DOPPLER, noCar.activeVelocitySource)

        val withCar = NavigationModeController.selectMode(
            gnssReliable = true,
            hasEverHadGnssFix = true,
            connectionState = AndroidAutoConnectionState.CONNECTED_PROJECTED,
            permissionState = CarSpeedPermissionState.GRANTED,
            vehicleSpeedAvailability = VehicleSpeedAvailability.AVAILABLE,
            hasFreshValidVehicleSpeed = true,
        )
        assertEquals(NavigationMode.GNSS_PRIMARY, withCar.mode)
        assertEquals(VelocitySource.GNSS_AND_VEHICLE_SPEED, withCar.activeVelocitySource)
        assertEquals("gnss_live_with_vehicle_speed", withCar.fallbackReason)

        val disagreed = NavigationModeController.selectMode(
            gnssReliable = true,
            hasEverHadGnssFix = true,
            connectionState = AndroidAutoConnectionState.CONNECTED_PROJECTED,
            permissionState = CarSpeedPermissionState.GRANTED,
            vehicleSpeedAvailability = VehicleSpeedAvailability.AVAILABLE,
            hasFreshValidVehicleSpeed = true,
            vehicleSpeedDisagreement = true,
        )
        assertEquals(NavigationMode.GNSS_PRIMARY, disagreed.mode)
        assertEquals(VelocitySource.GNSS_DOPPLER, disagreed.activeVelocitySource)
        assertEquals("gnss_live_vehicle_speed_disagreement", disagreed.fallbackReason)
    }

    @Test
    fun `GNSS lost with valid raw vehicle speed selects VEHICLE_SPEED_ASSISTED`() {
        val decision = NavigationModeController.selectMode(
            gnssReliable = false,
            hasEverHadGnssFix = true,
            connectionState = AndroidAutoConnectionState.CONNECTED_PROJECTED,
            permissionState = CarSpeedPermissionState.GRANTED,
            vehicleSpeedAvailability = VehicleSpeedAvailability.AVAILABLE,
            hasFreshValidVehicleSpeed = true,
        )
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, decision.mode)
        assertFalse(decision.gnssReliable)
        assertEquals(VelocitySource.VEHICLE_RAW_SPEED, decision.activeVelocitySource)
        assertEquals("gnss_stale_using_vehicle_speed", decision.fallbackReason)
    }

    @Test
    fun `GNSS lost without valid vehicle speed selects PHONE_INERTIAL_FALLBACK with exact reason`() {
        val cases = listOf(
            Triple(AndroidAutoConnectionState.DISCONNECTED, CarSpeedPermissionState.UNKNOWN, VehicleSpeedAvailability.UNAVAILABLE) to "gnss_stale_aa_disconnected",
            Triple(AndroidAutoConnectionState.CONNECTED_NON_PROJECTED, CarSpeedPermissionState.GRANTED, VehicleSpeedAvailability.UNAVAILABLE) to "gnss_stale_aa_non_projected",
            Triple(AndroidAutoConnectionState.CONNECTED_PROJECTED, CarSpeedPermissionState.DENIED, VehicleSpeedAvailability.PERMISSION_DENIED) to "gnss_stale_car_speed_permission_denied",
            Triple(AndroidAutoConnectionState.CONNECTED_PROJECTED, CarSpeedPermissionState.GRANTED, VehicleSpeedAvailability.UNSUPPORTED_API_LEVEL) to "gnss_stale_car_api_level_unsupported",
            Triple(AndroidAutoConnectionState.CONNECTED_PROJECTED, CarSpeedPermissionState.GRANTED, VehicleSpeedAvailability.UNIMPLEMENTED) to "gnss_stale_raw_speed_unimplemented",
            Triple(AndroidAutoConnectionState.CONNECTED_PROJECTED, CarSpeedPermissionState.GRANTED, VehicleSpeedAvailability.HARDWARE_ERROR) to "gnss_stale_raw_speed_hardware_error",
            Triple(AndroidAutoConnectionState.CONNECTED_PROJECTED, CarSpeedPermissionState.GRANTED, VehicleSpeedAvailability.STALE) to "gnss_stale_raw_speed_stale",
            Triple(AndroidAutoConnectionState.CONNECTED_PROJECTED, CarSpeedPermissionState.GRANTED, VehicleSpeedAvailability.WAITING_FOR_DATA) to "gnss_stale_waiting_for_raw_speed",
        )
        for ((inputs, expectedReason) in cases) {
            val (conn, perm, avail) = inputs
            val decision = NavigationModeController.selectMode(
                gnssReliable = false,
                hasEverHadGnssFix = true,
                connectionState = conn,
                permissionState = perm,
                vehicleSpeedAvailability = avail,
                hasFreshValidVehicleSpeed = false,
            )
            assertEquals("Expected fallback for $expectedReason", NavigationMode.PHONE_INERTIAL_FALLBACK, decision.mode)
            assertEquals(expectedReason, decision.fallbackReason)
        }
    }
}
