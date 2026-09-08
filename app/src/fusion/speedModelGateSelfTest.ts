/**
 * Standalone sanity check for computeIsStationary() — same pattern as
 * unscentedKalmanFilter's selfTest.ts. Imports only stationaryGate.ts, which has
 * zero dependencies — NOT speedModel.ts, whose module also imports
 * react-native-fast-tflite, which pulls in React Native internals that
 * don't run under plain Node (require() always eagerly executes a
 * module's own top-level imports, so importing anything at all from
 * speedModel.ts would still trigger that failure).
 *
 * Run with:
 *   npx tsc src/fusion/speedModelGateSelfTest.ts src/fusion/stationaryGate.ts --outDir .tmp_selftest --module commonjs --target es2019 --skipLibCheck --ignoreConfig
 *   node .tmp_selftest/speedModelGateSelfTest.js
 *   rm -rf .tmp_selftest
 */
import { computeIsStationary } from './stationaryGate';

let anyFailed = false;
function assert(cond: boolean, msg: string) {
  if (!cond) {
    console.error('FAIL:', msg);
    anyFailed = true;
  } else {
    console.log('ok:', msg);
  }
}

function buildRows(n: number, sample: (i: number) => number[]): number[][] {
  const rows: number[][] = [];
  for (let i = 0; i < n; i++) {
    rows.push(sample(i));
  }
  return rows;
}

// Scenario 1: phone resting at an angle in a hand — near-constant gravity
// magnitude, tiny noise, near-zero gyro. This is exactly the case
// reproduced live on-device (Sept 6): should be classified stationary.
{
  const rows = buildRows(30, i => [
    0.4 + (i % 2 === 0 ? 0.02 : -0.02), 7.5, 6.0, // accel x,y,z
    0.4, 7.5, 6.0,                                 // gravity x,y,z
    0.01, -0.01, 0.02,                             // gyro x,y,z
  ]);
  assert(computeIsStationary(rows), 'stationary-in-hand case should be classified stationary');
}

// Scenario 2: real driving vibration — accel magnitude oscillating well
// beyond the noise floor. Should NOT be classified stationary.
{
  const rows = buildRows(30, i => {
    const wobble = Math.sin(i) * 2.5; // road/engine vibration on top of gravity
    return [wobble, 0.2, 9.8 + wobble, 0, 0, 9.8, 0.02, 0.01, 0.03];
  });
  assert(!computeIsStationary(rows), 'driving-vibration case should NOT be classified stationary');
}

// Scenario 3: phone rotating in place (e.g. turning to align a compass)
// with steady, near-zero dynamic linear acceleration — should be
// classified stationary. Gyro previously disqualified "stationary"
// outright whenever rotation was present (rotation alone would rule it
// out), which a teammate correctly flagged as a false positive: rotating
// the phone to calibrate/check the compass has negligible linear
// acceleration, so it isn't vehicle travel, but that logic still called it
// "not stationary" purely from rotation. Gyro's role has since been
// inverted (see scenario 5 below): it now CONFIRMS stationary when
// rotation is high, rather than ruling it out — so this case is
// classified stationary via that same gyro signal now, not despite it.
{
  const rows = buildRows(30, () => [0.1, 0.1, 9.8, 0.1, 0.1, 9.8, 0.8, 0.3, -0.5]);
  assert(computeIsStationary(rows), 'rotating-in-place case (no linear acceleration) SHOULD be classified stationary');
}

// Scenario 4: too few samples yet. The gate returns `true` (assume
// stationary) while its window is still filling, so a warm-up spike can't
// be mistaken for motion.
//
// Worth knowing: this branch never runs in production. SpeedModel.predict
// only calls the gate once its own 100-sample window is full, which is 10x
// the 10 samples this gate needs — so `rows.length < STATIONARY_CHECK_SAMPLES`
// is unreachable via the real call path and the choice here is
// theoretical either way.
{
  const rows = buildRows(5, () => [0, 0, 9.8, 0, 0, 9.8, 0, 0, 0]);
  assert(computeIsStationary(rows), 'too-few-samples case defaults to stationary while the window fills');
}

// Scenario 5: real bug reproduced (2026-09-08, live report) — rotating the
// phone in place while genuinely stationary made the fused position
// visibly shift. Root cause: fast rotation changes how gravity projects
// onto the phone's body-frame axes quickly enough that the separately
// filtered gravity sensor can lag the raw accelerometer's instantaneous
// reading, leaving a residual in the dynamic-acceleration subtraction that
// looks like real motion even with no translation at all -- modelled here
// directly as a dynamic-acceleration reading well past the threshold
// (standing in for that lag residual, whatever its exact magnitude on
// real hardware) paired with high rotation. Without the gyro override,
// this would be classified "moving" purely from the accel-based checks;
// with it, high rotation correctly identifies this as in-hand movement,
// not vehicle travel.
{
  const rows = buildRows(30, () => [2.0, 2.0, 9.8, 0, 0, 9.8, 1.2, 0.9, -1.1]);
  assert(computeIsStationary(rows), 'rotation-induced gravity-lag artifact should not be misread as real motion');
}

console.log(anyFailed ? '\nSelf-test complete — FAILURES ABOVE.' : '\nSelf-test complete — all passed.');
