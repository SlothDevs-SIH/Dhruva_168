package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutageSpeedTest {

    @Test
    fun `speed is held through a tunnel, not faded to a constant`() {
        // Katraj tunnel: entered at ~55 km/h; the old logic settled at 25 km/h.
        val held = 55 / 3.6
        for (ticks in listOf(0, 5, OUTAGE_STOP_CONFIRM_TICKS - 1)) {
            assertEquals(held, outageSpeedMs(held, ticks), 1e-9)
        }
    }

    @Test
    fun `a confirmed stop zeroes the speed, a one-tick blip does not`() {
        assertEquals(0.0, outageSpeedMs(15.0, OUTAGE_STOP_CONFIRM_TICKS), 1e-9)
        assertEquals(15.0, outageSpeedMs(15.0, 1), 1e-9)
    }

    @Test
    fun `network fixes are ignored while GNSS tracking is recent`() {
        val lastAccurate = 1_000_000L
        assertTrue(shouldIgnoreCoarseFix(200.0, lastAccurate, lastAccurate + 60_000))
        assertFalse(shouldIgnoreCoarseFix(8.0, lastAccurate, lastAccurate + 60_000)) // real GPS
        assertFalse(shouldIgnoreCoarseFix(40.0, lastAccurate, lastAccurate + 60_000)) // weak but usable
    }

    @Test
    fun `network fixes are used when there never was GPS or it is long gone`() {
        assertFalse(shouldIgnoreCoarseFix(150.0, 0L, 5_000)) // indoors from app start
        assertFalse(shouldIgnoreCoarseFix(150.0, 1_000L, 1_000L + COARSE_FIX_IGNORE_MS + 1))
    }

    @Test
    fun `network fixes pull harder the longer GPS has been gone`() {
        // Just after losing GPS the estimate beats a +/-200 m network fix...
        assertTrue(networkFixGain(outageRadiusM(100.0), 200.0) < 0.03)
        // ...after 2 km of dead reckoning it no longer does.
        assertTrue(networkFixGain(outageRadiusM(2000.0), 200.0) > 0.4)
        assertEquals(0.5, networkFixGain(100.0, 100.0), 1e-9)
    }

    @Test
    fun `confidence radius grows with distance driven without GPS`() {
        assertEquals(5.0, outageRadiusM(0.0), 1e-9)
        assertEquals(5.0 + 0.25 * 800, outageRadiusM(800.0), 1e-9) // ~1 min at 50 km/h
    }
}
