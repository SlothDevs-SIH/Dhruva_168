/**
 * Unscented Kalman Filter — Stage 3 of the architecture (see
 * DHRUVA_PROJECT_CONTEXT.md "Stage 3 — GNSS+INS fusion").
 *
 * Replaces the earlier `kalmanFilter.ts` (SimpleFusionFilter, a plain
 * linear KF with two known bugs, see below) per the team's decision to use
 * a genuine UKF, and to fix a real crash found on-device 2026-09-07: the
 * fused position would silently run away over a few minutes even with a
 * strong GPS fix, eventually pushing the reprojected latitude out of
 * [-90, 90] and crashing the whole app on MapLibre's
 * `LatLng.setLatitude` (`IllegalArgumentException`, uncaught, main thread).
 *
 * Root cause traced to two bugs in the old filter's updateGpsPosition():
 *   1. It shrank P[0][0]/P[1][1] every GPS update but the predict step's
 *      process noise (a tiny constant) never replenished it enough. Over
 *      a few minutes P collapsed toward zero, so the Kalman gain
 *      (K = P/(P+R)) vanished — GPS could no longer correct any drift.
 *   2. It updated x, y, and v via two independently-computed scalar gains
 *      (one from the x innovation, one from y), using stale cross-terms
 *      (P[2][0], P[2][1]) that the position update never properly
 *      recomputed — a decoupled approximation of a joint update, not an
 *      actual one.
 *
 * State = [x, y, v] (local-frame east/north metres, speed m/s) — same
 * state as before. Heading still comes in externally each tick from
 * OrientationFilter (Madgwick), not as a state variable — same scope cut
 * as before (full design would add attitude + IMU bias to the state,
 * where a UKF's nonlinear-handling actually matters most; this prototype
 * validates the core fusion loop first). Given a fixed heading each step
 * the process model is technically linear in the state, so a correctly
 * implemented UKF here is mathematically equivalent to a correctly
 * implemented linear KF — the actual value of switching is (a) it matches
 * the team's stated design, and (b) implementing the sigma-point
 * machinery forces a *joint* covariance update, which structurally
 * eliminates both bugs above rather than patching around them.
 *
 * Uses the standard scaled unscented transform with alpha=1, beta=2,
 * kappa=0 (n=3) — NOT the common "alpha=1e-3" literature default, which
 * makes (n+lambda) approach zero for small n and blows up the sigma-point
 * weights. alpha=1 is the numerically stable choice for a state this
 * small.
 */

export type FusionState = {
  x: number; // local-frame east offset, metres
  y: number; // local-frame north offset, metres
  v: number; // speed, m/s
};

export type FusionConfig = {
  /** Process noise — how much we distrust the constant-velocity/heading
   * assumption between updates. Retuned 2026-09-07 (was 0.05/0.5): those
   * values let GPS-update covariance shrinkage collapse the filter's own
   * uncertainty far below what a few minutes of unmodeled drift actually
   * warranted, effectively blinding it to GPS corrections. These values
   * keep steady-state position uncertainty in the same order of magnitude
   * as typical GPS accuracy (tens of m²), so GPS fixes keep a meaningful
   * say instead of being drowned out. */
  processNoisePosition: number;
  processNoiseVelocity: number;
};

const DEFAULT_CONFIG: FusionConfig = {
  processNoisePosition: 8.0,
  processNoiseVelocity: 4.0,
};

const N = 3;
// Scaled unscented transform parameters (alpha=1, beta=2, kappa=0).
const ALPHA = 1;
const BETA = 2;
const KAPPA = 0;
const LAMBDA = ALPHA * ALPHA * (N + KAPPA) - N; // = 0 for these params
const SPREAD = Math.sqrt(N + LAMBDA); // = sqrt(3)
const WM0 = LAMBDA / (N + LAMBDA); // = 0
const WC0 = LAMBDA / (N + LAMBDA) + (1 - ALPHA * ALPHA + BETA); // = 2
const WI = 1 / (2 * (N + LAMBDA)); // = 1/6, shared by all 2N off-center points

type StateVec = [number, number, number];
type Mat3 = [StateVec, StateVec, StateVec];

function vecToState(v: StateVec): FusionState {
  return { x: v[0], y: v[1], v: v[2] };
}

/** Cholesky decomposition of a 3x3 symmetric positive-(semi)definite
 * matrix: returns lower-triangular L such that L L^T = P. Clamps
 * near-zero/negative diagonal terms (possible after floating-point
 * accumulation) to a tiny epsilon rather than producing NaN — a
 * degenerate but still-finite decomposition is far safer than poisoning
 * the whole filter state permanently. */
