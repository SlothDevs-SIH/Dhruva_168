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
// with steady, near-zero dynamic linear acceleration — should now be
// classified stationary. Gyro used to be a third disqualifying signal
// here (rotation alone would rule out "stationary"), but a teammate
// correctly flagged a real false-positive this caused: rotating the phone
// to calibrate/check the compass has negligible linear acceleration, so it
// isn't vehicle travel, but the old 3-signal AND-logic still called it
// "not stationary" purely from rotation — which meant the ZUPT gate
// happily trusted a garbage nonzero speed-model reading during a rotation
// event the model was never trained on either. Gyro was dropped from the
// gate; the two accel-based signals alone now decide "moving or not".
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

console.log(anyFailed ? '\nSelf-test complete — FAILURES ABOVE.' : '\nSelf-test complete — all passed.');
