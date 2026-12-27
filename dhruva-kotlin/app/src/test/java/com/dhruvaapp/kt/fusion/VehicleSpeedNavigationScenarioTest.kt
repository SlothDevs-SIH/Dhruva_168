package com.dhruvaapp.kt.fusion

import com.dhruvaapp.kt.auto.AndroidAutoConnectionState
import com.dhruvaapp.kt.auto.CarSpeedPermissionState
import com.dhruvaapp.kt.auto.CarValueStatus
import com.dhruvaapp.kt.auto.VehicleSpeedAvailability
import com.dhruvaapp.kt.auto.VehicleSpeedSnapshot
import com.dhruvaapp.kt.auto.VehicleSpeedValidator
import com.dhruvaapp.kt.tracking.FusionTickInput
import com.dhruvaapp.kt.tracking.FusionTickOutput
import com.dhruvaapp.kt.tracking.GpsFix
import com.dhruvaapp.kt.tracking.NavigationFusionCoordinator
import com.dhruvaapp.kt.tracking.OUTAGE_STOP_CONFIRM_TICKS
import com.dhruvaapp.kt.tracking.haversineDistanceM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

/**
 * End-to-end synthetic-sensor test suite covering all 13 required scenarios against
 * the exact production [NavigationFusionCoordinator] + [UnscentedFusionFilter] +
 * [PhoneInertialVelocityPropagator] stack.
 */
class VehicleSpeedNavigationScenarioTest {

    private val originLat = 18.5204
    private val originLon = 73.8567
    private val metersPerDegLat = 111_194.9266
    private val gravityFlat = Vector3(0.0, 0.0, 9.81)
    private val accelFlat = Vector3(0.0, 0.0, 9.81)
    private val zeroGyro = Vector3(0.0, 0.0, 0.0)
    private val magNorth = Vector3(0.0, 30.0, -25.0)

    private fun carDisconnected() = VehicleSpeedSnapshot(
        connectionState = AndroidAutoConnectionState.DISCONNECTED,
        carAppSessionActive = false,
        permissionState = CarSpeedPermissionState.UNKNOWN,
        availability = VehicleSpeedAvailability.UNAVAILABLE,
    )

    private fun carSnapshot(
        speedMs: Double,
        elapsedMs: Long,
        wallMs: Long,
        prevSnapshot: VehicleSpeedSnapshot? = null,
    ): VehicleSpeedSnapshot {
        val result = VehicleSpeedValidator.validate(
            rawSpeedMetersPerSecond = speedMs.toFloat(),
            rawTimestampMillis = elapsedMs,
            status = CarValueStatus.SUCCESS,
            nowElapsedMs = elapsedMs,
            nowWallMs = wallMs,
            previousValidSample = prevSnapshot?.latestValidSample,
        )
        return VehicleSpeedSnapshot(
            connectionState = AndroidAutoConnectionState.CONNECTED_PROJECTED,
            carAppSessionActive = true,
            permissionState = CarSpeedPermissionState.GRANTED,
            availability = result.availability,
            carAppApiLevel = 6,
            latestValidSample = result.sample.takeIf { it.isValid },
            lastReceivedSample = result.sample,
            lastRejectedReason = result.sample.rejectionReason,
            lastUpdatedElapsedMs = elapsedMs,
        )
    }

    private fun step(
        coord: NavigationFusionCoordinator,
        tMs: Long,
        elapsedMs: Long,
        accel: Vector3 = accelFlat,
        gyro: Vector3 = zeroGyro,
        modelStationary: Boolean = false,
        modelPredMs: Double? = null,
        car: VehicleSpeedSnapshot = carDisconnected(),
        hasGyro: Boolean = true,
    ): FusionTickOutput = coord.tick(
        FusionTickInput(
            nowMs = tMs,
            nowElapsedMs = elapsedMs,
            accel = accel,
            gyro = gyro,
            mag = magNorth,
            grav = gravityFlat,
            rotationVectorHeadingDeg = 0.0,
            rotationVectorTimeMs = tMs,
            compassErrorDeg = 5.0,
            magneticAccuracy = 3,
            hasGyroscope = hasGyro,
            modelIndicatesStationary = modelStationary,
            modelPredictionMs = modelPredMs,
            activeRoutePolyline = null,
            roadConstraint = null,
            vehicleSpeedSnapshot = car,
        ),
    )

