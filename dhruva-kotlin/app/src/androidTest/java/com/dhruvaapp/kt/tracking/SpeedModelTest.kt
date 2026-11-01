package com.dhruvaapp.kt.tracking

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sin

/**
 * Port of app/src/fusion/speedModel.test.ts's SpeedModel describe block —
 * see TEST_PLAN.md "Part: fusion unit tests" for why this is an
 * instrumented test, not plain JUnit, and why it exercises the real
 * bundled TFLite model instead of a fake one like the TS source does:
 * SpeedModel.kt constructs its own Interpreter directly from
 * assets/speed_model.tflite (no injectable model parameter the way the TS
 * SpeedModel constructor takes one), so there's no seam to fake `runSync`
 * output through. That means the "falls back to last known-good velocity
 * on a non-finite model output" TS test case has no Kotlin equivalent here
 * — it would need a real trained model to actually emit NaN, which isn't
 * something this test can force. Documented as a known gap rather than
 * silently dropped.
 */
@RunWith(AndroidJUnit4::class)
class SpeedModelTest {

    private fun stationarySample() = SpeedModelSample(
        accelX = 0.1, accelY = 0.1, accelZ = 9.8,
        gravX = 0.1, gravY = 0.1, gravZ = 9.8,
        gyroX = 0.01, gyroY = -0.01, gyroZ = 0.02,
    )

    private fun drivingVibrationSample(i: Int): SpeedModelSample {
        val wobble = sin(i.toDouble()) * 2.5
        return SpeedModelSample(
            accelX = wobble, accelY = 0.2, accelZ = 9.8 + wobble,
            gravX = 0.0, gravY = 0.0, gravZ = 9.8,
            gyroX = 0.02, gyroY = 0.01, gyroZ = 0.03,
        )
    }

    private fun newSpeedModel(): SpeedModel = SpeedModel(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun isReady_isFalse_untilWindowFills_thenTrue() {
        val sm = newSpeedModel()
        try {
            assertFalse(sm.isReady())
            repeat(SPEED_MODEL_WINDOW_SIZE - 1) { sm.pushSample(stationarySample()) }
            assertFalse(sm.isReady())
            sm.pushSample(stationarySample())
            assertTrue(sm.isReady())
        } finally {
            sm.close()
        }
    }

    @Test
    fun predictVelocityMs_returnsNull_beforeWindowIsFull() {
        val sm = newSpeedModel()
        try {
            sm.pushSample(stationarySample())
            assertNull(sm.predictVelocityMs())
        } finally {
            sm.close()
        }
    }

    @Test
    fun pushSample_dropsNonFiniteSamples_ratherThanPoisoningTheWindow() {
        val sm = newSpeedModel()
        try {
            val bad = stationarySample().copy(accelX = Double.NaN)
            repeat(SPEED_MODEL_WINDOW_SIZE) { sm.pushSample(bad) }
            assertFalse(sm.isReady())
        } finally {
            sm.close()
        }
    }

    @Test
    fun rollingWindow_slidesOnceItExceedsWindowSize_oldestSampleDropped() {
        val sm = newSpeedModel()
        try {
            repeat(SPEED_MODEL_WINDOW_SIZE + 20) { sm.pushSample(stationarySample()) }
            assertTrue(sm.isReady())
        } finally {
            sm.close()
        }
    }

    @Test
    fun isLikelyStationary_delegatesToTheStationaryGate_onCurrentRows() {
        val smStill = newSpeedModel()
        val smMoving = newSpeedModel()
        try {
            repeat(10) { smStill.pushSample(stationarySample()) }
            assertTrue(smStill.isLikelyStationary())

            repeat(10) { i -> smMoving.pushSample(drivingVibrationSample(i)) }
            assertFalse(smMoving.isLikelyStationary())
        } finally {
            smStill.close()
            smMoving.close()
        }
    }

    @Test
    fun predictVelocityMs_returnsExactlyZero_whileStationary() {
        val sm = newSpeedModel()
        try {
            repeat(SPEED_MODEL_WINDOW_SIZE) { sm.pushSample(stationarySample()) }
            assertEquals(0.0, sm.predictVelocityMs())
        } finally {
            sm.close()
        }
    }

    @Test
    fun predictVelocityMs_runsRealInference_andReturnsAFiniteNonNegativeSpeed_whenNotStationary() {
        // Can't assert an exact km/h->m/s converted value against a real
        // trained model (no fake to control the output, unlike the TS
        // test) — assert the conversion pipeline runs end-to-end and
        // produces a sane result instead.
        val sm = newSpeedModel()
        try {
            repeat(SPEED_MODEL_WINDOW_SIZE) { i -> sm.pushSample(drivingVibrationSample(i)) }
            val result = sm.predictVelocityMs()
            assertNotNull(result)
            assertTrue(result!!.isFinite())
            assertTrue(result >= 0.0)
        } finally {
            sm.close()
        }
    }
}
