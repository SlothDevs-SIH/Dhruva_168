package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsCourseReliabilityTest {

    @Test
    fun `phone lying still - jitter is not a course`() {
        // 1 m of jitter in 1 s (the case seen on the phone), no Doppler speed.
        assertFalse(isGpsCourseReliable(dopplerSpeedMs = 0.0, hasBearing = false, displacementM = 1.0, dtSec = 1.0, accuracyM = 5.0))
        assertFalse(isGpsCourseReliable(dopplerSpeedMs = null, hasBearing = false, displacementM = 1.2, dtSec = 1.0, accuracyM = 5.0))
        // Even a bigger jump inside the fix's own accuracy is still jitter.
        assertFalse(isGpsCourseReliable(dopplerSpeedMs = 0.3, hasBearing = true, displacementM = 6.0, dtSec = 1.0, accuracyM = 10.0))
    }

    @Test
    fun `shuffling around slowly uses the compass, not GPS course`() {
        assertFalse(isGpsCourseReliable(dopplerSpeedMs = 0.5, hasBearing = true, displacementM = 0.6, dtSec = 1.0, accuracyM = 5.0))
    }

    @Test
    fun `crawling in traffic keeps the GPS course via Doppler speed`() {
        assertTrue(isGpsCourseReliable(dopplerSpeedMs = 1.0, hasBearing = true, displacementM = 1.0, dtSec = 1.0, accuracyM = 5.0))
    }

    @Test
    fun `driving - Doppler speed with bearing is a course`() {
        assertTrue(isGpsCourseReliable(dopplerSpeedMs = 8.0, hasBearing = true, displacementM = 8.0, dtSec = 1.0, accuracyM = 5.0))
    }

    @Test
    fun `no Doppler speed but a clear displacement is a course`() {
        assertTrue(isGpsCourseReliable(dopplerSpeedMs = null, hasBearing = false, displacementM = 20.0, dtSec = 2.0, accuracyM = 5.0))
    }
}
