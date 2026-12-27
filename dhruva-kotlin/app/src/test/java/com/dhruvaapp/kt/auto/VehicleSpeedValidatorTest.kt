package com.dhruvaapp.kt.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleSpeedValidatorTest {

    @Test
    fun `accepts valid raw speed including exact zero and very low speed`() {
        val zero = VehicleSpeedValidator.validate(0.0f, 10_000L, CarValueStatus.SUCCESS, 10_050L, 1_700_000_000_000L, null)
        assertTrue(zero.sample.isValid)
        assertEquals(0.0, zero.sample.speedMetersPerSecond!!, 1e-9)
        assertEquals(VehicleSpeedAvailability.AVAILABLE, zero.availability)

        // -0.0f normalizes to +0.0 without being flagged reverse.
        val negZero = VehicleSpeedValidator.validate(-0.0f, 10_100L, CarValueStatus.SUCCESS, 10_120L, 1_700_000_000_100L, zero.sample)
        assertTrue(negZero.sample.isValid)
        assertFalse(negZero.sample.isReverse)
        assertEquals(0.0, negZero.sample.speedMetersPerSecond!!, 1e-9)

        // No minimum-speed threshold: tiny creep speed is accepted.
        val creep = VehicleSpeedValidator.validate(0.08f, 10_200L, CarValueStatus.SUCCESS, 10_220L, 1_700_000_000_200L, negZero.sample)
        assertTrue(creep.sample.isValid)
        assertEquals(0.08, creep.sample.speedMetersPerSecond!!, 1e-5)
    }

    @Test
    fun `rejects non-success CarValue statuses with distinct availability`() {
        val unimpl = VehicleSpeedValidator.validate(10f, 10_000L, CarValueStatus.UNIMPLEMENTED, 10_010L, 1_700_000_000_000L, null)
        assertFalse(unimpl.sample.isValid)
        assertEquals(VehicleSpeedAvailability.UNIMPLEMENTED, unimpl.availability)

        val unavail = VehicleSpeedValidator.validate(10f, 10_000L, CarValueStatus.UNAVAILABLE, 10_010L, 1_700_000_000_000L, null)
        assertFalse(unavail.sample.isValid)
        assertEquals(VehicleSpeedAvailability.HARDWARE_UNAVAILABLE, unavail.availability)

        val unknown = VehicleSpeedValidator.validate(10f, 10_000L, CarValueStatus.UNKNOWN, 10_010L, 1_700_000_000_000L, null)
        assertFalse(unknown.sample.isValid)
        assertEquals(VehicleSpeedAvailability.HARDWARE_ERROR, unknown.availability)
    }

    @Test
    fun `rejects null non-finite implausible high and implausible reverse speeds`() {
        val wall = 1_700_000_000_000L
        assertFalse(VehicleSpeedValidator.validate(null, 10_000L, CarValueStatus.SUCCESS, 10_010L, wall, null).sample.isValid)
        assertFalse(VehicleSpeedValidator.validate(Float.NaN, 10_000L, CarValueStatus.SUCCESS, 10_010L, wall, null).sample.isValid)
        assertFalse(VehicleSpeedValidator.validate(Float.POSITIVE_INFINITY, 10_000L, CarValueStatus.SUCCESS, 10_010L, wall, null).sample.isValid)
        assertFalse(VehicleSpeedValidator.validate(125.0f, 10_000L, CarValueStatus.SUCCESS, 10_010L, wall, null).sample.isValid)
        assertFalse(VehicleSpeedValidator.validate(-20.0f, 10_000L, CarValueStatus.SUCCESS, 10_010L, wall, null).sample.isValid)
    }

    @Test
    fun `preserves plausible reverse reading in diagnostics without feeding scalar forward UKF`() {
        val res = VehicleSpeedValidator.validate(-2.5f, 10_000L, CarValueStatus.SUCCESS, 10_050L, 1_700_000_000_000L, null)
        assertFalse(res.sample.isValid)
        assertTrue(res.sample.isReverse)
        assertEquals(-2.5, res.sample.rawSignedMetersPerSecond!!, 1e-5)
        assertNull(res.sample.speedMetersPerSecond)
        assertEquals("reverse_speed", res.sample.rejectionReason)
    }

    @Test
    fun `rejects implausible acceleration spike but accepts hard braking and post-gap jumps`() {
        val wall = 1_700_000_000_000L
        val first = VehicleSpeedValidator.validate(10.0f, 10_000L, CarValueStatus.SUCCESS, 10_000L, wall, null)
        assertTrue(first.sample.isValid)

        // +40 m/s in 0.1 s = 400 m/s^2 -> rejected
        val spike = VehicleSpeedValidator.validate(50.0f, 10_100L, CarValueStatus.SUCCESS, 10_100L, wall + 100, first.sample)
        assertFalse(spike.sample.isValid)
        assertEquals("implausible_accel_spike", spike.sample.rejectionReason)

        // Hard emergency braking: -10 m/s in 1.0 s = 10 m/s^2 -> accepted
        val brake = VehicleSpeedValidator.validate(0.0f, 11_000L, CarValueStatus.SUCCESS, 11_000L, wall + 1000, first.sample)
        assertTrue(brake.sample.isValid)

        // After a gap > VEHICLE_SPEED_STALE_MS, any plausible speed is accepted fresh.
        val afterGap = VehicleSpeedValidator.validate(35.0f, 15_000L, CarValueStatus.SUCCESS, 15_000L, wall + 5000, first.sample)
        assertTrue(afterGap.sample.isValid)
    }

    @Test
    fun `handles elapsedRealtime epoch and zero timestamps and rejects stale or future readings`() {
        val nowElapsed = 50_000L
        val nowWall = 1_700_000_000_000L

        val staleElapsed = VehicleSpeedValidator.validate(10f, nowElapsed - 2500L, CarValueStatus.SUCCESS, nowElapsed, nowWall, null)
        assertFalse(staleElapsed.sample.isValid)
        assertEquals(VehicleSpeedAvailability.STALE, staleElapsed.availability)

        val freshEpoch = VehicleSpeedValidator.validate(10f, nowWall - 300L, CarValueStatus.SUCCESS, nowElapsed, nowWall, null)
        assertTrue(freshEpoch.sample.isValid)
        assertEquals(300L, sampleAgeMs(freshEpoch.sample, nowElapsed))

        val staleEpoch = VehicleSpeedValidator.validate(10f, nowWall - 3000L, CarValueStatus.SUCCESS, nowElapsed, nowWall, null)
        assertFalse(staleEpoch.sample.isValid)
        assertEquals(VehicleSpeedAvailability.STALE, staleEpoch.availability)

        val zeroTs = VehicleSpeedValidator.validate(12f, 0L, CarValueStatus.SUCCESS, nowElapsed, nowWall, null)
        assertTrue(zeroTs.sample.isValid)
        assertEquals(nowElapsed, zeroTs.sample.normalizedElapsedMs)

        val futureTs = VehicleSpeedValidator.validate(12f, nowElapsed + 2000L, CarValueStatus.SUCCESS, nowElapsed, nowWall, null)
        assertFalse(futureTs.sample.isValid)
        assertEquals("future_timestamp", futureTs.sample.rejectionReason)
    }

    @Test
    fun `measurement variance grows physically with sample age`() {
        val v0 = vehicleSpeedMeasurementVariance(0L)
        val v500 = vehicleSpeedMeasurementVariance(500L)
        val v1500 = vehicleSpeedMeasurementVariance(1500L)
        assertTrue(v0 > 0.0)
        assertTrue(v500 > v0)
        assertTrue(v1500 > v500)
    }

    @Test
    fun `VehicleSpeedStateStore separates connection state from speed availability and ages out stale readings`() {
        val store = VehicleSpeedStateStore()
        store.onCarSessionStarted(apiLevel = 6)
        store.onPermissionStateChanged(CarSpeedPermissionState.GRANTED)
        store.onConnectionStateChanged(AndroidAutoConnectionState.CONNECTED_PROJECTED)
        assertEquals(AndroidAutoConnectionState.CONNECTED_PROJECTED, store.state.value.connectionState)

        // Speed unimplemented while still connected -> connection stays CONNECTED_PROJECTED.
        store.onRawSpeedUpdate(null, 10_000L, CarValueStatus.UNIMPLEMENTED, 10_000L, 1_700_000_000_000L)
        assertEquals(AndroidAutoConnectionState.CONNECTED_PROJECTED, store.state.value.connectionState)
        assertEquals(VehicleSpeedAvailability.UNIMPLEMENTED, store.state.value.availability)

        // Valid sample arrives, then a single glitch spike arrives while first sample is still fresh.
        store.onRawSpeedUpdate(12.0f, 11_000L, CarValueStatus.SUCCESS, 11_000L, 1_700_000_001_000L)
        store.onRawSpeedUpdate(80.0f, 11_100L, CarValueStatus.SUCCESS, 11_100L, 1_700_000_001_100L)
        assertEquals(VehicleSpeedAvailability.AVAILABLE, store.state.value.availability)
        assertEquals(12.0, store.state.value.latestValidSample?.speedMetersPerSecond!!, 1e-5)
        assertEquals("implausible_accel_spike", store.state.value.lastRejectedReason)

        // After > 2s with no new callback, snapshotAt marks STALE.
        val staleSnap = store.snapshotAt(13_500L)
        assertEquals(VehicleSpeedAvailability.STALE, staleSnap.availability)

        // Disconnect clears session & speed completely.
        store.onConnectionStateChanged(AndroidAutoConnectionState.DISCONNECTED)
        val disconnected = store.state.value
        assertEquals(AndroidAutoConnectionState.DISCONNECTED, disconnected.connectionState)
        assertFalse(disconnected.carAppSessionActive)
        assertNull(disconnected.latestValidSample)
        assertEquals(VehicleSpeedAvailability.UNAVAILABLE, disconnected.availability)
        assertNotNull(disconnected)
    }
}
