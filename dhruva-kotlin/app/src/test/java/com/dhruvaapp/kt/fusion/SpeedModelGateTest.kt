package com.dhruvaapp.kt.fusion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/**
 * Port of app/src/fusion/stationaryGate.test.ts — see TEST_PLAN.md "Part:
 * fusion unit tests (orientation, stationary gate, speed model window)".
 */
class SpeedModelGateTest {

    private fun buildRows(n: Int, sample: (Int) -> DoubleArray): List<DoubleArray> =
        (0 until n).map { sample(it) }

    @Test
    fun `too few samples defaults to stationary - warm-up safety`() {
        assertTrue(computeIsStationary(emptyList()))
        assertTrue(computeIsStationary(buildRows(1) { doubleArrayOf(0.0, 0.0, 9.8, 0.0, 0.0, 9.8, 0.0, 0.0, 0.0) }))
        assertTrue(
            computeIsStationary(
                buildRows(STATIONARY_CHECK_SAMPLES - 1) { doubleArrayOf(0.0, 0.0, 9.8, 0.0, 0.0, 9.8, 0.0, 0.0, 0.0) },
            ),
        )
    }

    @Test
    fun `exactly STATIONARY_CHECK_SAMPLES rows runs the real computation`() {
        val rows = buildRows(STATIONARY_CHECK_SAMPLES) { doubleArrayOf(0.1, 0.1, 9.8, 0.1, 0.1, 9.8, 0.01, 0.01, 0.01) }
        assertTrue(computeIsStationary(rows))
    }

    @Test
    fun `phone resting at an angle in a hand is classified stationary - real field-test case`() {
        val rows = buildRows(30) { i ->
            doubleArrayOf(
                0.4 + (if (i % 2 == 0) 0.02 else -0.02), 7.5, 6.0,
                0.4, 7.5, 6.0,
                0.01, -0.01, 0.02,
            )
        }
        assertTrue(computeIsStationary(rows))
    }

    @Test
    fun `real driving vibration is NOT classified stationary`() {
        val rows = buildRows(30) { i ->
            val wobble = sin(i.toDouble()) * 2.5
            doubleArrayOf(wobble, 0.2, 9.8 + wobble, 0.0, 0.0, 9.8, 0.02, 0.01, 0.03)
        }
        assertFalse(computeIsStationary(rows))
    }

    @Test
    fun `rotating in place with no linear acceleration IS classified stationary - gyro not a gate signal`() {
        val rows = buildRows(30) { doubleArrayOf(0.1, 0.1, 9.8, 0.1, 0.1, 9.8, 0.8, 0.3, -0.5) }
        assertTrue(computeIsStationary(rows))
    }

    @Test
    fun `only looks at the most recent STATIONARY_CHECK_SAMPLES rows, ignoring older garbage`() {
        val junk = buildRows(50) { i -> doubleArrayOf(50.0, 50.0, 50.0 + i, 0.0, 0.0, 0.0, 5.0, 5.0, 5.0) }
        val stationaryTail = buildRows(STATIONARY_CHECK_SAMPLES) { doubleArrayOf(0.05, 0.05, 9.8, 0.05, 0.05, 9.8, 0.0, 0.0, 0.0) }
        assertTrue(computeIsStationary(junk + stationaryTail))
    }

    @Test
    fun `dynamic acceleration above threshold flips to moving`() {
        val rows = buildRows(STATIONARY_CHECK_SAMPLES) {
            doubleArrayOf(0.0, 0.0, 9.8 + STATIONARY_DYNAMIC_ACCEL_THRESHOLD + 0.05, 0.0, 0.0, 9.8, 0.0, 0.0, 0.0)
        }
        assertFalse(computeIsStationary(rows))
    }

    @Test
    fun `accel std dev at or above vibration threshold flips to moving even with near-zero dynamic accel`() {
        val rows = buildRows(STATIONARY_CHECK_SAMPLES) { i ->
            val z = if (i % 2 == 0) 9.8 - 2.5 else 9.8 + 2.5
            doubleArrayOf(0.0, 0.0, z, 0.0, 0.0, 9.8, 0.0, 0.0, 0.0)
        }
        assertFalse(computeIsStationary(rows))
    }

    @Test
    fun `missing gravity-gyro columns fall back to default gravity 0,0,9,8`() {
        val rows = buildRows(STATIONARY_CHECK_SAMPLES) { doubleArrayOf(0.0, 0.0, 9.8) }
        assertTrue(computeIsStationary(rows))
    }
}