    private fun seedNorthboundGnss(
        coord: NavigationFusionCoordinator,
        startWallMs: Long,
        startElapsedMs: Long,
        seconds: Int,
        speedMs: Double,
        carProvider: ((Long, Long, VehicleSpeedSnapshot?) -> VehicleSpeedSnapshot)? = null,
        modelPredMs: Double? = null,
    ): Triple<Long, Long, FusionTickOutput> {
        var t = startWallMs
        var e = startElapsedMs
        var lat = originLat
        var lastCar: VehicleSpeedSnapshot? = null
        lateinit var out: FusionTickOutput
        repeat(seconds * 10) { i ->
            if (i % 10 == 0) {
                coord.onGpsFix(
                    GpsFix(
                        lat = lat,
                        lon = originLon,
                        accuracy = 5.0,
                        speedMs = speedMs,
                        headingDeg = 0.0,
                        timeMs = t,
                        courseUsable = true,
                    ),
                )
                lat += (speedMs * 1.0) / metersPerDegLat
            }
            val car = carProvider?.invoke(t, e, lastCar)?.also { lastCar = it } ?: carDisconnected()
            out = step(coord, t, e, modelStationary = speedMs == 0.0, modelPredMs = modelPredMs, car = car)
            t += 100
            e += 100
        }
        return Triple(t, e, out)
    }

