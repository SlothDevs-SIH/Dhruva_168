"""
Python port of app/src/fusion/unscentedKalmanFilter.ts — kept intentionally
line-for-line faithful (same sigma-point machinery, same scaled-unscented
parameters, same covariance floor, same NaN guard) so that pipeline_eval.py
measures the drift of the filter that actually ships, not a re-derived
approximation of it.

State = [x, y, v, b] (local-frame east/north metres, speed m/s, model-
velocity bias m/s). Heading comes in externally each tick, not as a state
variable — same scope cut as before. See the .ts file's header comment for
the full rationale (alpha=1/beta=2/kappa=0 scaled unscented transform, why
a UKF here rather than a plain KF, and the 2026-09-07 covariance-collapse
crash this replaced).

2026-09-23: added the 4th state, b — a scoping decision worth being
explicit about. DHRUVA_MASTER.md's older drafts described a future "IMU
bias state" in the classical INS-mechanization sense (gyro/accel bias, in
rad/s or m/s^2) — but this filter doesn't do raw IMU mechanization at all:
heading arrives pre-computed from OrientationFilter, and velocity arrives
pre-computed from either GPS or the trained speed model, not from
integrating raw accelerometer. A classical IMU bias state has nothing to
attach to in this process model. What DOES have a real, measurable failure
mode here is the trained speed model's output itself: it has a known
systematic-plus-noise error (13.5 km/h val MAE), and during a GNSS
blackout that's the ONLY velocity source available. b estimates that
model's systematic offset (model_output ≈ v_true + b), calibrated for
free whenever GPS is live (via update_model_velocity_observation, called
alongside the existing GPS-speed update), and the calibrated value then
corrects the model's readings through the next blackout — this is the
literal mechanism behind the "GNSS-available driving calibrates the model
for the next tunnel" claim already made in DHRUVA_MASTER.md's Q&A section,
which was previously just a talking point with no actual state to back it.

If unscentedKalmanFilter.ts changes, this file should be re-derived from it
rather than drifting into a second, subtly different implementation.
"""

from __future__ import annotations
from dataclasses import dataclass
import math
import numpy as np

N = 4
ALPHA = 1.0
BETA = 2.0
KAPPA = 0.0
LAMBDA = ALPHA * ALPHA * (N + KAPPA) - N  # = 0 for these params
SPREAD = math.sqrt(N + LAMBDA)  # = 2
WM0 = LAMBDA / (N + LAMBDA)  # = 0
WC0 = LAMBDA / (N + LAMBDA) + (1 - ALPHA * ALPHA + BETA)  # = 2
WI = 1.0 / (2 * (N + LAMBDA))  # = 1/8, shared by all 2N off-center points


def _cholesky(P: np.ndarray) -> np.ndarray:
    """Lower-triangular L such that L L^T = P for an arbitrary NxN
    symmetric positive-(semi)definite matrix, clamping near-zero/negative
    diagonal terms to a tiny epsilon instead of raising/producing NaN —
    generalizes the TS original's hand-written 3x3 version (verified
    algebraically identical to it at N=3) to whatever N the state needs."""
    eps = 1e-9
    n = P.shape[0]
    L = np.zeros((n, n))
    for i in range(n):
        for j in range(i + 1):
            s = float(np.dot(L[i, :j], L[j, :j]))
            if i == j:
                L[i, j] = math.sqrt(max(P[i, i] - s, eps))
            else:
                L[i, j] = (P[i, j] - s) / L[j, j]
    return L


def _sigma_points(mean: np.ndarray, P: np.ndarray) -> np.ndarray:
    """Returns the 2N+1 sigma points, shape (2N+1, N)."""
    L = _cholesky(P)
    points = [mean]
    for i in range(N):
        col = L[:, i]
        points.append(mean + SPREAD * col)
    for i in range(N):
        col = L[:, i]
        points.append(mean - SPREAD * col)
    return np.array(points)


def _weighted_mean(points: np.ndarray) -> np.ndarray:
    weights = np.full(points.shape[0], WI)
    weights[0] = WM0
    return (weights[:, None] * points).sum(axis=0)


def _weighted_cov(points: np.ndarray, mean: np.ndarray) -> np.ndarray:
    weights = np.full(points.shape[0], WI)
    weights[0] = WC0
    d = points - mean
    return (weights[:, None, None] * (d[:, :, None] * d[:, None, :])).sum(axis=0)


def _weighted_cross_cov(x_points: np.ndarray, x_mean: np.ndarray,
                         z_points: np.ndarray, z_mean: np.ndarray) -> np.ndarray:
    weights = np.full(x_points.shape[0], WI)
    weights[0] = WC0
    dx = x_points - x_mean
    dz = z_points - z_mean
    return (weights[:, None, None] * (dx[:, :, None] * dz[:, None, :])).sum(axis=0)


