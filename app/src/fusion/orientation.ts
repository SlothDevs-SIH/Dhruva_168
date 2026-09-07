/**
 * Orientation estimation — Stage 1 of the architecture
 * (see DHRUVA_PROJECT_CONTEXT.md "Stage 1 — Alignment & calibration").
 *
 * Heading comes from an exact tilt-compensated compass computation
 * (`computeAndroidCompassAzimuth`, a line-for-line port of Android's own
 * `SensorManager.getRotationMatrix`/`getOrientation` algorithm), not from
 * the Madgwick AHRS filter this file used earlier. Switched 2026-09-08
 * (compass-alignment fix): the on-screen heading needs to match the
 * phone's own system compass 1:1 (the way Google Maps' driving mode does),
 * and gyro-integrated/AHRS heading drifts away from true north over time
 * without a well-tuned magnetometer correction. Computing azimuth directly
 * from the current accel+mag reading every tick has no gyro-drift term to
 * accumulate in the first place.
 *
 * Wraps the `ahrs` package's Madgwick implementation for pitch/roll-style
 * use elsewhere if ever needed — per team-structure guidance ("use a
 * known-good open-source implementation, don't write it from scratch under
 * this deadline") — though heading itself no longer depends on it.
 *
 * NOT included in this prototype (see dhruva_prototype_showcase.html
 * component inventory): the PCA-over-forward-acceleration step that
 * recovers vehicle yaw independent of magnetometer, and adaptive beta.
 * Both are documented next steps, not silently dropped.
 */

import AHRS from 'ahrs';

export type Vector3 = { x: number; y: number; z: number };

export type EulerAngles = {
  headingDeg: number;
  pitchDeg: number;
  rollDeg: number;
};

const RAD2DEG = 180 / Math.PI;

function isFiniteVector3(v: Vector3): boolean {
  return Number.isFinite(v.x) && Number.isFinite(v.y) && Number.isFinite(v.z);
}

function magnitude3(v: Vector3): number {
  return Math.sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
}

/**
 * Exact tilt-compensated compass azimuth formulation as used in Android OS
 * (android.hardware.SensorManager.getRotationMatrix & getOrientation) and Google Maps.
 *
 * Line-for-line port of Android's native C++/Java implementation:
 *   H = E x A  (East vector)
 *   M = A x H  (North vector)
 *   Azimuth = atan2(Hy, My)
 */
export function computeAndroidCompassAzimuth(accel: Vector3, mag: Vector3): number {
  const Ax = accel.x, Ay = accel.y, Az = accel.z;
  const Ex = mag.x, Ey = mag.y, Ez = mag.z;

  // H = E x A (East horizontal vector)
  let Hx = Ey * Az - Ez * Ay;
  let Hy = Ez * Ax - Ex * Az;
  let Hz = Ex * Ay - Ey * Ax;

  const normH = Math.sqrt(Hx * Hx + Hy * Hy + Hz * Hz);
  if (normH < 0.1 || !Number.isFinite(normH)) {
    return NaN; // Device in free-fall, near magnetic singularity, or unreadable
  }

  const invH = 1.0 / normH;
  Hx *= invH;
  Hy *= invH;
  Hz *= invH;

  const invA = 1.0 / Math.sqrt(Ax * Ax + Ay * Ay + Az * Az);
  const normAx = Ax * invA;
  const normAz = Az * invA;

  // M = A x H (North vector in phone frame)
  const My = normAz * Hx - normAx * Hz;

  // Azimuth is the angle of phone forward axis (+Y) relative to North (clockwise: 0°=N, 90°=E)
  const azimuthRad = Math.atan2(Hy, My);
  let azimuthDeg = (azimuthRad * 180) / Math.PI;
  if (azimuthDeg < 0) {
    azimuthDeg += 360;
  }
  return azimuthDeg;
}

export class OrientationFilter {
  private ahrs: AHRS;
  private sampleRateHz: number;
  private beta: number;
  private lastGood: EulerAngles = { headingDeg: 0, pitchDeg: 0, rollDeg: 0 };
  private smoothedHeadingDeg: number | null = null;

  /**
   * @param sampleRateHz expected update rate — used for AHRS's internal
   *   default dt when an explicit deltaTimeSec isn't passed to update().
   * @param beta Madgwick's single tuning dial (see glossary in
   *   dhruva_explained.html): higher trusts accel/mag more (faster
   *   correction, more noise), lower trusts gyro more (smoother, more
   *   drift). 0.4 is the library default. Retained for the constructed
   *   AHRS instance even though heading no longer reads from it (see file
   *   header) — kept as a known-good fallback building block, not dead
   *   weight to be stripped out mid-deadline.
   */
  constructor(sampleRateHz = 10, beta = 0.4) {
    this.sampleRateHz = sampleRateHz;
    this.beta = beta;
    this.ahrs = this.newAhrsInstance();
  }