    @Test
    fun `1 GNSS available with Android Auto disconnected uses GNSS_PRIMARY`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        val (_, _, out) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 12.0)
        assertEquals(NavigationMode.GNSS_PRIMARY, out.navigationMode)
        assertTrue(out.gnssReliable)
        assertEquals(AndroidAutoConnectionState.DISCONNECTED, out.androidAutoConnectionState)
        assertEquals(VelocitySource.GNSS_DOPPLER, out.activeVelocitySource)
        assertNull(out.rawVehicleSpeedKmh)
        assertEquals(12.0 * 3.6, out.gnssSpeedKmh!!, 0.1)
        assertFalse(out.isInertialOnly)
    }

    @Test
    fun `2 GNSS available with Android Auto connected fuses both and calibrates ML bias`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        val (_, _, out) = seedNorthboundGnss(
            coord,
            1_000_000L,
            10_000L,
            seconds = 10,
            speedMs = 10.0,
            carProvider = { w, e, prev -> carSnapshot(10.5, e, w, prev) },
            modelPredMs = 12.5, // +2.5 m/s systematic ML bias
        )
        assertEquals(NavigationMode.GNSS_PRIMARY, out.navigationMode)
        assertEquals(AndroidAutoConnectionState.CONNECTED_PROJECTED, out.androidAutoConnectionState)
        assertEquals(VelocitySource.GNSS_AND_VEHICLE_SPEED, out.activeVelocitySource)
        assertEquals(10.5 * 3.6, out.rawVehicleSpeedKmh!!, 0.1)
        assertTrue("UKF v should track ~10-10.5 m/s, got ${out.fused?.v}", abs(out.fused!!.v - 10.3) < 0.8)
        assertTrue("UKF ML bias b should learn ~+2 m/s, got ${out.fused?.b}", out.fused!!.b > 1.0)
    }

    @Test
    fun `3 GNSS lost with valid raw vehicle speed switches to VEHICLE_SPEED_ASSISTED and follows gyro turns`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, liveOut) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 10.0)
        // Advance past the 3s GNSS freshness window with steady raw vehicle speed so we enter
        // VEHICLE_SPEED_ASSISTED cleanly before executing the 90 deg right turn.
        var lastCar: VehicleSpeedSnapshot? = null
        repeat(25) {
            val car = carSnapshot(10.0, e, t, lastCar).also { lastCar = it }
            step(coord, t, e, car = car)
            t += 100
            e += 100
        }
        val turnStartLatLon = coord.getFusedLatLon()!!

        // Now drive 10 s at 10 m/s while turning 90 deg right (yaw rate = -pi/20 rad/s CCW -> CW).
        val turnTicks = 100
        val yawRateCcw = -(PI / 2.0) / 10.0
        lateinit var out: FusionTickOutput
        repeat(turnTicks) {
            val car = carSnapshot(10.0, e, t, lastCar).also { lastCar = it }
            out = step(coord, t, e, gyro = Vector3(0.0, 0.0, yawRateCcw), car = car)
            t += 100
            e += 100
        }
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, out.navigationMode)
        assertFalse(out.gnssReliable)
        assertFalse(out.isInertialOnly)
        assertEquals(VelocitySource.VEHICLE_RAW_SPEED, out.activeVelocitySource)
        assertEquals(10.0 * 3.6, out.rawVehicleSpeedKmh!!, 0.1)
        assertEquals(10.0, out.fused!!.v, 0.5)
        assertTrue("Heading should have turned toward East (~90 deg), got ${out.headingDeg}", abs(out.headingDeg!! - 90.0) < 5.0)
        val dist = haversineDistanceM(turnStartLatLon.lat, turnStartLatLon.lon, out.fusedLatLon!!.lat, out.fusedLatLon!!.lon)
        assertTrue("Should advance smoothly along arc (~90 m chord for 100 m quarter-circle), got $dist", dist in 75.0..105.0)
        // Uncertainty grows gently with vehicle speed (less than speed-blind 0.25 * 100m = 25m).
        assertTrue("Expected gentle uncertainty < 15m, got ${out.uncertaintyM}", out.uncertaintyM!! in 6.0..15.0)
    }

    @Test
    fun `4 GNSS lost without Android Auto falls back seamlessly to PHONE_INERTIAL_FALLBACK`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, liveOut) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 12.0)
        val startHeading = liveOut.headingDeg!!

        // Drop GNSS (no Android Auto). Keep driving past 3s freshness threshold.
        lateinit var out: FusionTickOutput
        repeat(60) {
            out = step(coord, t, e, car = carDisconnected())
            t += 100
            e += 100
        }
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, out.navigationMode)
        assertTrue(out.isInertialOnly)
        assertEquals("gnss_stale_aa_disconnected", out.fallbackReason)
        assertEquals(startHeading, out.headingDeg!!, 2.0)
        assertTrue("Initialized fallback velocity should remain near 12 m/s without reset, got ${out.fused!!.v}", out.fused!!.v > 10.0)
    }

    @Test
    fun `5 Android Auto connected with unsupported raw speed stays connected and uses PHONE_INERTIAL_FALLBACK`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, _) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 10.0)
        val unsupported = VehicleSpeedSnapshot(
            connectionState = AndroidAutoConnectionState.CONNECTED_PROJECTED,
            carAppSessionActive = true,
            permissionState = CarSpeedPermissionState.GRANTED,
            availability = VehicleSpeedAvailability.UNIMPLEMENTED,
        )
        lateinit var out: FusionTickOutput
        repeat(40) {
            out = step(coord, t, e, car = unsupported)
            t += 100
            e += 100
        }
        assertEquals(AndroidAutoConnectionState.CONNECTED_PROJECTED, out.androidAutoConnectionState)
        assertEquals(VehicleSpeedAvailability.UNIMPLEMENTED, out.vehicleSpeedAvailability)
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, out.navigationMode)
        assertEquals("gnss_stale_raw_speed_unimplemented", out.fallbackReason)
    }

    @Test
    fun `6 stale vehicle-speed measurements trigger fallback then recover seamlessly`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, _) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 4, speedMs = 10.0)

        // Advance past GNSS freshness while supplying one fresh car speed sample at e0.
        val frozenCar = carSnapshot(10.0, e, t)
        repeat(35) {
            step(coord, t, e, car = frozenCar)
            t += 100
            e += 100
        }
        // Now frozenCar is 3.5 s old (> VEHICLE_SPEED_STALE_MS = 2.0 s).
        val staleOut = step(coord, t, e, car = frozenCar)
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, staleOut.navigationMode)
        assertEquals(VehicleSpeedAvailability.STALE, staleOut.vehicleSpeedAvailability)
        assertEquals("gnss_stale_raw_speed_stale", staleOut.fallbackReason)

        // Fresh sample arrives again -> seamlessly returns to VEHICLE_SPEED_ASSISTED.
        val recoveredCar = carSnapshot(11.0, e + 100, t + 100)
        val recoveredOut = step(coord, t + 100, e + 100, car = recoveredCar)
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, recoveredOut.navigationMode)
        assertEquals(VehicleSpeedAvailability.AVAILABLE, recoveredOut.vehicleSpeedAvailability)
    }

    @Test
    fun `7 valid zero-speed measurement stops UKF immediately and respects GNSS disagreement check`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, _) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 10.0)

        // While GNSS is still live at 10 m/s, a rogue 0.0 m/s car reading is flagged as disagreement.
        val rogueZero = carSnapshot(0.0, e, t)
        val liveDisagree = step(coord, t, e, car = rogueZero)
        assertEquals(NavigationMode.GNSS_PRIMARY, liveDisagree.navigationMode)
        assertEquals("gnss_live_vehicle_speed_disagreement", liveDisagree.fallbackReason)
        assertTrue("Moving GNSS should not be frozen by rogue zero reading", liveDisagree.fused!!.v > 5.0)

        // Now lose GNSS and feed genuine 0.0 m/s raw vehicle speed -> snaps cleanly to 0 immediately.
        t += 4000
        e += 4000
        val validZero = carSnapshot(0.0, e, t)
        val stopped = step(coord, t, e, car = validZero)
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, stopped.navigationMode)
        assertEquals(VelocitySource.VEHICLE_SPEED_ZERO, stopped.activeVelocitySource)
        assertEquals(0.0, stopped.fused!!.v, 1e-9)
        assertEquals(0.0, stopped.rawVehicleSpeedKmh!!, 1e-9)
    }

    @Test
    fun `8 acceleration beyond last recorded GNSS speed works in both Mode 2 and Mode 3`() {
        // Mode 2: last GNSS speed = 10 m/s, vehicle accelerates to 22 m/s during outage.
        val coord2 = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t2, e2, _) = seedNorthboundGnss(coord2, 1_000_000L, 10_000L, seconds = 5, speedMs = 10.0)
        var lastCar: VehicleSpeedSnapshot? = null
        lateinit var out2: FusionTickOutput
        for (i in 1..120) {
            val v = 10.0 + (i / 120.0) * 12.0 // ramps 10 -> 22 m/s
            val car = carSnapshot(v, e2, t2, lastCar).also { lastCar = it }
            out2 = step(coord2, t2, e2, car = car)
            t2 += 100
            e2 += 100
        }
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, out2.navigationMode)
        assertTrue("Mode 2 must accelerate well past 10 m/s to ~22 m/s, got ${out2.fused!!.v}", out2.fused!!.v > 20.0)

        // Mode 3: last GNSS speed = 10 m/s; calibrated forward axis accelerates at +1.0 m/s^2 for 10s -> ~20 m/s.
        val coord3 = NavigationFusionCoordinator(mountedAtMs = 0L)
        coord3.inertialPropagator.setCalibratedForwardAxis(Vector3(0.0, 1.0, 0.0), gravityFlat)
        var (t3, e3, _) = seedNorthboundGnss(coord3, 1_000_000L, 10_000L, seconds = 5, speedMs = 10.0)
        // Enter outage (past 3 s freshness) with steady accel first, then ramp +1.0 m/s^2.
        repeat(35) {
            step(coord3, t3, e3, accel = accelFlat, car = carDisconnected())
            t3 += 100
            e3 += 100
        }
        lateinit var out3: FusionTickOutput
        repeat(100) {
            out3 = step(coord3, t3, e3, accel = Vector3(0.0, 1.0, 9.81), car = carDisconnected())
            t3 += 100
            e3 += 100
        }
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, out3.navigationMode)
        assertEquals(VelocitySource.PHONE_ACCEL, out3.activeVelocitySource)
        assertTrue("Mode 3 must NOT be capped at 10 m/s GNSS speed, got ${out3.fused!!.v}", out3.fused!!.v > 15.0)
    }

    @Test
    fun `9 braking and deceleration work in both Mode 2 and Mode 3`() {
        // Mode 2: decelerate from 20 -> 0 m/s cleanly.
        val coord2 = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t2, e2, _) = seedNorthboundGnss(coord2, 1_000_000L, 10_000L, seconds = 5, speedMs = 20.0)
        var lastCar: VehicleSpeedSnapshot? = null
        lateinit var out2: FusionTickOutput
        for (i in 1..100) {
            val v = (20.0 - i * 0.2).coerceAtLeast(0.0)
            val car = carSnapshot(v, e2, t2, lastCar).also { lastCar = it }
            out2 = step(coord2, t2, e2, car = car)
            t2 += 100
            e2 += 100
        }
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, out2.navigationMode)
        assertEquals(0.0, out2.fused!!.v, 1e-6)

        // Mode 3: decelerate from 15 m/s with -1.5 m/s^2 linear accel -> drops substantially below 15 m/s.
        val coord3 = NavigationFusionCoordinator(mountedAtMs = 0L)
        coord3.inertialPropagator.setCalibratedForwardAxis(Vector3(0.0, 1.0, 0.0), gravityFlat)
        var (t3, e3, _) = seedNorthboundGnss(coord3, 1_000_000L, 10_000L, seconds = 5, speedMs = 15.0)
        repeat(35) {
            step(coord3, t3, e3, accel = accelFlat, car = carDisconnected())
            t3 += 100
            e3 += 100
        }
        lateinit var out3: FusionTickOutput
        repeat(60) {
            out3 = step(coord3, t3, e3, accel = Vector3(0.0, -1.5, 9.81), car = carDisconnected())
            t3 += 100
            e3 += 100
        }
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, out3.navigationMode)
        assertTrue("Mode 3 should decelerate significantly below 15 m/s, got ${out3.fused!!.v}", out3.fused!!.v < 10.0)
    }

    @Test
    fun `10 GNSS reacquisition switches back without resetting UKF velocity or bias`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, _) = seedNorthboundGnss(
            coord, 1_000_000L, 10_000L, seconds = 8, speedMs = 12.0, modelPredMs = 14.0,
        )
        var lastCar: VehicleSpeedSnapshot? = null
        repeat(60) {
            val car = carSnapshot(14.0, e, t, lastCar).also { lastCar = it }
            step(coord, t, e, modelPredMs = 16.0, car = car)
            t += 100
            e += 100
        }
        val beforeReacquire = coord.fusionFilter.getState()
        val beforeHeading = coord.tick(
            FusionTickInput(
                t, e, accelFlat, zeroGyro, magNorth, gravityFlat, 0.0, t, 5.0, 3, true,
                false, 16.0, null, null, carSnapshot(14.0, e, t, lastCar),
            ),
        ).headingDeg!!

        // Reacquire GNSS fix.
        coord.onGpsFix(GpsFix(originLat + 0.001, originLon, 6.0, 14.0, 0.0, t + 100, true))
        val afterOut = step(coord, t + 100, e + 100, car = carSnapshot(14.0, e + 100, t + 100, lastCar))
        assertEquals(NavigationMode.GNSS_PRIMARY, afterOut.navigationMode)
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, afterOut.modeChangedFrom)
        assertTrue("UKF v must NOT reset to 0 on reacquisition", afterOut.fused!!.v > 10.0)
        assertEquals(beforeReacquire.b, afterOut.fused!!.b, 0.5)
        assertEquals(beforeHeading, afterOut.headingDeg!!, 5.0)
        assertEquals(5.0, afterOut.uncertaintyM!!, 1e-6)
    }

    @Test
    fun `11 Android Auto disconnecting mid-outage transitions Mode 2 to Mode 3 continuously`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, _) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 12.0)
        var lastCar: VehicleSpeedSnapshot? = null
        lateinit var mode2Out: FusionTickOutput
        repeat(60) {
            val car = carSnapshot(16.0, e, t, lastCar).also { lastCar = it }
            mode2Out = step(coord, t, e, car = car)
            t += 100
            e += 100
        }
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, mode2Out.navigationMode)

        // Disconnect Android Auto mid-outage.
        val mode3Out = step(coord, t, e, car = carDisconnected())
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, mode3Out.navigationMode)
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, mode3Out.modeChangedFrom)
        assertEquals(mode2Out.fused!!.v, mode3Out.fused!!.v, 0.5)
        assertEquals(mode2Out.headingDeg!!, mode3Out.headingDeg!!, 1.0)
        assertTrue("Uncertainty must stay continuous (not reset)", mode3Out.uncertaintyM!! >= mode2Out.uncertaintyM!!)
        assertTrue("Heading uncertainty must stay continuous", mode3Out.headingUncertaintyDeg!! >= mode2Out.headingUncertaintyDeg!!)
    }

    @Test
    fun `12 complete 120-second GNSS blackout stays finite and accurate with vehicle speed and without`() {
        // With raw vehicle speed (120 s: cruise, accelerate, cruise, brake, stop).
        val coordCar = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t1, e1, start1) = seedNorthboundGnss(coordCar, 1_000_000L, 10_000L, seconds = 5, speedMs = 10.0)
        var expectedDistM = 0.0
        var lastCar: VehicleSpeedSnapshot? = null
        lateinit var endCar: FusionTickOutput
        for (tickIdx in 0 until 1200) { // 120 s @ 10 Hz
            val s = tickIdx / 10.0
            val v = when {
                s < 30.0 -> 10.0
                s < 50.0 -> 10.0 + (s - 30.0) * 0.5 // 10 -> 20 m/s
                s < 90.0 -> 20.0
                s < 110.0 -> (20.0 - (s - 90.0) * 1.0).coerceAtLeast(0.0) // 20 -> 0 m/s
                else -> 0.0
            }
            val car = carSnapshot(v, e1, t1, lastCar).also { lastCar = it }
            endCar = step(coordCar, t1, e1, car = car)
            expectedDistM += v * 0.1
            t1 += 100
            e1 += 100
        }
        val actualDistM = haversineDistanceM(start1.fusedLatLon!!.lat, start1.fusedLatLon!!.lon, endCar.fusedLatLon!!.lat, endCar.fusedLatLon!!.lon)
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, endCar.navigationMode)
        assertEquals(0.0, endCar.fused!!.v, 1e-6)
        assertTrue("120s distance should track ~$expectedDistM m closely, got $actualDistM m", abs(actualDistM - expectedDistM) < 80.0)
        assertTrue(endCar.fused!!.x.isFinite() && endCar.fused!!.y.isFinite() && endCar.uncertaintyM!!.isFinite())

        // Without Android Auto (120 s blackout: remains finite, honest growing uncertainty).
        val coordPhone = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t2, e2, _) = seedNorthboundGnss(coordPhone, 1_000_000L, 10_000L, seconds = 5, speedMs = 12.0)
        lateinit var endPhone: FusionTickOutput
        repeat(1200) {
            endPhone = step(coordPhone, t2, e2, car = carDisconnected())
            t2 += 100
            e2 += 100
        }
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, endPhone.navigationMode)
        assertTrue(endPhone.fused!!.x.isFinite() && endPhone.fused!!.y.isFinite())
        assertTrue("Uncertainty should grow honestly over 120s blackout, got ${endPhone.uncertaintyM}", endPhone.uncertaintyM!! > 50.0)
        assertTrue("Heading uncertainty should grow honestly over 120s", endPhone.headingUncertaintyDeg!! > 5.0)
    }

    @Test
    fun `13 low-speed movement and stationary conditions work without minimum-speed threshold`() {
        val coord = NavigationFusionCoordinator(mountedAtMs = 0L)
        var (t, e, start) = seedNorthboundGnss(coord, 1_000_000L, 10_000L, seconds = 5, speedMs = 0.0)
        val startPos = start.fusedLatLon!!

        // Lose GNSS and crawl forward at 0.2 m/s (0.72 km/h) for 20 s via raw vehicle speed.
        var lastCar: VehicleSpeedSnapshot? = null
        lateinit var creepOut: FusionTickOutput
        repeat(200) {
            val car = carSnapshot(0.2, e, t, lastCar).also { lastCar = it }
            creepOut = step(coord, t, e, modelStationary = true, car = car)
            t += 100
            e += 100
        }
        assertEquals(NavigationMode.VEHICLE_SPEED_ASSISTED, creepOut.navigationMode)
        assertEquals(VelocitySource.VEHICLE_RAW_SPEED, creepOut.activeVelocitySource)
        assertTrue("Low-speed creep (0.2 m/s) must advance UKF velocity, got ${creepOut.fused!!.v}", creepOut.fused!!.v > 0.1)
        val creepDist = haversineDistanceM(startPos.lat, startPos.lon, creepOut.fusedLatLon!!.lat, creepOut.fusedLatLon!!.lon)
        assertTrue("Low-speed creep should move ~4 m, got $creepDist m", creepDist > 2.0)

        // Disconnect Android Auto while stationary with UNCALIBRATED ML reading 13 m/s (47 km/h):
        // stationary gate confirms stop after OUTAGE_STOP_CONFIRM_TICKS and uncalibrated ML must NOT drive speed up.
        lateinit var stopOut: FusionTickOutput
        repeat(OUTAGE_STOP_CONFIRM_TICKS + 5) {
            stopOut = step(coord, t, e, modelStationary = true, modelPredMs = 13.0, car = carDisconnected())
            t += 100
            e += 100
        }
        assertEquals(NavigationMode.PHONE_INERTIAL_FALLBACK, stopOut.navigationMode)
        assertEquals(VelocitySource.STATIONARY_ZUPT, stopOut.activeVelocitySource)
        assertEquals(0.0, stopOut.fused!!.v, 1e-9)
    }

    @Test
    fun `PhoneInertialVelocityPropagator learns forward axis online and resets on remount`() {
        val prop = PhoneInertialVelocityPropagator()
        // Calibrate while accelerating north (+Y) at +1.0 m/s^2 for 1 s during reliable speed.
        var v = 5.0
        repeat(10) {
            v += 0.1
            prop.observeReliableSpeed(v, Vector3(0.0, 1.0, 9.81), gravityFlat, 0.1, isStationary = false)
        }
        assertTrue(prop.isForwardAxisCalibrated())
        prop.initializeFallback(v)
        val p = prop.propagate(Vector3(0.0, 2.0, 9.81), gravityFlat, 0.5)
        assertNotNull(p)
        assertTrue("Propagated speed should rise from $v to ~${v + 1.0}, got ${p!!.speedMs}", p.speedMs > v + 0.8)

        // Tilt phone > 15 deg -> axis invalidated so we never project along a wrong mount axis.
        val tiltedGravity = Vector3(0.0, 9.81, 0.0)
        val afterRemount = prop.propagate(Vector3(0.0, 10.81, 0.0), tiltedGravity, 0.5)
        assertNull(afterRemount)
        assertFalse(prop.isForwardAxisCalibrated())
    }
}
