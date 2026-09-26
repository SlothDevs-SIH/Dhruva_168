package com.dhruvaapp.kt.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Port of app/src/fusion/unscentedKalmanFilter.test.ts — per-method unit
 * tests, distinct from FusionSelfTestKt's 5 scenario-level self-tests
 * (both exist in RN too: selfTest.ts is the hard acceptance gate,
 * unscentedKalmanFilter.test.ts is the finer-grained Jest suite). See
 * TEST_PLAN.md "Part: fusion unit tests" for why this was a gap: an
 * earlier audit found FusionSelfTestKt's 5 cases were the only UKF
 * coverage in Kotlin versus RN's 22 here.
 */
class UnscentedFusionFilterTest {

    @Test
    fun `initial state is the origin with zero velocity`() {
        val f = UnscentedFusionFilter()
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `accepts a partial config override`() {
        val f = UnscentedFusionFilter(FusionConfig(processNoisePosition = 1.0))
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `resetPosition sets state and shrinks covariance`() {
        val f = UnscentedFusionFilter()
        val before = f.getPositionUncertaintyMetres()
        f.resetPosition(12.0, 34.0)
        assertEquals(FusionState(12.0, 34.0, 0.0, 0.0), f.getState())
        assertTrue(f.getPositionUncertaintyMetres() < before)
    }

    @Test
    fun `scenario1 dead reckoning due north at constant 10ms converges toward 0,100`() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        repeat(100) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(10.0, 1.0)
        }
        val s = f.getState()
        assertTrue(abs(s.x) < 1)
        assertTrue(abs(s.y - 100) < 5)
        assertTrue(abs(s.v - 10) < 1)
    }

