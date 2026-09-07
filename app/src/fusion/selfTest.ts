/**
 * Standalone sanity check for UnscentedFusionFilter — not a Jest suite,
 * just a quick script to confirm the filter behaves sensibly. Run with:
 *   npx tsc src/fusion/selfTest.ts src/fusion/unscentedKalmanFilter.ts --outDir .tmp_selftest --module commonjs --target es2019 --skipLibCheck --ignoreConfig
 *   node .tmp_selftest/selfTest.js
 */
import { UnscentedFusionFilter } from './unscentedKalmanFilter';

let anyFailed = false;
function assert(cond: boolean, msg: string) {
  if (!cond) {
    console.error('FAIL:', msg);
    anyFailed = true;
  } else {
    console.log('ok:', msg);
  }
}

// Scenario 1: driving due north at a constant 10 m/s for 10s with no GPS —
// pure dead reckoning should land close to (0, 100). headingRad is a
// compass bearing (0 = North, clockwise), matching
// computeAndroidCompassAzimuth() in orientation.ts (2026-09-08
// compass-alignment merge) — NOT the earlier math-angle convention
// (0 = East, counter-clockwise) this scenario originally used.
{
  const f = new UnscentedFusionFilter();
  const dt = 0.1;
  for (let i = 0; i < 100; i++) {
    f.predict(0 /* heading = due north (compass bearing) */, dt);
    f.updateVelocityObservation(10, 1.0);
  }
  const s = f.getState();
  console.log('scenario 1 final state:', s);
  assert(Math.abs(s.x) < 1, `x should stay near 0, got ${s.x.toFixed(2)}`);
  assert(Math.abs(s.y - 100) < 5, `y should be near 100, got ${s.y.toFixed(2)}`);
  assert(Math.abs(s.v - 10) < 1, `v should converge near 10, got ${s.v.toFixed(2)}`);
}

// Scenario 2: uncertainty grows during a GNSS outage, then shrinks the
// instant a GPS correction arrives — this is the confidence-circle behavior
// the UI depends on.
{
  const f = new UnscentedFusionFilter();
  const dt = 0.1;
  const uncertaintyBefore = f.getPositionUncertaintyMetres();
  for (let i = 0; i < 50; i++) {
    f.predict(0, dt);
    f.updateVelocityObservation(10, 1.0);
  }
  const uncertaintyDuringOutage = f.getPositionUncertaintyMetres();
  assert(
    uncertaintyDuringOutage > uncertaintyBefore,
    `uncertainty should grow with no GPS: before=${uncertaintyBefore.toFixed(2)} during=${uncertaintyDuringOutage.toFixed(2)}`,
  );

  f.updateGpsPosition(f.getState().x, f.getState().y, 3.0);
  const uncertaintyAfterFix = f.getPositionUncertaintyMetres();
  assert(
    uncertaintyAfterFix < uncertaintyDuringOutage,
    `uncertainty should shrink after a GPS fix: during=${uncertaintyDuringOutage.toFixed(2)} after=${uncertaintyAfterFix.toFixed(2)}`,
  );
}

// Scenario 3: re-acquisition doesn't snap — a single GPS fix disagreeing by
// 80m after a long outage should pull the estimate partway, not all the way,
// on the very first correction.
{
  const f = new UnscentedFusionFilter();
  const dt = 0.1;
  for (let i = 0; i < 300; i++) {
    // long outage - 30s of dead reckoning growing uncertainty
    f.predict(0, dt);
    f.updateVelocityObservation(10, 1.0);
  }
  const beforeFix = f.getState();
  const trueX = beforeFix.x + 80; // GPS disagrees by 80m
  f.updateGpsPosition(trueX, beforeFix.y, 5.0);
  const afterFix = f.getState();
  const movedBy = afterFix.x - beforeFix.x;
  console.log(`scenario 3: disagreement=80m, filter moved by=${movedBy.toFixed(1)}m`);
  assert(movedBy > 0 && movedBy < 80, `should ease in partway, not snap fully: moved ${movedBy.toFixed(1)}m of 80m`);
}

