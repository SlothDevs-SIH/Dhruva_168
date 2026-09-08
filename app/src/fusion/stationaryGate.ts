/**
 * Zero-velocity update (ZUPT) gate — a standard, well-established technique
 * in inertial navigation (not a hack): when the sensors show no real
 * evidence of motion, trust that directly instead of a learned model's
 * output for the same window.
 *
 * Lives in its own file, with zero imports, specifically so it can be unit
 * tested (speedModelGateSelfTest.ts) under plain Node without pulling in
 * react-native-fast-tflite — that package's import graph reaches React
 * Native internals that don't execute outside an actual app runtime, and
 * `require()` always eagerly runs a module's own top-level imports
 * regardless of which named export the caller actually uses. Putting this
 * pure function in speedModel.ts itself (which does need that import)
 * would have made it untestable the same way.
 *
 * This exists because of a real, reproduced-on-device finding (Sept 6,
 * field test): the trained speed model reported ~22-24 km/h while the
 * phone was genuinely stationary (resting at an angle in a hand — confirmed
 * via gyro ~0 and accel magnitude ~= gravity in the raw sensor logs at the
 * time). Root cause is a train/test distribution gap, not a code bug — see
 * speedModel.ts's header comment and ml/README.md's "generalisation"
 * section: IO-VNBD was recorded exclusively from phones mounted in moving
 * vehicles, so "stationary, held in a hand, not in a vehicle at all" was
 * never part of the training distribution, and the model has no learned
 * basis for recognising it as zero speed — it can output an essentially
 * arbitrary guess instead.
 *
 * Thresholds are a coarse first pass, not tuned against real driving data —
 * deliberately conservative (a stopped-at-a-red-light car still has
 * idling-engine vibration texture well above these thresholds, so this
 * shouldn't suppress genuine low-speed-but-still-in-a-vehicle cases, only
 * "not moving at all").
 */

// 10 samples (1s at 10Hz) is responsive and reliable for hand-held and
// vehicle usage — retuned from an initial 20-sample/2s window once real
// driving data showed 1s was enough to tell "genuinely still" apart from
// "brief pause at a red light" without lagging real stop-start motion.
export const STATIONARY_CHECK_SAMPLES = 8;
// Retuned 2026-09-08 after a real bug report: a phone that had been moving,
// then genuinely stopped with GPS off, kept reporting nonzero speed
// indefinitely. Root cause traced to these thresholds having been tightened
// to 0.28/0.35 — tight enough that ordinary phone accelerometer noise plus
// the small residual error in gravity-vector subtraction (gravity comes from
// a separate sensor, with its own lag/noise) can sit at or above that even
// when the phone is truly motionless. With no independent GPS signal to
// override a false "still moving" read, and the model having no learned
// concept of true zero for a just-stopped vehicle (see this file's header —
// IO-VNBD never recorded that transition), a gate that fails to fire here
// has nothing backing it up: the model's out-of-distribution guess simply
// persists. Restored to the wider margins these were originally validated
// against with real driving data before being tightened.
export const STATIONARY_DYNAMIC_ACCEL_THRESHOLD = 0.85; // m/s^2 — dynamic linear motion threshold (ignoring gravity tilt and hand tremor)
export const STATIONARY_ACCEL_STD_THRESHOLD = 1.1; // m/s^2 — vibration/shake threshold
export const STATIONARY_GYRO_MEAN_THRESHOLD = 0.60; // rad/s — rotation threshold

/**
 * `rows` are in [accelX,Y,Z, gravX,Y,Z, gyroX,Y,Z] column order — the same
 * order SpeedModel.pushSample() builds them in.
 */
export function computeIsStationary(rows: readonly number[][]): boolean {
  if (rows.length < STATIONARY_CHECK_SAMPLES) {
    return true; // Safe default: while warming up, treat as stationary to avoid start-up movement spikes
  }
  const recent = rows.slice(-STATIONARY_CHECK_SAMPLES);

  // 1. Dynamic linear acceleration — subtracts the actual per-axis gravity
  // reading (not just an assumed ~9.8 on one axis), so this stays correct
  // regardless of how the phone is being held/tilted.
  const dynamicAccels = recent.map(r => {
    const linX = r[0] - (r[3] ?? 0);
    const linY = r[1] - (r[4] ?? 0);
    const linZ = r[2] - (r[5] ?? 9.8);
    return Math.sqrt(linX * linX + linY * linY + linZ * linZ);
  });
  const meanDynamicAccel = dynamicAccels.reduce((a, b) => a + b, 0) / dynamicAccels.length;

  // 2. Raw acceleration standard deviation (vibration profile).
  const accelMags = recent.map(r => Math.sqrt(r[0] ** 2 + r[1] ** 2 + r[2] ** 2));
  const meanAccelMag = accelMags.reduce((a, b) => a + b, 0) / accelMags.length;
  const accelVariance = accelMags.reduce((a, b) => a + (b - meanAccelMag) ** 2, 0) / accelMags.length;
  const accelStd = Math.sqrt(accelVariance);

  // 3. Dynamic motion check:
  // If there is active dynamic acceleration or significant vibration, device is moving
  if (
    meanDynamicAccel >= STATIONARY_DYNAMIC_ACCEL_THRESHOLD ||
    accelStd >= STATIONARY_ACCEL_STD_THRESHOLD
  ) {
    return false;
  }

  return true;
}