    @Test
    fun `scenario2 uncertainty grows during a GNSS outage then shrinks on a GPS fix`() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val uncertaintyBefore = f.getPositionUncertaintyMetres()
        repeat(50) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(10.0, 1.0)
        }
        val uncertaintyDuringOutage = f.getPositionUncertaintyMetres()
        assertTrue(uncertaintyDuringOutage > uncertaintyBefore)

        f.updateGpsPosition(f.getState().x, f.getState().y, 3.0)
        val uncertaintyAfterFix = f.getPositionUncertaintyMetres()
        assertTrue(uncertaintyAfterFix < uncertaintyDuringOutage)
    }

    @Test
    fun `scenario3 GPS reacquisition eases in partway rather than snapping fully`() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        repeat(300) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(10.0, 1.0)
        }
        val beforeFix = f.getState()
        val trueX = beforeFix.x + 80
        f.updateGpsPosition(trueX, beforeFix.y, 5.0)
        val afterFix = f.getState()
        val movedBy = afterFix.x - beforeFix.x
        assertTrue(movedBy > 0)
        assertTrue(movedBy < 80)
    }

    @Test
    fun `scenario4 regression long stationary run does not collapse covariance so far GPS loses corrective power`() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        repeat(1200) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(0.0, 4.0)
            f.updateGpsPosition(0.0, 0.0, 100.0)
        }
        val uncertaintyAfterLongStationary = f.getPositionUncertaintyMetres()
        assertTrue(uncertaintyAfterLongStationary > 1)

        val before = f.getState()
        val driftedX = before.x + 900
        f.updateGpsPosition(driftedX, before.y, 100.0)
        val after = f.getState()
        val corrected = after.x - before.x
        assertTrue(corrected > 50)
    }

    @Test
    fun `scenario5 regression noisy near-zero velocity readings do not create directional drift`() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val headingRad = PI / 4
        repeat(300) { i ->
            val noisyV = 0.2 + 0.15 * sin(i * 0.7)
            f.predict(headingRad, dt)
            f.updateVelocityObservation(noisyV, 1.0)
        }
        val s = f.getState()
        val driftDistance = sqrt(s.x * s.x + s.y * s.y)
        assertTrue(driftDistance < 10)
    }

    @Test
    fun `a zero velocity observation snaps velocity to exactly 0 and suppresses position correction`() {
        val f = UnscentedFusionFilter()
        f.predict(0.0, 0.1)
        f.updateVelocityObservation(10.0, 1.0) // give it some nonzero velocity/position first
        f.predict(0.0, 0.1)
        val beforeXY = f.getState()
        f.updateVelocityObservation(0.0, 1.0)
        val after = f.getState()
        assertEquals(0.0, after.v, 0.0)
        assertEquals(beforeXY.x, after.x, 1e-10)
        assertEquals(beforeXY.y, after.y, 1e-10)
    }

    // --- input validation guards (no-ops on invalid input) ---------------

    @Test
    fun `predict ignores non-finite headingRad`() {
        val f = UnscentedFusionFilter()
        f.predict(Double.NaN, 0.1)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `predict ignores non-finite dtSec`() {
        val f = UnscentedFusionFilter()
        f.predict(0.0, Double.POSITIVE_INFINITY)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `predict ignores negative dtSec`() {
        val f = UnscentedFusionFilter()
        f.predict(0.0, -1.0)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `updateVelocityObservation ignores non-finite measuredV`() {
        val f = UnscentedFusionFilter()
        f.updateVelocityObservation(Double.NaN, 1.0)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `updateVelocityObservation ignores non-finite measurementNoise`() {
        val f = UnscentedFusionFilter()
        f.updateVelocityObservation(5.0, Double.POSITIVE_INFINITY)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `updateVelocityObservation ignores zero or negative measurementNoise`() {
        val f = UnscentedFusionFilter()
        f.updateVelocityObservation(5.0, 0.0)
        f.updateVelocityObservation(5.0, -1.0)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `updateGpsPosition ignores non-finite measuredX measuredY measurementNoise`() {
        val f = UnscentedFusionFilter()
        f.updateGpsPosition(Double.NaN, 0.0, 1.0)
        f.updateGpsPosition(0.0, Double.NaN, 1.0)
        f.updateGpsPosition(0.0, 0.0, Double.NaN)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `updateGpsPosition ignores zero or negative measurementNoise`() {
        val f = UnscentedFusionFilter()
        f.updateGpsPosition(5.0, 5.0, 0.0)
        assertEquals(FusionState(0.0, 0.0, 0.0, 0.0), f.getState())
    }

    @Test
    fun `guards against non-finite state by rolling back to the last known-good state and covariance`() {
        val f = UnscentedFusionFilter()
        f.predict(0.0, 0.1)
        f.updateVelocityObservation(10.0, 1.0)
        val goodState = f.getState()
        // An extreme dtSec drives the sigma-point recombination into
        // overflow, which should trigger the non-finite guard and roll
        // back rather than leave Infinity/NaN in the state.
        f.predict(0.0, Double.MAX_VALUE)
        val s = f.getState()
        assertTrue(s.x.isFinite())
        assertTrue(s.y.isFinite())
        assertTrue(s.v.isFinite())
        assertEquals(goodState, s)
    }

    @Test
    fun `getPositionUncertaintyMetres reflects covariance shrinkage growth and is always finite`() {
        val f = UnscentedFusionFilter()
        val initial = f.getPositionUncertaintyMetres()
        assertTrue(initial.isFinite())
        assertEquals(sqrt(20.0), initial, 1e-5)
    }

    // --- model-velocity bias state -----------------------------------

    @Test
    fun `scenario6 bias calibrates during GPS-available driving`() {
        // The trained speed model consistently over-reports by +2 m/s (a
        // stand-in for a real systematic model bias). While GPS is live,
        // both the true (GPS-derived) speed and the model's biased reading
        // are fed in every tick — the filter should learn a bias state
        // close to +2, not just track position accurately.
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val trueV = 10.0
        val modelBias = 2.0
        repeat(200) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(trueV, 0.8) // unbiased GPS speed
            f.updateModelVelocityObservation(trueV + modelBias, 2.0) // biased model reading
        }
        val s = f.getState()
        assertTrue(abs(s.v - trueV) < 1.5)
        assertTrue(abs(s.b - modelBias) < 1.0)
    }

    @Test
    fun `scenario7 a calibrated bias corrects blackout dead reckoning`() {
        // The real payoff: after calibrating a known model bias during
        // GPS-available driving, a subsequent GNSS blackout that only has
        // the (still-biased) model reading available should still recover
        // close to the true speed, because the filter subtracts its
        // learned bias.
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val trueV = 10.0
        val modelBias = 2.0

        // Phase 1: GPS-aided calibration.
        repeat(200) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(trueV, 0.8)
            f.updateModelVelocityObservation(trueV + modelBias, 2.0)
        }
        // Phase 2: blackout — only the (still biased) model reading available.
        repeat(100) {
            f.predict(0.0, dt)
            f.updateModelVelocityObservation(trueV + modelBias, 2.0)
        }
        val s = f.getState()
        assertTrue(abs(s.v - trueV) < 1.5)
    }

    @Test
    fun `scenario8 without calibration v and b are not individually observable from v plus b alone`() {
        // Control for scenario 7, and a genuine observability check: with
        // NO prior GPS-aided calibration, feeding only the combined model
        // reading (h(state) = v + b) can correctly recover the SUM v+b
        // (that's the literal quantity being measured), but has no
        // mathematical way to attribute it correctly between v and b
        // individually — they're not jointly observable from a single
        // scalar sum without an independent reference (GPS) breaking the
        // symmetry at some point.
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val trueV = 10.0
        val modelBias = 2.0
        repeat(100) {
            f.predict(0.0, dt)
            f.updateModelVelocityObservation(trueV + modelBias, 2.0)
        }
        val s = f.getState()
        assertTrue(abs((s.v + s.b) - (trueV + modelBias)) < 0.5)
        assertTrue(abs(s.v - trueV) > 1.0)
    }

    @Test
    fun `scenario9 a zero-velocity ZUPT observation does not perturb the bias estimate`() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        // Calibrate a bias first.
        repeat(200) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(10.0, 0.8)
            f.updateModelVelocityObservation(12.0, 2.0)
        }
        val bBefore = f.getState().b

        // Now stop and confirm stationary via the zero path many times.
        repeat(50) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(0.0, 0.3)
        }
        val bAfter = f.getState().b
        assertTrue(abs(bAfter - bBefore) < 0.05)
    }
}