function cholesky3(P: Mat3): Mat3 {
  const eps = 1e-9;
  const l00 = Math.sqrt(Math.max(P[0][0], eps));
  const l10 = P[1][0] / l00;
  const l11 = Math.sqrt(Math.max(P[1][1] - l10 * l10, eps));
  const l20 = P[2][0] / l00;
  const l21 = (P[2][1] - l20 * l10) / l11;
  const l22 = Math.sqrt(Math.max(P[2][2] - l20 * l20 - l21 * l21, eps));
  return [
    [l00, 0, 0],
    [l10, l11, 0],
    [l20, l21, l22],
  ];
}

/** Generates the 2N+1 sigma points for a given mean/covariance. */
function sigmaPoints(mean: StateVec, P: Mat3): StateVec[] {
  const L = cholesky3(P);
  const points: StateVec[] = [mean];
  for (let i = 0; i < N; i++) {
    const col: StateVec = [L[0][i], L[1][i], L[2][i]];
    points.push([
      mean[0] + SPREAD * col[0],
      mean[1] + SPREAD * col[1],
      mean[2] + SPREAD * col[2],
    ]);
  }
  for (let i = 0; i < N; i++) {
    const col: StateVec = [L[0][i], L[1][i], L[2][i]];
    points.push([
      mean[0] - SPREAD * col[0],
      mean[1] - SPREAD * col[1],
      mean[2] - SPREAD * col[2],
    ]);
  }
  return points;
}

function weightedMeanVec(points: number[][], dim: number): number[] {
  const mean = new Array(dim).fill(0);
  for (let i = 0; i < points.length; i++) {
    const w = i === 0 ? WM0 : WI;
    for (let d = 0; d < dim; d++) {
      mean[d] += w * points[i][d];
    }
  }
  return mean;
}

function weightedCovMat(points: number[][], mean: number[], dim: number): number[][] {
  const cov = Array.from({ length: dim }, () => new Array(dim).fill(0));
  for (let i = 0; i < points.length; i++) {
    const w = i === 0 ? WC0 : WI;
    const d = points[i].map((v, k) => v - mean[k]);
    for (let a = 0; a < dim; a++) {
      for (let b = 0; b < dim; b++) {
        cov[a][b] += w * d[a] * d[b];
      }
    }
  }
  return cov;
}

function weightedCrossCov(
  xPoints: number[][],
  xMean: number[],
  zPoints: number[][],
  zMean: number[],
): number[][] {
  const rows = xMean.length;
  const cols = zMean.length;
  const cross = Array.from({ length: rows }, () => new Array(cols).fill(0));
  for (let i = 0; i < xPoints.length; i++) {
    const w = i === 0 ? WC0 : WI;
    const dx = xPoints[i].map((v, k) => v - xMean[k]);
    const dz = zPoints[i].map((v, k) => v - zMean[k]);
    for (let a = 0; a < rows; a++) {
      for (let b = 0; b < cols; b++) {
        cross[a][b] += w * dx[a] * dz[b];
      }
    }
  }
  return cross;
}

function invert2x2(m: number[][]): number[][] {
  const det = m[0][0] * m[1][1] - m[0][1] * m[1][0];
  const safeDet = Math.abs(det) < 1e-9 ? (det < 0 ? -1e-9 : 1e-9) : det;
  return [
    [m[1][1] / safeDet, -m[0][1] / safeDet],
    [-m[1][0] / safeDet, m[0][0] / safeDet],
  ];
}

export class UnscentedFusionFilter {
  private state: StateVec = [0, 0, 0];
  private P: Mat3 = [
    [10, 0, 0],
    [0, 10, 0],
    [0, 0, 5],
  ];
  private config: FusionConfig;

  constructor(config: Partial<FusionConfig> = {}) {
    this.config = { ...DEFAULT_CONFIG, ...config };
  }

  getState(): FusionState {
    return vecToState(this.state);
  }

  /** Filter's own uncertainty — this is literally what sizes the
   * confidence circle in the UI (dhruva_explained.html section 10). */
  getPositionUncertaintyMetres(): number {
    return Math.sqrt(Math.max(this.P[0][0], 0) + Math.max(this.P[1][1], 0));
  }

  resetPosition(x: number, y: number): void {
    this.state = [x, y, 0];
    this.P = [
      [5, 0, 0],
      [0, 5, 0],
      [0, 0, 0.1],
    ];
    this.lastGoodState = this.state;
    this.lastGoodP = this.P;
  }

