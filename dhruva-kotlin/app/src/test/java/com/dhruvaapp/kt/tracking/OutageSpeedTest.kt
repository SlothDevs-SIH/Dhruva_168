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
    fun `GPS+ML outage speed blends held speed with the offset-corrected model`() {
        val learned = MODEL_OFFSET_MIN_LEARNED_S
        // Held 10 m/s; model reads 18 on a phone whose offset is +6 -> 12 corrected.
        assertEquals(0.5 * 10 + 0.5 * 12, blendedOutageSpeedMs(10.0, 18.0, 6.0, 0, learned), 1e-9)
        // A confirmed stop still wins.
        assertEquals(0.0, blendedOutageSpeedMs(10.0, 18.0, 6.0, OUTAGE_STOP_CONFIRM_TICKS, learned), 1e-9)
        // No model output: held speed only; corrected speed never negative.
        assertEquals(10.0, blendedOutageSpeedMs(10.0, null, 6.0, 0, learned), 1e-9)
        assertEquals(5.0, blendedOutageSpeedMs(10.0, 2.0, 6.0, 0, learned), 1e-9)
    }

    @Test
    fun `held speed mixes the last reading with the 30 s average`() {
        val w = RecentSpeedWindow(HOLD_AVERAGE_WINDOW_MS)
        // 20 s stopped at a signal, then 10 s at 10 m/s: mean over 30 s = 10/3.
        var t = 0L
        repeat(200) { w.add(t, 0.0); t += 100 }
        repeat(100) { w.add(t, 10.0); t += 100 }
        val mean = w.mean(t)!!
        assertEquals(10.0 / 3, mean, 0.05)
        assertEquals(0.5 * 10 + 0.5 * mean, holdSpeedMs(10.0, mean), 1e-9)
        // Older samples fall out of the window.
        repeat(300) { w.add(t, 10.0); t += 100 }
        assertEquals(10.0, w.mean(t)!!, 1e-9)
    }

    @Test
    fun `without a learned offset the raw model is not used`() {
        // The reported bug: still phone (held 0), raw model 47 km/h, offset
        // never learned -> showed ~24 km/h. Must stay at the held speed.
        assertEquals(0.0, blendedOutageSpeedMs(0.0, 47 / 3.6, 0.0, 0, offsetLearnedS = 0.0), 1e-9)
        assertEquals(10.0, blendedOutageSpeedMs(10.0, 47 / 3.6, 0.0, 0, offsetLearnedS = 59.0), 1e-9)
    }

    @Test
    fun `model offset converges to the phone's steady model-minus-GPS difference`() {
        var offset = 0.0
        repeat(3000) { offset = updatedModelOffsetMs(offset, modelMs = 17.0, gpsMs = 12.0, dtS = 0.1) } // 5 min
        assertEquals(5.0, offset, 0.01)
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