  private newAhrsInstance(): AHRS {
    return new AHRS({
      sampleInterval: this.sampleRateHz,
      algorithm: 'Madgwick',
      beta: this.beta,
      doInitialisation: true,
    });
  }

  /**
   * Computes exact tilt-compensated heading directly from Android sensors
   * (`computeAndroidCompassAzimuth`) — matches the phone's own system
   * compass 1:1, with no gyro-integration drift term to accumulate. Falls
   * back to gyro-integrated heading only when no magnetometer reading is
   * available at all.
   *
   * A circular low-pass filter smooths the raw per-tick azimuth (adaptive
   * alpha: fast response while turning, smoother while holding steady).
   *
   * Guards against a real failure class seen on-device (a Nothing Phone,
   * Sept 5 field test, back when heading came from the Madgwick AHRS
   * output): a single non-finite sensor sample could corrupt the filter's
   * internal state permanently, so every update after that returned NaN
   * forever. The same two-layer defense still applies here — reject bad
   * input before it's used, and if the computed result is ever non-finite,
   * reset the smoothing state (rather than let a bad value carry forward)
   * and fall back to the last known-good reading.
   */
  update(gyro: Vector3, accel: Vector3, mag?: Vector3, deltaTimeSec?: number): EulerAngles {
    if (!isFiniteVector3(gyro) || !isFiniteVector3(accel) || (mag && !isFiniteVector3(mag))) {
      return this.lastGood;
    }
    const dt = deltaTimeSec !== undefined && Number.isFinite(deltaTimeSec) ? deltaTimeSec : 1 / this.sampleRateHz;

    let targetHeadingDeg = this.lastGood.headingDeg;
    if (mag) {
      // Reject the reading when the device is near-vertical. This
      // formulation (like Android's own getOrientation, which it ports)
      // defines azimuth as the horizontal projection of the device +Y
      // axis — and that projection vanishes as the phone approaches
      // upright, so the answer degenerates into noise. Measured error vs
      // pitch with realistic sensor noise: ~0.8° at flat, 1.9° at 80°,
      // 8.7° at 88°, and uniformly random at 90°. Heading is the sole
      // determinant of dead-reckoning direction, so accepting a vertical
      // reading sends the marker off in an arbitrary direction the moment
      // GNSS drops — exactly the windshield/vent-mount case. Holding the
      // last good heading is strictly better than steering by noise.
      const tiltFromHorizontalDeg =
        Math.acos(Math.min(1, Math.abs(accel.y) / Math.max(magnitude3(accel), 1e-6))) * RAD2DEG;
      const nearVertical = tiltFromHorizontalDeg < 20; // i.e. |pitch| > ~70°
      const az = computeAndroidCompassAzimuth(accel, mag);
      if (Number.isFinite(az) && !nearVertical) {
        targetHeadingDeg = az;
      }
    } else {
      // Fallback only if device has no magnetometer
      const gzDeg = gyro.z * dt * RAD2DEG;
      targetHeadingDeg = (this.lastGood.headingDeg - gzDeg + 360) % 360;
    }

    // Circular low-pass filter (smooths out raw sensor noise without any gyro bias drift)
    if (this.smoothedHeadingDeg === null) {
      this.smoothedHeadingDeg = targetHeadingDeg;
    } else {
      const radDiff = Math.atan2(
        Math.sin((targetHeadingDeg - this.smoothedHeadingDeg) * (Math.PI / 180)),
        Math.cos((targetHeadingDeg - this.smoothedHeadingDeg) * (Math.PI / 180)),
      );
      const diffDeg = Math.abs(radDiff * RAD2DEG);
      // Adaptive alpha: fast response when turning, smooth stability when still
      const alpha = diffDeg > 25 ? 0.85 : diffDeg > 5 ? 0.5 : 0.25;
      this.smoothedHeadingDeg = (this.smoothedHeadingDeg + alpha * radDiff * RAD2DEG + 360) % 360;
    }

    // Pitch & Roll from accelerometer
    const normA = Math.sqrt(accel.x * accel.x + accel.y * accel.y + accel.z * accel.z);
    const safeNorm = normA > 0.1 ? normA : 9.8;
    const pitchDeg = Math.asin(-Math.max(Math.min(accel.y / safeNorm, 1), -1)) * RAD2DEG;
    const rollDeg = Math.atan2(accel.x, accel.z) * RAD2DEG;

    const result: EulerAngles = {
      headingDeg: this.smoothedHeadingDeg,
      pitchDeg,
      rollDeg,
    };

    if (!Number.isFinite(result.headingDeg) || !Number.isFinite(result.pitchDeg) || !Number.isFinite(result.rollDeg)) {
      this.smoothedHeadingDeg = null;
      return this.lastGood;
    }

    this.lastGood = result;
    return result;
  }

  getHeadingRad(): number {
    return (this.lastGood.headingDeg * Math.PI) / 180;
  }
}