  /**
   * Predict step — runs every tick regardless of GNSS availability.
   * headingRad comes from OrientationFilter; dtSec is elapsed time since
   * the previous predict() call.
   */
  predict(headingRad: number, dtSec: number): void {
    if (!Number.isFinite(headingRad) || !Number.isFinite(dtSec) || dtSec < 0) {
      return;
    }

    // When stationary (speed < 0.25 m/s ~= 0.9 km/h), lock position completely:
    // Propagating asymmetric clamped sigma points f(s) produces artificial forward drift
    // in the direction of heading. True stationary state has zero position increment.
    if (this.state[2] < 0.25) {
      this.state = [this.state[0], this.state[1], 0];
      this.P = [
        [this.P[0][0], this.P[0][1], 0],
        [this.P[1][0], this.P[1][1], 0],
        [0, 0, Math.min(this.P[2][2], 0.1)],
      ];
      this.guardAgainstNonFinite();
      return;
    }

    const sinH = Math.sin(headingRad);
    const cosH = Math.cos(headingRad);
<<<<<<< HEAD
    // In geographic ENU: x is East, y is North. headingRad is now a compass
    // bearing — clockwise from North (0 rad = North, pi/2 rad = East),
    // matching computeAndroidCompassAzimuth() in orientation.ts (2026-09-08
    // compass-alignment fix). sin/cos are swapped from the original
    // math-convention (0 rad = East, counter-clockwise) version to match:
    // getting this wrong silently sends the marker in the wrong direction
    // of travel rather than crashing, so it's easy to miss — verify against
    // a real compass heading if this ever looks off again.
    //
    // Velocity below a small deadband (0.25 m/s ~= 0.9 km/h) is treated as
    // exactly stationary (no position increment) — a second, independent
    // layer against residual-velocity creep on top of the ZUPT gate in
    // stationaryGate.ts.
=======
    // In geographic ENU: x is East, y is North.
    // headingRad is clockwise from North (0 rad = North, pi/2 rad = East).
>>>>>>> 12963f1 (feat: implement sensor fusion pipeline and unscented Kalman filter for real-time localization)
    const f = (s: StateVec): StateVec => {
      const speed = s[2];
      return [
        s[0] + speed * sinH * dtSec,
        s[1] + speed * cosH * dtSec,
        speed,
      ];
    };

    const sigmas = sigmaPoints(this.state, this.P).map(f);
    const mean = weightedMeanVec(sigmas, N) as StateVec;
    const cov = weightedCovMat(sigmas, mean, N) as Mat3;

<<<<<<< HEAD
    // NOTE: a teammate's independent fix (both the original branch and
    // their own later cleanup pass) reduced posNoise to 0.05 whenever
    // estimated speed was below the deadband, on the reasoning that
    // position shouldn't need much process noise while not moving.
    // Deliberately NOT taken, twice now: that's the exact same magnitude
    // as the process noise value that caused the 2026-09-07 crash (see
    // file header) — under sustained GPS updates while stationary (a real
    // scenario: setup time, waiting between demo segments), it lets
    // position covariance collapse the same way, blinding the filter to
    // GPS corrections again. Confirmed by re-running this file's own
    // selfTest.ts scenario 4 with the reduction applied — it fails.
    // processNoisePosition stays constant regardless of motion state; the
    // velocity deadband above (and the state clamp below) already remove
    // the position-drift risk this was trying to solve, without
    // reintroducing the covariance-collapse risk.
=======
>>>>>>> 12963f1 (feat: implement sensor fusion pipeline and unscented Kalman filter for real-time localization)
    const Q: Mat3 = [
      [this.config.processNoisePosition * dtSec, 0, 0],
      [0, this.config.processNoisePosition * dtSec, 0],
      [0, 0, this.config.processNoiseVelocity * dtSec],
    ];
    this.state = [mean[0], mean[1], mean[2] < 0.25 ? 0 : mean[2]];
    this.P = [
      [cov[0][0] + Q[0][0], cov[0][1], cov[0][2]],
      [cov[1][0], cov[1][1] + Q[1][1], cov[1][2]],
      [cov[2][0], cov[2][1], cov[2][2] + Q[2][2]],
    ];
    this.guardAgainstNonFinite();
  }

