package com.dhruvaapp.kt.tracking

import android.hardware.SensorManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadingTrustTest {

    @Test
    fun `a GPS course is always trusted`() {
        assertTrue(isHeadingTrusted(true, SensorManager.SENSOR_STATUS_UNRELIABLE, 170.0))
    }

    @Test
    fun `a disturbed compass alone is not trusted`() {
        // The "Calibrate compass" case next to a laptop.
        assertFalse(isHeadingTrusted(false, SensorManager.SENSOR_STATUS_ACCURACY_LOW, null))
        assertFalse(isHeadingTrusted(false, SensorManager.SENSOR_STATUS_UNRELIABLE, 5.0))
    }

    @Test
    fun `a good compass is trusted unless Android reports a large error`() {
        assertTrue(isHeadingTrusted(false, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, null))
        assertTrue(isHeadingTrusted(false, SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM, 12.0))
        assertFalse(isHeadingTrusted(false, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, 90.0))
    }
}
