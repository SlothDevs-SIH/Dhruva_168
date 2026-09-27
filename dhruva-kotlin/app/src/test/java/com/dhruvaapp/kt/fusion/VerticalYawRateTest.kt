package com.dhruvaapp.kt.fusion

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class VerticalYawRateTest {

    private val turn = 0.3 // rad/s, car turning left (counter-clockwise from above)

    @Test
    fun `phone flat screen-up - same as gyro z (previous behaviour unchanged)`() {
        val gyro = Vector3(0.05, -0.02, turn)
        assertEquals(turn, verticalYawRateRadS(gyro, Vector3(0.0, 0.0, 9.81)), 1e-9)
    }

    @Test
    fun `phone upright in a car mount - the turn shows up on gyro y, and is still measured`() {
        // Portrait, screen facing the driver: gravity reading points up along +y.
        val gyro = Vector3(0.0, turn, 0.0)
        assertEquals(turn, verticalYawRateRadS(gyro, Vector3(0.0, 9.81, 0.0)), 1e-9)
        // The old gyro.z-only integration would have seen no turn at all here.
        assertEquals(0.0, gyro.z, 0.0)
    }

    @Test
    fun `tilted mount - projects the vehicle turn onto the vertical`() {
        val tilt = Math.toRadians(35.0)
        val up = Vector3(0.0, sin(tilt), cos(tilt)) // unit vector
        val gyro = Vector3(up.x * turn, up.y * turn, up.z * turn)
        assertEquals(turn, verticalYawRateRadS(gyro, Vector3(up.x * 9.81, up.y * 9.81, up.z * 9.81)), 1e-9)
    }

    @Test
    fun `no gravity reading falls back to gyro z`() {
        val gyro = Vector3(0.1, 0.2, 0.3)
        assertEquals(0.3, verticalYawRateRadS(gyro, null), 1e-12)
        assertEquals(0.3, verticalYawRateRadS(gyro, Vector3(0.0, 0.0, 0.0)), 1e-12)
    }
}