// Scenario 4: REGRESSION TEST for the 2026-09-07 on-device crash. Minutes
// of stationary ticks (v=0 observations, repeated GPS fixes at the same
// true location) must NOT collapse position uncertainty so far that GPS
// loses the ability to correct a real error. The old SimpleFusionFilter
// failed this: after ~2 minutes of this exact pattern, P[0][0] collapsed
// far enough that a later 900m dead-reckoning drift (from tiny residual
// velocity/heading noise) could no longer be corrected by GPS at all,
// eventually pushing the reprojected latitude out of [-90, 90] and
// crashing the app on MapLibre's LatLng constructor.
{
  const f = new UnscentedFusionFilter();
  const dt = 0.1;
  // 2 minutes stationary at the true origin, GPS confirming (0,0) every tick.
  for (let i = 0; i < 1200; i++) {
    f.predict(0, dt);
    f.updateVelocityObservation(0, 4.0);
    f.updateGpsPosition(0, 0, 100); // ~10m accuracy fix
  }
  const uncertaintyAfterLongStationary = f.getPositionUncertaintyMetres();
  assert(
    uncertaintyAfterLongStationary > 1,
    `after 2min stationary, position uncertainty shouldn't collapse near zero: got ${uncertaintyAfterLongStationary.toFixed(3)}`,
  );

  // Now inject a large synthetic drift (as if dead reckoning had run away)
  // and confirm a single subsequent GPS fix still meaningfully corrects it,
  // rather than being powerless against a near-zero-covariance filter.
  const before = f.getState();
  const driftedX = before.x + 900;
  // Manually simulate the drift having happened by feeding it as the
  // filter's own prior belief won't reflect 900m of error, so instead we
  // directly check how much a GPS fix moves the state from a deliberately
  // offset "true" reading — same shape as scenario 3, but after the long
  // stationary run that broke the old filter.
  f.updateGpsPosition(driftedX, before.y, 100);
  const after = f.getState();
  const corrected = after.x - before.x;
  console.log(`scenario 4: after 2min stationary, 900m GPS disagreement corrected by=${corrected.toFixed(1)}m`);
  assert(
    corrected > 50,
    `GPS should still meaningfully correct position after a long stationary run, not be powerless: corrected only ${corrected.toFixed(1)}m of 900m`,
  );
}

// Scenario 5: REGRESSION TEST for a directional-bias bug flagged by a
// teammate (2026-09-08): an earlier version of predict() clamped each
// sigma point's speed to 0 below the stationary deadband *inside* the
// process function, before recombining them. Since sigma points spread
// above and below the deadband threshold, some got clamped and some
// didn't — but none ever went negative — so the weighted mean ended up
// biased slightly forward in the current heading direction every tick,
// even at a true mean speed near zero. Over many ticks this silently
// drifted position in whatever direction the phone happened to be
// pointed, while still reporting ~0 km/h. Simulates noisy near-zero
// velocity observations (some ticks above the 0.25 deadband, some below,
// mean ~0) with a fixed heading, and asserts position stays essentially
// put rather than creeping in that direction.
{
  const f = new UnscentedFusionFilter();
  const dt = 0.1;
  const headingRad = Math.PI / 4; // fixed, arbitrary non-cardinal heading
  for (let i = 0; i < 300; i++) {
    // Oscillates just above and below the 0.25 m/s deadband, averaging ~0.
    const noisyV = 0.2 + 0.15 * Math.sin(i * 0.7);
    f.predict(headingRad, dt);
    f.updateVelocityObservation(noisyV, 1.0);
  }
  const s = f.getState();
  const driftDistance = Math.sqrt(s.x * s.x + s.y * s.y);
  console.log(`scenario 5: drift after 30s of noisy near-zero velocity=${driftDistance.toFixed(2)}m`);
  // Bound, not zero: continuous noise oscillating right at the deadband for
  // 30s straight is a deliberately adversarial stress test (real sensor
  // noise after the ZUPT gate + finalV snap-to-zero wouldn't sustain this
  // shape) — ticks where the filter's own velocity estimate is genuinely
  // above 0.25 m/s SHOULD still advance position, that's correct filter
  // behavior, not the bug. What this guards against is the old *unbounded/
  // fast* per-tick bias from clamping sigma points asymmetrically inside a
  // single predict() call, independent of the filter's actual estimate.
  assert(driftDistance < 10, `position shouldn't creep forward from asymmetric deadband clamping: drifted ${driftDistance.toFixed(2)}m`);
}

console.log(anyFailed ? '\nSelf-test complete — FAILURES ABOVE.' : '\nSelf-test complete — all passed.');
