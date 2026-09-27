package com.dhruvaapp.kt.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HmmMapMatcherTest {

    // Two parallel east-west roads ~12m apart (a realistic parallel
    // service-road/highway gap), both running through the same longitude
    // range — the exact ambiguous case nearest-point snapping handles
    // badly and HMM map matching exists to fix.
    private val roadA = listOf(73.0 to 19.0, 73.001 to 19.0, 73.002 to 19.0, 73.003 to 19.0)
    private val roadB = listOf(73.0 to 19.00011, 73.001 to 19.00011, 73.002 to 19.00011, 73.003 to 19.00011)
    private val roads = listOf(roadA, roadB)

    // --- generateMapMatchCandidates -------------------------------------

    @Test
    fun `generateMapMatchCandidates finds candidates on both nearby parallel roads`() {
        val candidates = generateMapMatchCandidates(LatLon(19.00005, 73.0015), roads, maxCandidates = 5, searchRadiusM = 50.0)
        assertEquals(2, candidates.size)
        assertTrue(candidates.any { it.roadLineIndex == 0 })
        assertTrue(candidates.any { it.roadLineIndex == 1 })
    }

    @Test
    fun `generateMapMatchCandidates excludes roads outside the search radius`() {
        val farRoad = listOf(74.0 to 20.0, 74.001 to 20.0)
        val candidates = generateMapMatchCandidates(LatLon(19.0, 73.0015), roads + listOf(farRoad), searchRadiusM = 50.0)
        assertTrue(candidates.none { it.roadLineIndex == 2 })
    }

    @Test
    fun `generateMapMatchCandidates respects maxCandidates and returns closest first`() {
        val candidates = generateMapMatchCandidates(LatLon(19.00005, 73.0015), roads, maxCandidates = 1, searchRadiusM = 50.0)
        assertEquals(1, candidates.size)
        // Closer to roadA (19.0) than roadB (19.00011) from 19.00005.
        assertEquals(0, candidates[0].roadLineIndex)
    }

    @Test
    fun `generateMapMatchCandidates returns empty for a line with fewer than 2 points`() {
        val candidates = generateMapMatchCandidates(LatLon(19.0, 73.0), listOf(listOf(73.0 to 19.0)))
        assertTrue(candidates.isEmpty())
    }

    // --- HmmMapMatcher ---------------------------------------------------

    @Test
    fun `match returns null when no road is within range`() {
        val matcher = HmmMapMatcher()
        val result = matcher.match(LatLon(25.0, 80.0), roads)
        assertNull(result)
    }

    @Test
    fun `match snaps onto a road on the very first observation`() {
        val matcher = HmmMapMatcher()
        val result = matcher.match(LatLon(19.00002, 73.0005), roads)
        assertTrue(result != null)
        // Within a few metres of the actual road latitude.
        assertEquals(19.0, result!!.lat, 0.0005)
    }

    @Test
    fun `a sustained sequence of observations on road A stays matched to road A despite jitter toward road B`() {
        // The real scenario this exists for: a vehicle genuinely driving
        // along roadA, with realistic GPS noise that occasionally lands
        // closer to roadB than roadA on any single tick. Naive
        // nearest-point snapping flips to roadB on those ticks; HMM
        // matching's transition cost should keep it on roadA because nothing
        // about the sequence is consistent with actually being on roadB.
        val matcher = HmmMapMatcher()
        val jitterPattern = doubleArrayOf(0.0, 0.00003, -0.00002, 0.00007, 0.00001, -0.00001, 0.00006, 0.0)
        var matchedToB = 0
        var lastResult: LatLon? = null
        for (i in 0..30) {
            val lon = 73.0 + i * 0.0001
            val jitter = jitterPattern[i % jitterPattern.size]
            val observation = LatLon(19.0 + jitter, lon)
            val result = matcher.match(observation, roads)
            assertTrue("expected a match within range at step $i", result != null)
            lastResult = result
            // roadB sits at 19.00011; anything strictly closer to roadB's
            // latitude than roadA's counts as "matched to B" for this check.
            if (kotlin.math.abs(result!!.lat - 19.00011) < kotlin.math.abs(result.lat - 19.0)) {
                matchedToB++
            }
        }
        assertEquals(0, matchedToB)
        assertTrue(lastResult != null)
    }

    @Test
    fun `reset clears history so the next match ignores prior state`() {
        val matcher = HmmMapMatcher()
        matcher.match(LatLon(19.00002, 73.0005), roads)
        matcher.reset()
        // After reset, a single far-away, in-range observation should still
        // resolve on its own emission probability alone, not throw or use
        // stale transition state from before the reset.
        val result = matcher.match(LatLon(19.00002, 73.0025), roads)
        assertTrue(result != null)
    }

    @Test
    fun `an out-of-range observation resets the trellis so a later in-range one is not penalised by stale history`() {
        val matcher = HmmMapMatcher()
        matcher.match(LatLon(19.00002, 73.0005), roads)
        val outOfRange = matcher.match(LatLon(25.0, 80.0), roads)
        assertNull(outOfRange)
        val backInRange = matcher.match(LatLon(19.00002, 73.0015), roads)
        assertTrue(backInRange != null)
    }
}