  /**
   * Velocity observation from the trained speed model — enters as a
   * measurement, not written directly into state. See
   * DHRUVA_PROJECT_CONTEXT.md communication rules: "say velocity
   * observation, not speed prediction."
   */
  updateVelocityObservation(measuredV: number, measurementNoise: number): void {
    if (!Number.isFinite(measuredV) || !Number.isFinite(measurementNoise) || measurementNoise <= 0) {
      return;
    }
    const sigmas = sigmaPoints(this.state, this.P);
    const z = sigmas.map(s => [s[2]]); // h(s) = v
    const zMean = weightedMeanVec(z, 1);
    const Pzz = weightedCovMat(z, zMean, 1)[0][0] + measurementNoise;
    const Pxz = weightedCrossCov(sigmas, this.state, z, zMean); // 3x1

    const K = Pxz.map(row => row[0] / Pzz); // 3x1
    const innovation = measuredV - zMean[0];

    // If the ZUPT gate already determined "definitely stationary" (model
    // reports exactly 0), snap velocity straight to 0 rather than let the
    // Kalman blend leave a small residual. Otherwise clamp to non-negative
    // — "speed" as modeled here has no valid negative value, and a
    // negative fused v (seen live on-device, e.g. "-2.0 km/h" while
    // genuinely stationary) is a sign of exactly this kind of blend
    // artifact, not a real result.
    const finalV = measuredV === 0 ? 0 : Math.max(this.state[2] + K[2] * innovation, 0);

    // A zero velocity observation confirms stationarity — do not let cross-correlation shift position
    const newState: StateVec = [
      this.state[0] + (measuredV === 0 ? 0 : K[0] * innovation),
      this.state[1] + (measuredV === 0 ? 0 : K[1] * innovation),
      finalV,
    ];
    const newP: Mat3 = this.P.map((row, a) =>
      row.map((val, b) => val - K[a] * Pzz * K[b]),
    ) as Mat3;

    this.state = newState;
    this.P = newP;
    this.guardAgainstNonFinite();
  }

  /**
   * GNSS position correction — the ONLY place GNSS enters this filter.
   * Jointly updates x, y (and their correlation with v) via a proper 2D
   * measurement update — see file header for why the old decoupled
   * scalar-gain version was a real bug, not just an approximation.
   */
  updateGpsPosition(measuredX: number, measuredY: number, measurementNoise: number): void {
    if (!Number.isFinite(measuredX) || !Number.isFinite(measuredY) || !Number.isFinite(measurementNoise) || measurementNoise <= 0) {
      return;
    }
    const sigmas = sigmaPoints(this.state, this.P);
    const z = sigmas.map(s => [s[0], s[1]]); // h(s) = [x, y]
    const zMean = weightedMeanVec(z, 2);
    const PzzRaw = weightedCovMat(z, zMean, 2);
    const Pzz = [
      [PzzRaw[0][0] + measurementNoise, PzzRaw[0][1]],
      [PzzRaw[1][0], PzzRaw[1][1] + measurementNoise],
    ];
    const Pxz = weightedCrossCov(sigmas, this.state, z, zMean); // 3x2
    const PzzInv = invert2x2(Pzz);

    // K = Pxz * PzzInv, 3x2
    const K = Pxz.map(row => [
      row[0] * PzzInv[0][0] + row[1] * PzzInv[1][0],
      row[0] * PzzInv[0][1] + row[1] * PzzInv[1][1],
    ]);

    const innovation = [measuredX - zMean[0], measuredY - zMean[1]];
    const newState: StateVec = [
      this.state[0] + K[0][0] * innovation[0] + K[0][1] * innovation[1],
      this.state[1] + K[1][0] * innovation[0] + K[1][1] * innovation[1],
      this.state[2] + K[2][0] * innovation[0] + K[2][1] * innovation[1],
    ];

    // P -= K * Pzz * K^T
    const KPzz = K.map(row => [
      row[0] * Pzz[0][0] + row[1] * Pzz[1][0],
      row[0] * Pzz[0][1] + row[1] * Pzz[1][1],
    ]);
    const newP: Mat3 = this.P.map((row, a) =>
      row.map((val, b) => val - (KPzz[a][0] * K[b][0] + KPzz[a][1] * K[b][1])),
    ) as Mat3;

    this.state = newState;
    this.P = newP;
    this.guardAgainstNonFinite();
  }

  /** Unlike SimpleFusionFilter (single equivalent check before this
   * rewrite), the UKF's sigma-point machinery has more numerical surface
   * area (Cholesky, matrix inverses) where floating-point edge cases could
   * in principle produce a non-finite result. Rather than let one bad tick
   * poison the state forever (exactly the failure mode that crashed the
   * app via an out-of-range latitude, see file header), roll back to the
   * last known-good state/covariance. */
  private lastGoodState: StateVec = [0, 0, 0];
  private lastGoodP: Mat3 = this.P;
  private guardAgainstNonFinite(): void {
    const stateOk = this.state.every(Number.isFinite);
    const pOk = this.P.every(row => row.every(Number.isFinite));
    if (stateOk && pOk) {
      this.lastGoodState = this.state;
      this.lastGoodP = this.P;
    } else {
      this.state = this.lastGoodState;
      this.P = this.lastGoodP;
    }
  }
}
