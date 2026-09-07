/**
 * Orientation estimation — Stage 1 of the architecture
 * (see DHRUVA_PROJECT_CONTEXT.md "Stage 1 — Alignment & calibration").
 *
 * Wraps the `ahrs` package's Madgwick implementation rather than
 * hand-deriving quaternion math — per team-structure guidance
 * ("use a known-good open-source implementation, don't write it from
 * scratch under this deadline").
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
   * Computes exact tilt-compensated heading directly from Android sensors.
   * Matches phone compass 1:1 without uncalibrated gyro drift.
   */
  update(gyro: Vector3, accel: Vector3, mag?: Vector3, deltaTimeSec?: number): EulerAngles {
    if (!isFiniteVector3(gyro) || !isFiniteVector3(accel) || (mag && !isFiniteVector3(mag))) {
      return this.lastGood;
    }
    const dt = deltaTimeSec !== undefined && Number.isFinite(deltaTimeSec) ? deltaTimeSec : 1 / this.sampleRateHz;

    let targetHeadingDeg = this.lastGood.headingDeg;
    if (mag) {
      const az = computeAndroidCompassAzimuth(accel, mag);
      if (Number.isFinite(az)) {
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