def _invert2x2(m: np.ndarray) -> np.ndarray:
    det = m[0, 0] * m[1, 1] - m[0, 1] * m[1, 0]
    safe_det = det if abs(det) >= 1e-9 else (-1e-9 if det < 0 else 1e-9)
    return np.array([
        [m[1, 1] / safe_det, -m[0, 1] / safe_det],
        [-m[1, 0] / safe_det, m[0, 0] / safe_det],
    ])


@dataclass
class FusionConfig:
    process_noise_position: float = 0.05
    process_noise_velocity: float = 0.2
    # Small on purpose: a systematic model bias should be "sticky" — it
    # shifts based on real accumulated calibration evidence (GPS-live
    # driving), not tick-to-tick process noise. See module docstring.
    process_noise_bias: float = 0.001


class UnscentedFusionFilter:
    def __init__(self, config: FusionConfig | None = None):
        self.config = config or FusionConfig()
        self.state = np.array([0.0, 0.0, 0.0, 0.0])
        self.P = np.array([
            [10.0, 0.0, 0.0, 0.0],
            [0.0, 10.0, 0.0, 0.0],
            [0.0, 0.0, 5.0, 0.0],
            [0.0, 0.0, 0.0, 4.0],
        ])
        self._last_good_state = self.state.copy()
        self._last_good_P = self.P.copy()

    def get_state(self) -> tuple[float, float, float, float]:
        return float(self.state[0]), float(self.state[1]), float(self.state[2]), float(self.state[3])

    def get_position_uncertainty_m(self) -> float:
        raw = math.sqrt(max(self.P[0, 0], 0.0) + max(self.P[1, 1], 0.0))
        return raw if math.isfinite(raw) else 0.0

    def reset_position(self, x: float, y: float) -> None:
        # Bias is NOT reset here, deliberately — resetPosition() fires on
        # the very first GPS fix (establishing the origin), which has
        # nothing to do with whether a bias estimate from earlier in this
        # session (or, if ever persisted, a previous session) is still
        # good. Only x/y/v/their covariance reflect "we just re-anchored
        # position"; b keeps whatever the filter already believed.
        self.state = np.array([x, y, 0.0, self.state[3]])
        self.P = np.array([
            [5.0, 0.0, 0.0, 0.0],
            [0.0, 5.0, 0.0, 0.0],
            [0.0, 0.0, 0.1, 0.0],
            [0.0, 0.0, 0.0, self.P[3, 3]],
        ])
        self._last_good_state = self.state.copy()
        self._last_good_P = self.P.copy()

    def predict(self, heading_rad: float, dt_sec: float) -> None:
        if not (math.isfinite(heading_rad) and math.isfinite(dt_sec)) or dt_sec < 0:
            return

        sin_h, cos_h = math.sin(heading_rad), math.cos(heading_rad)

        def f(s: np.ndarray) -> np.ndarray:
            return np.array([
                s[0] + s[2] * sin_h * dt_sec,
                s[1] + s[2] * cos_h * dt_sec,
                s[2],
                s[3],  # bias: constant between ticks (random-walk via Q below)
            ])

        sigmas = np.array([f(s) for s in _sigma_points(self.state, self.P)])
        mean = _weighted_mean(sigmas)
        cov = _weighted_cov(sigmas, mean)

        Q = np.diag([
            self.config.process_noise_position * dt_sec,
            self.config.process_noise_position * dt_sec,
            self.config.process_noise_velocity * dt_sec,
            self.config.process_noise_bias * dt_sec,
        ])
        new_velocity = max(mean[2], 0.0)
        self.state = np.array([mean[0], mean[1], new_velocity, mean[3]])
        self.P = cov + Q
        self._guard_against_non_finite()

    def update_velocity_observation(self, measured_v: float, measurement_noise: float) -> None:
        """Unbiased velocity measurement — GPS Doppler/displacement speed,
        or a confirmed-zero ZUPT reading. h(state) = v (index 2 only);
        never touches b directly, only via whatever cross-covariance the
        filter has already developed between v and b."""
        if not (math.isfinite(measured_v) and math.isfinite(measurement_noise)) or measurement_noise <= 0:
            return
        sigmas = _sigma_points(self.state, self.P)
        z = sigmas[:, 2:3]  # h(s) = v
        z_mean = _weighted_mean(z)
        Pzz = _weighted_cov(z, z_mean)[0, 0] + measurement_noise
        Pxz = _weighted_cross_cov(sigmas, self.state, z, z_mean)  # 4x1

        K = Pxz[:, 0] / Pzz  # 4,
        innovation = measured_v - z_mean[0]

        final_v = 0.0 if measured_v == 0 else max(self.state[2] + K[2] * innovation, 0.0)

        # Zero-velocity observation confirms stationarity — suppress the
        # position AND bias correction (and their covariance shrinkage)
        # entirely, same reasoning as the TS original's "effectiveK"
        # zeroing for x/y: a confirmed-stationary reading carries no
        # information about whether the model has a systematic bias,
        # since the model isn't even the source of this measurement.
        suppress_correction = measured_v == 0
        effective_K = np.array([
            0.0 if suppress_correction else K[0],
            0.0 if suppress_correction else K[1],
            K[2],
            0.0 if suppress_correction else K[3],
        ])
        new_state = self.state + effective_K * innovation
        new_state[2] = final_v
        new_P = self.P - Pzz * np.outer(effective_K, effective_K)

        self.state = new_state
        self.P = new_P
        self._guard_against_non_finite()

    def update_model_velocity_observation(self, measured_model_v: float, measurement_noise: float) -> None:
        """Biased velocity measurement — the trained speed model's raw
        output. h(state) = v + b (indices 2 and 3 summed). Called every
        tick a model prediction exists, GPS-live or not:
          - GPS-live: v is already tightly pinned by update_velocity_
            observation() above, so the residual here is attributed almost
            entirely to b — this is the calibration step.
          - GPS-lost: b is (by then) well-known and tightly-covaried, so
            the residual is attributed almost entirely to v, i.e. the
            model reading gets de-biased before it drives dead reckoning.
        Never called with a zero/stationary reading — that path stays on
        update_velocity_observation(0, ...), see its own docstring."""
        if not (math.isfinite(measured_model_v) and math.isfinite(measurement_noise)) or measurement_noise <= 0:
            return
        sigmas = _sigma_points(self.state, self.P)
        z = (sigmas[:, 2] + sigmas[:, 3]).reshape(-1, 1)  # h(s) = v + b
        z_mean = _weighted_mean(z)
        Pzz = _weighted_cov(z, z_mean)[0, 0] + measurement_noise
        Pxz = _weighted_cross_cov(sigmas, self.state, z, z_mean)  # 4x1

        K = Pxz[:, 0] / Pzz  # 4,
        innovation = measured_model_v - z_mean[0]

        new_state = self.state + K * innovation
        new_state[2] = max(new_state[2], 0.0)
        new_P = self.P - Pzz * np.outer(K, K)

        self.state = new_state
        self.P = new_P
        self._guard_against_non_finite()

    def update_gps_position(self, measured_x: float, measured_y: float, measurement_noise: float) -> None:
        if not (math.isfinite(measured_x) and math.isfinite(measured_y) and math.isfinite(measurement_noise)) or measurement_noise <= 0:
            return
        sigmas = _sigma_points(self.state, self.P)
        z = sigmas[:, :2]  # h(s) = [x, y]
        z_mean = _weighted_mean(z)
        Pzz_raw = _weighted_cov(z, z_mean)
        Pzz = Pzz_raw + np.eye(2) * measurement_noise
        Pxz = _weighted_cross_cov(sigmas, self.state, z, z_mean)  # 4x2
        Pzz_inv = _invert2x2(Pzz)

        K = Pxz @ Pzz_inv  # 4x2
        innovation = np.array([measured_x - z_mean[0], measured_y - z_mean[1]])

        # Only x/y get the K-driven correction, matching the TS original —
        # velocity and bias are left unchanged (v just clamped), not
        # corrected via the position innovation's cross-correlation.
        correction = K @ innovation  # 4,
        new_state = self.state.copy()
        new_state[0] = self.state[0] + correction[0]
        new_state[1] = self.state[1] + correction[1]
        new_state[2] = max(self.state[2], 0.0)
        # new_state[3] (bias) intentionally untouched — position has no
        # direct informational content about the model's velocity bias.

        new_P = self.P - K @ Pzz @ K.T

        self.state = new_state
        self.P = new_P
        # Guaranteed covariance floor — mirrors the TS original exactly, so
        # GPS corrections always retain full corrective gain rather than
        # ever numerically collapsing.
        self.P[0, 0] = max(self.P[0, 0], 7.0)
        self.P[1, 1] = max(self.P[1, 1], 7.0)
        self.P[2, 2] = max(self.P[2, 2], 0.02)
        self._guard_against_non_finite()

    def _guard_against_non_finite(self) -> None:
        state_ok = bool(np.all(np.isfinite(self.state)))
        p_ok = bool(np.all(np.isfinite(self.P)))
        if state_ok and p_ok:
            self._last_good_state = self.state.copy()
            self._last_good_P = self.P.copy()
        else:
            self.state = self._last_good_state.copy()
            self.P = self._last_good_P.copy()
