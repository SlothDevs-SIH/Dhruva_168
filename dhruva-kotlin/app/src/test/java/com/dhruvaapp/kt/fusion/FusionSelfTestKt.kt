package com.dhruvaapp.kt.fusion

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * JUnit port of app/src/fusion/selfTest.ts's 5 scenarios — per the
 * migration plan, this is the hard acceptance gate for the fusion port:
 * the port is not "done" until all 5 are green, before a single real
 * sensor reading touches UnscentedFusionFilter. Same numeric parameters
 * and tolerances as the TS source; see that file for the full narrative
 * behind each regression (2026-09-07 covariance-collapse crash for #4,
 * the sigma-point directional-bias bug for #5).
 */
class FusionSelfTestKt {

    // Scenario 1: driving due north at a constant 10 m/s for 10s with no
    // GPS — pure dead reckoning should land close to (0, 100). headingRad
    // is a compass bearing (0=North, clockwise), matching
    // computeAndroidCompassAzimuth() in OrientationFilter.
    @Test
    fun scenario1_straightLineDeadReckoning() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        repeat(100) {
            f.predict(0.0 /* due north */, dt)
            f.updateVelocityObservation(10.0, 1.0)
        }
        val s = f.getState()
        assertTrue("x should stay near 0, got ${s.x}", abs(s.x) < 1)
        assertTrue("y should be near 100, got ${s.y}", abs(s.y - 100) < 5)
        assertTrue("v should converge near 10, got ${s.v}", abs(s.v - 10) < 1)
    }

    // Scenario 2: uncertainty grows during a GNSS outage, then shrinks the
    // instant a GPS correction arrives — the confidence-circle behavior
    // the UI depends on.
    @Test
    fun scenario2_uncertaintyGrowsThenShrinks() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val uncertaintyBefore = f.getPositionUncertaintyMetres()
        repeat(50) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(10.0, 1.0)
        }
        val uncertaintyDuringOutage = f.getPositionUncertaintyMetres()
        assertTrue(
            "uncertainty should grow with no GPS: before=$uncertaintyBefore during=$uncertaintyDuringOutage",
            uncertaintyDuringOutage > uncertaintyBefore,
        )

        f.updateGpsPosition(f.getState().x, f.getState().y, 3.0)
        val uncertaintyAfterFix = f.getPositionUncertaintyMetres()
        assertTrue(
            "uncertainty should shrink after a GPS fix: during=$uncertaintyDuringOutage after=$uncertaintyAfterFix",
            uncertaintyAfterFix < uncertaintyDuringOutage,
        )
    }

    // Scenario 3: re-acquisition doesn't snap — a single GPS fix
    // disagreeing by 80m after a long outage should pull the estimate
    // partway, not all the way, on the very first correction.
    @Test
    fun scenario3_reacquisitionEasesInPartway() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        repeat(300) { // 30s of dead reckoning growing uncertainty
            f.predict(0.0, dt)
            f.updateVelocityObservation(10.0, 1.0)
        }
        val beforeFix = f.getState()
        val trueX = beforeFix.x + 80 // GPS disagrees by 80m
        f.updateGpsPosition(trueX, beforeFix.y, 5.0)
        val afterFix = f.getState()
        val movedBy = afterFix.x - beforeFix.x
        assertTrue(
            "should ease in partway, not snap fully: moved ${movedBy}m of 80m",
            movedBy > 0 && movedBy < 80,
        )
    }

    // Scenario 4: REGRESSION TEST for the 2026-09-07 on-device crash.
    // Minutes of stationary ticks (v=0 observations, repeated GPS fixes at
    // the same true location) must NOT collapse position uncertainty so
    // far that GPS loses the ability to correct a real error.
    @Test
    fun scenario4_stationaryDoesNotCollapseCovariance() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        // 2 minutes stationary at the true origin, GPS confirming (0,0)
        // every tick.
        repeat(1200) {
            f.predict(0.0, dt)
            f.updateVelocityObservation(0.0, 4.0)
            f.updateGpsPosition(0.0, 0.0, 100.0) // ~10m accuracy fix
        }
        val uncertaintyAfterLongStationary = f.getPositionUncertaintyMetres()
        assertTrue(
            "after 2min stationary, position uncertainty shouldn't collapse near zero: got $uncertaintyAfterLongStationary",
            uncertaintyAfterLongStationary > 1,
        )

        // Inject a large synthetic drift and confirm a single subsequent
        // GPS fix still meaningfully corrects it, rather than being
        // powerless against a near-zero-covariance filter.
        val before = f.getState()
        val driftedX = before.x + 900
        f.updateGpsPosition(driftedX, before.y, 100.0)
        val after = f.getState()
        val corrected = after.x - before.x
        assertTrue(
            "GPS should still meaningfully correct position after a long stationary run, not be powerless: corrected only ${corrected}m of 900m",
            corrected > 50,
        )
    }

    // Scenario 5: REGRESSION TEST for a directional-bias bug (2026-09-08):
    // an earlier predict() clamped each sigma point's speed to 0 below the
    // stationary deadband *inside* the process function, biasing the
    // recombined mean forward every tick even at true mean speed ~0.
    // Simulates noisy near-zero velocity observations (some ticks above
    // the 0.25 deadband, some below, mean ~0) with a fixed heading, and
    // asserts position stays essentially put rather than creeping.
    @Test
    fun scenario5_noPerSigmaPointDirectionalBias() {
        val f = UnscentedFusionFilter()
        val dt = 0.1
        val headingRad = PI / 4 // fixed, arbitrary non-cardinal heading
        repeat(300) { i ->
            // Oscillates just above and below the 0.25 m/s deadband,
            // averaging ~0.
            val noisyV = 0.2 + 0.15 * sin(i * 0.7)
            f.predict(headingRad, dt)
            f.updateVelocityObservation(noisyV, 1.0)
        }
        val s = f.getState()
        val driftDistance = sqrt(s.x * s.x + s.y * s.y)
        // Bound, not zero — see selfTest.ts's comment: this is a
        // deliberately adversarial 30s stress test, not a claim that
        // position must never move at all.
        assertTrue(
            "position shouldn't creep forward from asymmetric deadband clamping: drifted ${driftDistance}m",
            driftDistance < 10,
        )
    }
}
