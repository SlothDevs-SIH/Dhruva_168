"""
Python port of app/src/fusion/unscentedKalmanFilter.ts — kept intentionally
line-for-line faithful (same sigma-point machinery, same scaled-unscented
parameters, same covariance floor, same NaN guard) so that pipeline_eval.py
measures the drift of the filter that actually ships, not a re-derived
approximation of it.

State = [x, y, v] (local-frame east/north metres, speed m/s), same scope
cut as the TypeScript original: heading comes in externally each tick, not
as a state variable. See the .ts file's header comment for the full
rationale (alpha=1/beta=2/kappa=0 scaled unscented transform, why a UKF
here rather than a plain KF, and the 2026-09-07 covariance-collapse crash
this replaced).

If unscentedKalmanFilter.ts changes, this file should be re-derived from it
rather than drifting into a second, subtly different implementation.
"""

from __future__ import annotations
from dataclasses import dataclass, field
import math
import numpy as np

N = 3
ALPHA = 1.0
BETA = 2.0
KAPPA = 0.0
LAMBDA = ALPHA * ALPHA * (N + KAPPA) - N  # = 0 for these params
SPREAD = math.sqrt(N + LAMBDA)  # = sqrt(3)
WM0 = LAMBDA / (N + LAMBDA)  # = 0
WC0 = LAMBDA / (N + LAMBDA) + (1 - ALPHA * ALPHA + BETA)  # = 2
WI = 1.0 / (2 * (N + LAMBDA))  # = 1/6, shared by all 2N off-center points


def _cholesky3(P: np.ndarray) -> np.ndarray:
    """Lower-triangular L such that L L^T = P, clamping near-zero/negative
    diagonal terms to a tiny epsilon instead of producing NaN — same
    degenerate-but-finite fallback as the TS original."""
    eps = 1e-9
    l00 = math.sqrt(max(P[0, 0], eps))
    l10 = P[1, 0] / l00
    l11 = math.sqrt(max(P[1, 1] - l10 * l10, eps))
    l20 = P[2, 0] / l00
    l21 = (P[2, 1] - l20 * l10) / l11
    l22 = math.sqrt(max(P[2, 2] - l20 * l20 - l21 * l21, eps))
    return np.array([
        [l00, 0.0, 0.0],
        [l10, l11, 0.0],
        [l20, l21, l22],
    ])


def _sigma_points(mean: np.ndarray, P: np.ndarray) -> np.ndarray:
    """Returns the 2N+1 sigma points, shape (7, 3)."""
    L = _cholesky3(P)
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


class UnscentedFusionFilter:
    def __init__(self, config: FusionConfig | None = None):
        self.config = config or FusionConfig()
        self.state = np.array([0.0, 0.0, 0.0])
        self.P = np.array([
            [10.0, 0.0, 0.0],
            [0.0, 10.0, 0.0],
            [0.0, 0.0, 5.0],
        ])
        self._last_good_state = self.state.copy()
        self._last_good_P = self.P.copy()

    def get_state(self) -> tuple[float, float, float]:
        return float(self.state[0]), float(self.state[1]), float(self.state[2])

    def get_position_uncertainty_m(self) -> float:
        raw = math.sqrt(max(self.P[0, 0], 0.0) + max(self.P[1, 1], 0.0))
        return raw if math.isfinite(raw) else 0.0

    def reset_position(self, x: float, y: float) -> None:
        self.state = np.array([x, y, 0.0])
        self.P = np.array([
            [5.0, 0.0, 0.0],
            [0.0, 5.0, 0.0],
            [0.0, 0.0, 0.1],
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
            ])

        sigmas = np.array([f(s) for s in _sigma_points(self.state, self.P)])
        mean = _weighted_mean(sigmas)
        cov = _weighted_cov(sigmas, mean)

        Q = np.array([
            [self.config.process_noise_position * dt_sec, 0.0, 0.0],
            [0.0, self.config.process_noise_position * dt_sec, 0.0],
            [0.0, 0.0, self.config.process_noise_velocity * dt_sec],
        ])
        new_velocity = max(mean[2], 0.0)
        self.state = np.array([mean[0], mean[1], new_velocity])
        self.P = cov + Q
        self._guard_against_non_finite()

    def update_velocity_observation(self, measured_v: float, measurement_noise: float) -> None:
        if not (math.isfinite(measured_v) and math.isfinite(measurement_noise)) or measurement_noise <= 0:
            return
        sigmas = _sigma_points(self.state, self.P)
        z = sigmas[:, 2:3]  # h(s) = v
        z_mean = _weighted_mean(z)
        Pzz = _weighted_cov(z, z_mean)[0, 0] + measurement_noise
        Pxz = _weighted_cross_cov(sigmas, self.state, z, z_mean)  # 3x1

        K = Pxz[:, 0] / Pzz  # 3,
        innovation = measured_v - z_mean[0]

        final_v = 0.0 if measured_v == 0 else max(self.state[2] + K[2] * innovation, 0.0)

        # Zero-velocity observation confirms stationarity — suppress the
        # position correction (and its covariance shrinkage) entirely,
        # same as the TS original's "effectiveK" zeroing.
        suppress_position_correction = measured_v == 0
        effective_K = np.array([
            0.0 if suppress_position_correction else K[0],
            0.0 if suppress_position_correction else K[1],
            K[2],
        ])
        new_state = self.state + effective_K * innovation
        new_state[2] = final_v
        new_P = self.P - Pzz * np.outer(effective_K, effective_K)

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
        Pxz = _weighted_cross_cov(sigmas, self.state, z, z_mean)  # 3x2
        Pzz_inv = _invert2x2(Pzz)

        K = Pxz @ Pzz_inv  # 3x2
        innovation = np.array([measured_x - z_mean[0], measured_y - z_mean[1]])

        # Only x/y get the K-driven correction, matching the TS original —
        # velocity is left unchanged (just clamped), not corrected via the
        # position innovation's cross-correlation.
        correction = K @ innovation  # 3,
        new_state = self.state.copy()
        new_state[0] = self.state[0] + correction[0]
        new_state[1] = self.state[1] + correction[1]
        new_state[2] = max(self.state[2], 0.0)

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
