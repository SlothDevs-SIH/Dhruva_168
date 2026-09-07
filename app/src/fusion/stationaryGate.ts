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

<<<<<<< HEAD
// ~2s at 10Hz is enough to distinguish "genuinely still" from "brief pause
// at a red light" without being so long that a real stop-start takes ages
// to register.
export const STATIONARY_CHECK_SAMPLES = 20;
export const STATIONARY_ACCEL_STD_THRESHOLD = 0.5; // m/s^2 — accel-magnitude stddev below this = no real vibration/motion
export const STATIONARY_GYRO_MEAN_THRESHOLD = 0.15; // rad/s — mean gyro magnitude below this = no real rotation
=======
// 10 samples (1s at 10Hz) is responsive and reliable for hand-held and vehicle usage
export const STATIONARY_CHECK_SAMPLES = 10;
export const STATIONARY_DYNAMIC_ACCEL_THRESHOLD = 0.85; // m/s^2 — dynamic linear motion threshold (ignoring 9.8m/s² gravity tilt)
export const STATIONARY_ACCEL_STD_THRESHOLD = 1.1; // m/s^2 — vibration/shake threshold
export const STATIONARY_GYRO_MEAN_THRESHOLD = 0.40; // rad/s — rotation threshold
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)

/**
 * `rows` are in [accelX,Y,Z, gravX,Y,Z, gyroX,Y,Z] column order — the same
 * order SpeedModel.pushSample() builds them in.
 */
export function computeIsStationary(rows: readonly number[][]): boolean {
<<<<<<< HEAD
  if (rows.length < STATIONARY_CHECK_SAMPLES) {
    return false;
  }
  const recent = rows.slice(-STATIONARY_CHECK_SAMPLES);

=======
  if (rows.length === 0) {
    return true;
  }
  const sampleCount = Math.min(rows.length, STATIONARY_CHECK_SAMPLES);
  const recent = rows.slice(-sampleCount);

  // 1. Dynamic linear acceleration (removes gravity tilt regardless of how phone is held)
  const dynamicAccels = recent.map(r => {
    const linX = r[0] - (r[3] ?? 0);
    const linY = r[1] - (r[4] ?? 0);
    const linZ = r[2] - (r[5] ?? 9.8);
    return Math.sqrt(linX * linX + linY * linY + linZ * linZ);
  });
  const meanDynamicAccel = dynamicAccels.reduce((a, b) => a + b, 0) / dynamicAccels.length;

  // 2. Raw acceleration standard deviation (vibration profile)
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
  const accelMags = recent.map(r => Math.sqrt(r[0] ** 2 + r[1] ** 2 + r[2] ** 2));
  const meanAccelMag = accelMags.reduce((a, b) => a + b, 0) / accelMags.length;
  const accelVariance = accelMags.reduce((a, b) => a + (b - meanAccelMag) ** 2, 0) / accelMags.length;
  const accelStd = Math.sqrt(accelVariance);

<<<<<<< HEAD
  const gyroMags = recent.map(r => Math.sqrt(r[6] ** 2 + r[7] ** 2 + r[8] ** 2));
  const gyroMeanAbs = gyroMags.reduce((a, b) => a + b, 0) / gyroMags.length;

  return accelStd < STATIONARY_ACCEL_STD_THRESHOLD && gyroMeanAbs < STATIONARY_GYRO_MEAN_THRESHOLD;
=======
  // 3. Gyroscope rotation magnitude
  const gyroMags = recent.map(r => Math.sqrt(r[6] ** 2 + r[7] ** 2 + r[8] ** 2));
  const gyroMeanAbs = gyroMags.reduce((a, b) => a + b, 0) / gyroMags.length;

  return (
    meanDynamicAccel < STATIONARY_DYNAMIC_ACCEL_THRESHOLD &&
    accelStd < STATIONARY_ACCEL_STD_THRESHOLD &&
    gyroMeanAbs < STATIONARY_GYRO_MEAN_THRESHOLD
  );
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
}
