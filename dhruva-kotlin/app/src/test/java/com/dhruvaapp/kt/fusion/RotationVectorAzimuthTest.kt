package com.dhruvaapp.kt.fusion

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class RotationVectorAzimuthTest {

    /** Rotation matrix (device -> world East/North/Up), row-major, for a
     * phone yawed to compass heading `yawDeg` and pitched up by `pitchDeg`
     * (rotation about its own x axis; 90 = held upright facing forward). */
    private fun matrix(yawDeg: Double, pitchDeg: Double): FloatArray {
        val y = Math.toRadians(yawDeg)
        val p = Math.toRadians(pitchDeg)
        // yaw: clockwise from north about Up; pitch: about device x
        val yaw = arrayOf(
            doubleArrayOf(cos(y), sin(y), 0.0),
            doubleArrayOf(-sin(y), cos(y), 0.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        val pitch = arrayOf(
            doubleArrayOf(1.0, 0.0, 0.0),
            doubleArrayOf(0.0, cos(p), -sin(p)),
            doubleArrayOf(0.0, sin(p), cos(p)),
        )
        val out = FloatArray(9)
        for (i in 0..2) for (j in 0..2) {
            out[i * 3 + j] = (0..2).sumOf { k -> yaw[i][k] * pitch[k][j] }.toFloat()
        }
        return out
    }

    private fun assertHeading(expected: Double, actual: Double) {
        val diff = ((actual - expected + 540.0) % 360.0) - 180.0
        assertEquals(0.0, diff, 0.5)
    }

    @Test
    fun `phone flat - heading of the top edge`() {
        for (h in listOf(0.0, 45.0, 90.0, 180.0, 270.0, 315.0)) {
            assertHeading(h, azimuthFromRotationMatrix(matrix(h, 0.0)))
        }
    }

    @Test
    fun `phone upright facing forward - heading of the back camera, no degeneration`() {
        for (h in listOf(0.0, 90.0, 200.0)) {
            assertHeading(h, azimuthFromRotationMatrix(matrix(h, 90.0)))
            assertHeading(h, azimuthFromRotationMatrix(matrix(h, 88.0)))
        }
    }

    /** Phone whose portrait top edge points `topDeg`, lifted by `tiltDeg`
     * about its own y axis (landscape: raises the +X edge). */
    private fun landscapeMatrix(topDeg: Double, tiltDeg: Double): FloatArray {
        val base = matrix(topDeg, 0.0)
        val t = Math.toRadians(tiltDeg)
        val rotY = arrayOf(
            doubleArrayOf(cos(t), 0.0, -sin(t)),
            doubleArrayOf(0.0, 1.0, 0.0),
            doubleArrayOf(sin(t), 0.0, cos(t)),
        )
        val out = FloatArray(9)
        for (i in 0..2) for (j in 0..2) {
            out[i * 3 + j] = (0..2).sumOf { k -> base[i * 3 + k] * rotY[k][j] }.toFloat()
        }
        return out
    }

    @Test
    fun `landscape screen - heading of the screen's top, not the phone's`() {
        // Top edge west, phone turned counter-clockwise: the screen's top
        // (the phone's right edge) points north.
        assertHeading(0.0, azimuthFromRotationMatrix(matrix(270.0, 0.0), displayRotation = 1))
        assertHeading(180.0, azimuthFromRotationMatrix(matrix(90.0, 0.0), displayRotation = 1))
        assertHeading(180.0, azimuthFromRotationMatrix(matrix(270.0, 0.0), displayRotation = 3))
        assertHeading(90.0, azimuthFromRotationMatrix(matrix(270.0, 0.0), displayRotation = 2))
    }

    @Test
    fun `landscape car mount - tilting upright keeps the heading`() {
        for (tilt in listOf(0.0, 30.0, 44.0, 46.0, 80.0, 90.0)) {
            assertHeading(30.0, azimuthFromRotationMatrix(landscapeMatrix(300.0, tilt), displayRotation = 1))
        }
    }

    @Test
    fun `tilting the phone does not change the heading`() {
        for (pitch in listOf(0.0, 20.0, 44.0, 46.0, 70.0, 90.0)) {
            assertHeading(120.0, azimuthFromRotationMatrix(matrix(120.0, pitch)))
        }
    }
}
