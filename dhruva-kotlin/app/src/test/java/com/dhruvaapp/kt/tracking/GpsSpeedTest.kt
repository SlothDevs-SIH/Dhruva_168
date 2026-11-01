package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsSpeedTest {

    @Test
    fun `indoor fix jump inside the accuracy bubbles is not speed`() {
        // Wi-Fi fix (30 m) then GPS fix (15 m), 25 m apart, 1 s apart:
        // the old rule reported 25 m/s = 90 km/h.
        assertNull(effectiveGpsSpeedMs(dopplerSpeedMs = null, displacementM = 25.0, dtSec = 1.0, accuracyM = 15.0, prevAccuracyM = 30.0))
    }

    @Test
    fun `receiver Doppler speed wins over displacement`() {
        assertEquals(0.0, effectiveGpsSpeedMs(dopplerSpeedMs = 0.0, displacementM = 25.0, dtSec = 1.0, accuracyM = 15.0, prevAccuracyM = 30.0)!!, 1e-9)
        assertEquals(12.0, effectiveGpsSpeedMs(dopplerSpeedMs = 12.0, displacementM = 11.0, dtSec = 1.0, accuracyM = 4.0, prevAccuracyM = 4.0)!!, 1e-9)
    }

    @Test
    fun `no Doppler but a jump well beyond the error still gives a speed`() {
        assertEquals(20.0, effectiveGpsSpeedMs(dopplerSpeedMs = null, displacementM = 40.0, dtSec = 2.0, accuracyM = 5.0, prevAccuracyM = 5.0)!!, 1e-9)
    }
}
