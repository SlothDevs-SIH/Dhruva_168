package com.dhruvaapp.kt.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

/**
 * Port of app/src/fusion/orientation.test.ts — see TEST_PLAN.md "Part:
 * fusion unit tests (orientation, stationary gate, speed model window)".
 */
class OrientationFilterTest {

    // --- computeAndroidCompassAzimuth -------------------------------------

    @Test
    fun `returns a finite azimuth in 0,360 for a normal reading`() {
        val accel = Vector3(1.0, 0.0, 0.0)
        val mag = Vector3(0.0, 1.0, 0.5)
        val az = computeAndroidCompassAzimuth(accel, mag)
        assertTrue(az.isFinite())
        assertTrue(az >= 0)
        assertTrue(az < 360)
    }

    @Test
    fun `wraps a negative raw azimuth into 0,360`() {
        val accel = Vector3(1.0, 0.0, 0.0)
        val mag = Vector3(0.0, 1.0, -0.5)
        val az = computeAndroidCompassAzimuth(accel, mag)
        assertTrue(az > 300)
        assertTrue(az < 360)
    }

    @Test
    fun `returns NaN when mag and accel are near parallel - degenerate case`() {
        val accel = Vector3(1.0, 0.0, 0.0)
        val mag = Vector3(2.0, 0.0, 0.0)
        assertTrue(computeAndroidCompassAzimuth(accel, mag).isNaN())
    }

    // --- OrientationFilter --------------------------------------------------

    @Test
    fun `constructs with defaults and starts at heading 0`() {
        val f = OrientationFilter()
        assertEquals(0.0, f.getHeadingRad(), 0.0)
    }

    @Test
    fun `accepts a custom sample rate`() {
        val f = OrientationFilter(sampleRateHz = 20.0)
        assertEquals(0.0, f.getHeadingRad(), 0.0)
    }

    @Test
    fun `update with mag returns a finite EulerAngles result`() {
        val f = OrientationFilter(10.0)
        val gyro = Vector3(0.0, 0.0, 0.0)
        val accel = Vector3(1.0, 0.0, 9.8)
        val mag = Vector3(0.0, 1.0, 0.5)
        val result = f.update(gyro, accel, mag, null)
        assertTrue(result.headingDeg.isFinite())
        assertTrue(result.pitchDeg.isFinite())
        assertTrue(result.rollDeg.isFinite())
    }

    @Test
    fun `update without mag falls back to gyro integration`() {
        val f = OrientationFilter(10.0)
        val gyro = Vector3(0.0, 0.0, 1.0) // rad/s around z
        val accel = Vector3(0.0, 0.0, 9.8)
        val before = f.update(gyro, accel, null, null)
        val after = f.update(gyro, accel, null, null)
        assertTrue(before.headingDeg.isFinite())
        assertTrue(after.headingDeg.isFinite())
    }

    @Test
    fun `update rejects non-finite gyro input and returns the last good reading`() {
        val f = OrientationFilter(10.0)
        val good = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 9.8), Vector3(0.0, 1.0, 0.5), null)
        val badGyro = Vector3(Double.NaN, 0.0, 0.0)
        val result = f.update(badGyro, Vector3(0.0, 0.0, 9.8), Vector3(0.0, 1.0, 0.5), null)
        assertEquals(good, result)
    }

    @Test
    fun `update rejects non-finite accel input and returns the last good reading`() {
        val f = OrientationFilter(10.0)
        val good = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 9.8), Vector3(0.0, 1.0, 0.5), null)
        val badAccel = Vector3(0.0, Double.POSITIVE_INFINITY, 9.8)
        val result = f.update(Vector3(0.0, 0.0, 0.0), badAccel, Vector3(0.0, 1.0, 0.5), null)
        assertEquals(good, result)
    }

    @Test
    fun `update rejects non-finite mag input and returns the last good reading`() {
        val f = OrientationFilter(10.0)
        val good = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 9.8), Vector3(0.0, 1.0, 0.5), null)
        val badMag = Vector3(Double.NaN, 1.0, 0.5)
        val result = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 9.8), badMag, null)
        assertEquals(good, result)
    }

    @Test
    fun `rejects a near-vertical device reading and holds the last good heading`() {
        val f = OrientationFilter(10.0)
        val flatHeading = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 9.8), Vector3(0.0, 1.0, 0.5), null).headingDeg
        // |accel.y| ~= magnitude -> tiltFromHorizontalDeg < 20 -> rejected for heading.
        val verticalAccel = Vector3(0.0, 9.8, 0.1)
        val result = f.update(Vector3(0.0, 0.0, 0.0), verticalAccel, Vector3(0.0, 1.0, 0.5), null)
        assertTrue("expected heading to stay near $flatHeading, was ${result.headingDeg}", abs(result.headingDeg - flatHeading) < 1.0)
    }

    @Test
    fun `adapts smoothing alpha across small, medium and large heading jumps`() {
        val f = OrientationFilter(10.0)
        f.update(Vector3(0.0, 0.0, 0.0), Vector3(1.0, 0.0, 0.0), Vector3(0.0, 1.0, 0.5), null)
        val r1 = f.update(Vector3(0.0, 0.0, 0.0), Vector3(1.01, 0.0, 0.01), Vector3(0.0, 1.0, 0.5), null)
        val r2 = f.update(Vector3(0.0, 0.0, 0.0), Vector3(-1.0, 0.0, 0.0), Vector3(0.5, 0.5, 0.5), null)
        val r3 = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 1.0), Vector3(1.0, 0.0, -0.5), null)
        assertTrue(r1.headingDeg.isFinite())
        assertTrue(r2.headingDeg.isFinite())
        assertTrue(r3.headingDeg.isFinite())
    }

    @Test
    fun `falls back to a 9,8 gravity assumption when accel magnitude is near zero`() {
        val f = OrientationFilter(10.0)
        val result = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.01, 0.01, 0.01), Vector3(0.0, 1.0, 0.5), null)
        assertTrue(result.pitchDeg.isFinite())
        assertTrue(result.rollDeg.isFinite())
    }

    @Test
    fun `getHeadingRad converts the last good heading to radians`() {
        val f = OrientationFilter(10.0)
        val result = f.update(Vector3(0.0, 0.0, 0.0), Vector3(0.0, 0.0, 9.8), Vector3(1.0, 0.0, 0.5), null)
        val rad = f.getHeadingRad()
        assertEquals(result.headingDeg * PI / 180.0, rad, 1e-10)
    }
}
