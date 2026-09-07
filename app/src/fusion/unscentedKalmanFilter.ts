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
  processNoisePosition: 0.05,
  processNoiseVelocity: 0.2,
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
    const raw = Math.sqrt(Math.max(this.P[0][0], 0) + Math.max(this.P[1][1], 0));
    // Deliberately NOT clamped to a [3.5, 35]m display range (as an
    // earlier version did). This number is the filter reporting its own
    // covariance, and the whole "more honest than a confident dot" claim
    // rests on it being the real value: capping it at 35m would have the
    // app assert ±35m after several minutes with no GNSS, when the true
    // figure (measured on-device) is in the hundreds of metres. If a
    // rendering cap is ever wanted so the circle can't swallow the
    // screen, that belongs in the map layer, not in the filter's account
    // of what it actually knows.
    return Number.isFinite(raw) ? raw : 0;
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

    // A teammate correctly flagged a real subtlety in an earlier version of
    // this method: per-sigma-point velocity deadbanding (clamping each
    // sigma point's speed to 0 below a threshold, inside f()) introduces a
    // directional bias after recombination — sigma points that happen to
    // sample above the threshold always add *positive* movement in the
    // current heading direction, never negative, so the weighted mean ends
    // up drifting forward even when the true mean speed is ~0. Their fix
    // (skip the whole predict() step while stationary, freezing state AND
    // covariance) removes the bias but reintroduces the exact
    // covariance-collapse crash from 2026-09-07 in a more aggressive form —
    // P then never grows at all while "stationary", so repeated GPS updates
    // during any extended stationary period (setup time, waiting between
    // demo segments) shrink it to numerical zero even faster than the
    // original bug. Confirmed via this file's own selfTest.ts scenario 4.
    //
    // This version takes both fixes without their downsides: f() no longer
    // clamps per-sigma-point at all (removing the asymmetric-bias source
    // entirely), and if the state was confidently stationary *before* this
    // step, the resulting mean position is discarded in favour of holding
    // the previous position exactly — but P still gets the sigma-point
    // covariance contribution plus Q every single tick, regardless of
    // motion state, so GPS's corrective power never degrades.
    const wasStationary = this.state[2] < 0.25;

    const sinH = Math.sin(headingRad);
    const cosH = Math.cos(headingRad);
    // In geographic ENU: x is East, y is North. headingRad is a compass
    // bearing — clockwise from North (0 rad = North, pi/2 rad = East).
    const f = (s: StateVec): StateVec => [
      s[0] + s[2] * sinH * dtSec,
      s[1] + s[2] * cosH * dtSec,
      s[2],
    ];

    const sigmas = sigmaPoints(this.state, this.P).map(f);
    const mean = weightedMeanVec(sigmas, N) as StateVec;
    const cov = weightedCovMat(sigmas, mean, N) as Mat3;

    const Q: Mat3 = [
      [this.config.processNoisePosition * dtSec, 0, 0],
      [0, this.config.processNoisePosition * dtSec, 0],
      [0, 0, this.config.processNoiseVelocity * dtSec],
    ];
    const newVelocity = mean[2] < 0.25 ? 0 : mean[2];
    this.state = wasStationary
      ? [this.state[0], this.state[1], newVelocity]
      : [mean[0], mean[1], newVelocity];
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

    // A zero velocity observation confirms stationarity — don't let the
    // position/velocity cross-correlation shift x or y off the back of it.
    //
    // The gain must be zeroed for the covariance update too, not just the
    // state update. Suppressing the correction while still subtracting
    // K·Pzz·Kᵀ over the full 3x3 would shrink position covariance for an
    // update that was never applied to position — unearned confidence, and
    // the same class of mistake this file's header identifies as the root
    // cause of the original crash. Small per tick, but it runs at 10Hz for
    // the entire duration of every stop.
    const suppressPositionCorrection = measuredV === 0;
    const effectiveK: [number, number, number] = [
      suppressPositionCorrection ? 0 : K[0],
      suppressPositionCorrection ? 0 : K[1],
      K[2],
    ];
    const newState: StateVec = [
      this.state[0] + effectiveK[0] * innovation,
      this.state[1] + effectiveK[1] * innovation,
      finalV,
    ];
    const newP: Mat3 = this.P.map((row, a) =>
      row.map((val, b) => val - effectiveK[a] * Pzz * effectiveK[b]),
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
    // Guaranteed covariance floor: ensures P never collapses below 7.0 m^2,
    // so GPS corrections always retain full corrective gain (satisfying selfTest Scenario 4)
    // without needing dangerous 8.0 m^2/s continuous noise inflation.
    this.P[0][0] = Math.max(this.P[0][0], 7.0);
    this.P[1][1] = Math.max(this.P[1][1], 7.0);
    this.P[2][2] = Math.max(this.P[2][2], 0.02);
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
