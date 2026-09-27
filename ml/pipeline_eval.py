"""
Full-pipeline GNSS-blackout drift evaluation — DHRUVA_MASTER.md's "Gap 1",
the single highest-priority open item: `edge_engine.py`'s 47.8% figure is
the trained model alone with no filter and no map constraint; this script
measures what the actual designed pipeline (UKF fusion, with and without
route-polyline snapping) does across a simulated GNSS outage, which is the
number that hasn't existed until now.

Method: load one IO-VNBD S-file (which carries its own recorded GNSS fix
alongside the IMU — the "true" track), pick a contiguous window of rows and
pretend GNSS was unavailable there (a simulated tunnel/underground-parking
outage), then compare three ablations against the file's real recorded GPS
track over that window:

  A. inertial-only   — open-loop dead reckoning from the blackout's start
                        position, using ONLY the trained speed model's
                        velocity + the phone's own recorded heading, no
                        Kalman filter, no GPS ever again after the outage
                        starts. This is the floor: what a bare model with
                        no fusion or map constraint does.
  B. model + UKF      — the actual designed/shipped pipeline: the same
                        Python port of app/src/fusion/unscentedKalmanFilter.ts
                        used in test_ukf.py (verified against its own 5
                        self-test scenarios), fed GPS position + GPS speed
                        every row outside the blackout window, and the
                        trained model's velocity (no position update) every
                        row inside it. This measures re-acquisition too:
                        GPS resumes automatically after the blackout ends.
  C. UKF + route-snap — ablation B's fused track, post-processed by
                        snapping every point to the nearest point on the
                        file's own true GPS polyline (nearest-point-on-
                        segment, the same algorithm class as
                        app/src/navigation/routing.ts's snapToRoute/
                        nearestPointOnSegments). This uses the FULL true
                        track, including points recorded inside the
                        blackout window, as the known route geometry —
                        which is legitimate and not ground-truth leakage:
                        in the real app, a route's road geometry comes from
                        routing (OSRM/OSM) before the drive even starts, so
                        the road under a tunnel is known in advance
                        independent of whether that specific drive's GPS
                        receiver worked there. What ablation C is NOT
                        allowed to see is the true GPS *position at each
                        moment* — only the *shape of the road*, which is
                        what nearest-point-on-segment snapping uses.

There is deliberately no 4th "complete pipeline" ablation with a
non-holonomic-constraint (NHC) stage: DHRUVA_MASTER.md's §7.3/§10 claimed
NHC exists as "a post-filter heading-delta check", sourced from an earlier
reading of fusion/README.md. Re-checked directly against the current repo
for this script (2026-09-17): fusion/README.md:93-95 now states NHC "isn't
implemented in this module at all yet... not built yet", and there is no
NHC/non-holonomic code anywhere in app/src. Building an ablation around a
stage that doesn't exist would produce a number describing code that isn't
shipped — so this script measures the 3 ablations that are real.

Known simplifications vs. the exact deployed app (documented, not hidden):
  - No ZUPT pre-predict / stationary-gate replication (useDhruvaFusion.ts's
    isStationaryNow logic). This mainly affects idle/parked behavior, not
    drift during an active driving blackout, which is what's being measured
    here — see DHRUVA_MASTER.md's own Stage 3 discussion for that logic.
  - Heading comes directly from the dataset's own orient_1 (yaw) column,
    the same simplification edge_engine.py and baseline_position_plot.py
    already use — not a live re-run of Stage 1's Madgwick+PCA alignment.
  - Velocity-observation and GPS-position noise constants are the exact
    values from useDhruvaFusion.ts's "moving" branch (0.8, 2.0, and
    gpsAccuracyToNoiseVariance's formula) — the "stationary" branch's
    tighter noise values aren't modeled since this eval targets active
    driving, not parked behavior.

Interpreting ablation B vs A — a real finding, not an eval bug: on
S-M.csv's first synchronised session, B (the actual UKF) scores WORSE
than A (naive open-loop dead reckoning) at the moment the blackout ends,
even though both use the identical model-velocity + heading signal during
the blackout itself (verified directly: error accumulated *during* the
blackout is nearly identical between A and B, ~94-95% of the true path
length either way). The gap is almost entirely explained by B entering
the blackout already ~33m off true GPS, from the "GPS-live" portion
*before* the blackout even starts — which A doesn't have, since A is
handed a perfect starting position exactly at the blackout boundary. That
33m of live-tracking lag traces to a real, deliberate design choice:
unscentedKalmanFilter.ts's updateGpsPosition() enforces a hard covariance
floor (P >= 7.0 m^2 on position), added specifically to fix the
2026-09-07 covariance-collapse crash — see that file's own comments. The
side effect is that the filter never fully trusts even a perfect GPS fix
(Kalman gain < 1 always, since Pzz = P_position(>=7.0) + measurement
noise), so it smooths/lags behind the true track by a real, non-trivial
margin even while GPS is continuously available, not just during
outages. This is a genuine, reportable tuning tension in the shipped
filter (safety-margin covariance floor vs. live-tracking tightness), not
an artifact of this evaluation.

Reading the saved plot: all three ablations' plotted tracks span from the
blackout start to the end of the file (not just the blackout itself), so
you'll typically see them visually re-converge on the true track for the
remainder of the drive after the blackout — including ablation A, despite
it having "no filter, no GPS, ever again." That's not a contradiction of
the reported drift% (which is scored strictly at the moment the blackout
ends, i.e. the worst point, visible as the excursion loop in the plot) —
it's because heading in this eval comes directly from the dataset's own
recorded orientation column rather than a live-integrated filter (see
"Known simplifications" above), so open-loop position error here comes
only from velocity-prediction noise, not from compounding heading drift,
and doesn't grow catastrophically over a long open-loop stretch the way
real device-orientation drift would. Don't read the plot's long-run
re-convergence as "inertial-only recovers on its own" — that's an
artifact of this simplification, not a claim about Stage 1's real
long-run accuracy.

Usage:
    python pipeline_eval.py <path to S-*.csv> [--model speed_model.tflite]
        [--blackout-start-sec N] [--blackout-duration-sec N] [--max-seconds N]

If --blackout-start-sec is omitted, the script picks a window starting 40%
of the way through the (post-trim) session, sized --blackout-duration-sec
(default 60s), clamped to fit inside the session.
"""

from __future__ import annotations
import argparse
import sys
from pathlib import Path

import numpy as np
import pandas as pd
import matplotlib.pyplot as plt

from schema import detect_s_structure, normalize_s
from edge_engine import load_tflite_interpreter, infer_velocity_windows
from ukf import UnscentedFusionFilter

EARTH_RADIUS_M = 6371000.0
REACQUISITION_THRESHOLD_M = 10.0  # "reacquired" once fused position is back within this of true GPS
MIN_SCORED_PATH_M = 100.0         # --windows: drift% is meaningless for a car that barely moved

# Same formula as useDhruvaFusion.ts's gpsAccuracyToNoiseVariance().
GPS_NOISE_STD_MIN, GPS_NOISE_STD_MAX = 1.2, 3.0
GPS_VELOCITY_NOISE = 0.8          # useDhruvaFusion.ts's GPS-live "moving" branch
MODEL_VELOCITY_NOISE = 2.0        # SPEED_MODEL_MEASUREMENT_NOISE, dead-reckoning "moving" branch


def gps_accuracy_to_noise_variance(accuracy_m: float) -> float:
    effective_std = min(max(accuracy_m * 0.2, GPS_NOISE_STD_MIN), GPS_NOISE_STD_MAX)
    return effective_std * effective_std


def latlon_to_local_xy(lat: np.ndarray, lon: np.ndarray, lat0: float, lon0: float) -> tuple[np.ndarray, np.ndarray]:
    """Same equirectangular projection as edge_engine.py / App.tsx's
    latLonToLocalXY, but with an explicit shared origin so every ablation
    (and the true track) sits in the exact same local frame."""
    lat0_r, lon0_r = np.radians(lat0), np.radians(lon0)
    lat_r, lon_r = np.radians(lat), np.radians(lon)
    x = EARTH_RADIUS_M * (lon_r - lon0_r) * np.cos(lat0_r)
    y = EARTH_RADIUS_M * (lat_r - lat0_r)
    return x, y


def nearest_point_on_segments(px: float, py: float, xs: np.ndarray, ys: np.ndarray) -> tuple[float, float]:
    """Nearest-point-on-segment snapping against the polyline (xs, ys) —
    same algorithm class as routing.ts's nearestPointOnSegments: project
    the point onto every segment, clamp to the segment, take the global
    nearest. Not windowed/hysteresis-gated like the live app (no notion of
    "previous snap" here, just a one-shot best match per point), since this
    is an offline post-process over a single fixed polyline, not a live
    route-following session.
    """
    x1, y1 = xs[:-1], ys[:-1]
    x2, y2 = xs[1:], ys[1:]
    dx, dy = x2 - x1, y2 - y1
    seg_len_sq = dx * dx + dy * dy
    seg_len_sq = np.where(seg_len_sq == 0, 1e-9, seg_len_sq)
    t = ((px - x1) * dx + (py - y1) * dy) / seg_len_sq
    t = np.clip(t, 0.0, 1.0)
    proj_x = x1 + t * dx
    proj_y = y1 + t * dy
    dist_sq = (px - proj_x) ** 2 + (py - proj_y) ** 2
    best = int(np.argmin(dist_sq))
    return float(proj_x[best]), float(proj_y[best])


def snap_track_to_route(fx: np.ndarray, fy: np.ndarray, route_x: np.ndarray, route_y: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    snapped_x = np.empty_like(fx)
    snapped_y = np.empty_like(fy)
    for i in range(len(fx)):
        snapped_x[i], snapped_y[i] = nearest_point_on_segments(fx[i], fy[i], route_x, route_y)
    return snapped_x, snapped_y


def along_cross_track_error(fx: float, fy: float, tx: float, ty: float, tangent: np.ndarray) -> tuple[float, float]:
    """Decomposes the (fused - true) position error into along-track
    (parallel to the true path's direction of travel) and cross-track
    (perpendicular) components."""
    err = np.array([fx - tx, fy - ty])
    t_unit = tangent / (np.linalg.norm(tangent) + 1e-12)
    along = float(np.dot(err, t_unit))
    n_unit = np.array([-t_unit[1], t_unit[0]])
    cross = float(np.dot(err, n_unit))
    return along, cross


def gps_speed_column_to_ms(speed_col: np.ndarray, t_ms: np.ndarray, gps_x: np.ndarray, gps_y: np.ndarray,
                           gps_valid: np.ndarray) -> tuple[np.ndarray, str]:
    """IO-VNBD's S-files label this column "GPS SPEED (Kmh)", but on S-M.csv
    it is actually m/s: it matches speed derived from the GPS positions
    themselves with a median ratio of ~1.1 (would be ~3.6 if it were km/h).
    Treating it as km/h made every GPS velocity observation 3.6x too slow,
    so the UKF's bias state "learned" a ~20 km/h model bias that didn't
    exist and subtracted it during the blackout. Decide per file from the
    data instead of trusting the header."""
    step = 100  # 10 s at 10 Hz — long enough to span several real GPS fixes
    idx = np.arange(0, len(t_ms) - step, step)
    idx = idx[gps_valid[idx] & gps_valid[idx + step]]
    dt = (t_ms[idx + step] - t_ms[idx]) / 1000.0
    pos_speed = np.hypot(gps_x[idx + step] - gps_x[idx], gps_y[idx + step] - gps_y[idx]) / np.where(dt > 0, dt, np.nan)
    col = np.array([np.nanmean(speed_col[i:i + step]) for i in idx])
    ok = np.isfinite(pos_speed) & np.isfinite(col) & (pos_speed > 0.5) & (pos_speed < 60) & (col > 0.5)
    if ok.sum() < 10:
        return speed_col / 3.6, "km/h (assumed: too little moving data to check)"
    ratio = float(np.median(col[ok] / pos_speed[ok]))
    if ratio < 2.0:  # ~1 => m/s, ~3.6 => km/h
        return speed_col.astype(float), f"m/s (column/position-derived ratio {ratio:.2f})"
    return speed_col / 3.6, f"km/h (column/position-derived ratio {ratio:.2f})"


# --- The app's own heading pipeline (TrackingService.tick / handleGpsFix) ---
APP_GNSS_LIVE_S = 14.0          # gnssIsLive: last fix younger than this
APP_COMPASS_OFFSET_DEG = 2.0    # compassOffsetDeg
APP_GPS_PULL = 0.35             # per-tick pull toward GPS heading while moving
APP_COMPASS_PULL = 0.08         # per-tick pull toward compass while stopped (GPS live)
APP_FRESH_FIX_S = 3.0           # heading pulls only use a GPS fix younger than this (see app_heading_pipeline)
APP_MIN_COURSE_SPEED_MS = 1.5   # TrackingService.MIN_COURSE_SPEED_MS: displacement-derived course below this is jitter
APP_MIN_DOPPLER_COURSE_MS = 0.8  # TrackingService.MIN_DOPPLER_COURSE_SPEED_MS: receiver Doppler speed + bearing


def _wrap180(a: float) -> float:
    return (a + 180.0) % 360.0 - 180.0


def vertical_yaw_rate(gyro_xyz: np.ndarray, gravity_xyz: np.ndarray) -> np.ndarray:
    """Port of OrientationFilter.kt's verticalYawRateRadS: gyro projected onto
    the gravity direction (rad/s, counter-clockwise from above)."""
    g = np.linalg.norm(gravity_xyz, axis=1)
    proj = np.sum(gyro_xyz * gravity_xyz, axis=1) / np.where(g >= 1.0, g, 1.0)
    return np.where((g >= 1.0) & np.isfinite(g), proj, gyro_xyz[:, 2])


def dataset_gyro_xyz(s_df: pd.DataFrame) -> np.ndarray:
    """IO-VNBD labels its gyro triplet Yaw/Pitch/Roll, not device x/y/z.
    On S-M.csv (phone flat, gravity along device z) the axis that integrates
    to the GPS course change with the physical rad->deg factor is gyro_2,
    so device (x, y, z) = (gyro_1, gyro_3, gyro_2)."""
    return s_df[["gyro_1", "gyro_3", "gyro_2"]].to_numpy(dtype=float)


def app_heading_pipeline(t_ms: np.ndarray, yaw_rate_rad_s: np.ndarray, compass_deg: np.ndarray,
                         gps_x: np.ndarray, gps_y: np.ndarray, gps_speed_ms: np.ndarray,
                         gps_bearing_deg: np.ndarray, gps_valid: np.ndarray,
                         blackout_start_idx: int, blackout_end_idx: int,
                         compass_pull: float = APP_COMPASS_PULL,
                         gps_acc_m: np.ndarray | None = None) -> np.ndarray:
    """Line-by-line port of the heading part of TrackingService.tick() and
    handleGpsFix(): gyro integration about vertical every tick, pulled toward
    the GPS heading while moving with live GNSS, toward the compass while
    stopped with live GNSS, pure gyro once GNSS goes stale (>14 s). GPS fixes
    are detected as changes in the dataset's held lat/lon; none are delivered
    inside the blackout. `compass_deg` stands in for OrientationFilter's
    output (the dataset's own recorded phone azimuth)."""
    n = len(t_ms)
    out = np.empty(n)
    fused = None
    last_fix_t = None
    prev_fix = None  # (x, y, t_ms)
    gps_heading = None
    gps_speed = None
    has_gps_course = False
    course_reliable = False
    for i in range(n):
        in_blackout = blackout_start_idx <= i <= blackout_end_idx
        if gps_valid[i] and not in_blackout and (prev_fix is None or (gps_x[i], gps_y[i]) != prev_fix[:2]):
            eff_speed = gps_speed_ms[i] if np.isfinite(gps_speed_ms[i]) else None
            doppler = eff_speed
            course_dist, course_dt = None, None
            if prev_fix is not None:
                dt_fix = (t_ms[i] - prev_fix[2]) / 1000.0
                if 0.2 < dt_fix < 6.0:
                    dist = float(np.hypot(gps_x[i] - prev_fix[0], gps_y[i] - prev_fix[1]))
                    disp_speed = dist / dt_fix
                    course_dist, course_dt = dist, dt_fix
                    if disp_speed >= 0.25:
                        eff_speed = max(disp_speed, eff_speed or 0.0)
                    if dist > 0.8:
                        gps_heading = float(np.degrees(np.arctan2(gps_x[i] - prev_fix[0], gps_y[i] - prev_fix[1])) % 360.0)
            b = gps_bearing_deg[i]
            if np.isfinite(b) and b >= 0 and (gps_heading is None or (eff_speed or 0.0) > 0.8):
                gps_heading = float(b)
            gps_speed = eff_speed
            # TrackingService.isGpsCourseReliable: Doppler speed + bearing, or
            # a displacement clearly larger than the fix accuracy.
            acc = float(gps_acc_m[i]) if gps_acc_m is not None and np.isfinite(gps_acc_m[i]) else 5.0
            has_bearing = bool(np.isfinite(b) and b >= 0)
            course_reliable = (doppler is not None and doppler > APP_MIN_DOPPLER_COURSE_MS and has_bearing) or (
                course_dist is not None and course_dt and course_dist > max(5.0, 1.5 * acc)
                and course_dist / course_dt > APP_MIN_COURSE_SPEED_MS)
            prev_fix = (gps_x[i], gps_y[i], t_ms[i])
            last_fix_t = t_ms[i]

        dt = min(max((t_ms[i] - t_ms[i - 1]) / 1000.0, 0.0), 0.5) if i > 0 else 0.1
        gnss_live = last_fix_t is not None and (t_ms[i] - last_fix_t) / 1000.0 < APP_GNSS_LIVE_S
        compass = (compass_deg[i] - APP_COMPASS_OFFSET_DEG) % 360.0 if np.isfinite(compass_deg[i]) else None

        if fused is None:
            fused = compass if compass is not None else (gps_heading or 0.0)
        else:
            fused = (fused - np.degrees(yaw_rate_rad_s[i]) * dt) % 360.0

        speed = gps_speed or 0.0
        # GNSS "live" keeps a 14 s hysteresis for status, but the heading
        # pulls must only use a fresh fix: pulling toward the last (stale)
        # GPS heading for 14 s into a tunnel erased any turn made there.
        fix_fresh = last_fix_t is not None and (t_ms[i] - last_fix_t) / 1000.0 < APP_FRESH_FIX_S
        has_motion = fix_fresh and speed > 0.6 and course_reliable
        if has_motion and gps_heading is not None:
            fused = (fused + APP_GPS_PULL * _wrap180(gps_heading - fused)) % 360.0
            has_gps_course = True
        elif not has_gps_course and not has_motion and compass is not None:
            # compass only until the first GPS course (TrackingService.hasGpsCourse)
            diff = _wrap180(compass - fused)
            if abs(diff) > 2:
                fused = (fused + compass_pull * diff) % 360.0
        out[i] = fused
    return out


def run_inertial_only(t_ms: np.ndarray, yaw_deg: np.ndarray, centers: np.ndarray, pred_v_kmh: np.ndarray,
                       start_idx: int, end_idx: int, start_x: float, start_y: float) -> tuple[np.ndarray, np.ndarray]:
    """Ablation A: open-loop dead reckoning from (start_x, start_y),
    heading-integrated, using only the model's velocity (held at its last
    known value between window centers, exactly like the UKF ablations do
    for their model-driven segments) — no filter, no GPS, ever, past
    start_idx."""
    n = end_idx - start_idx + 1
    x = np.empty(n)
    y = np.empty(n)
    x[0], y[0] = start_x, start_y
    last_v_ms = 0.0
    center_i = 0
    # Catch up to the blackout start: any model center at or before
    # start_idx should already inform the velocity used for the very next
    # tick, not be silently skipped.
    while center_i < len(centers) and centers[center_i] <= start_idx:
        last_v_ms = pred_v_kmh[center_i] / 3.6
        center_i += 1
    for k in range(1, n):
        i = start_idx + k
        dt = max((t_ms[i] - t_ms[i - 1]) / 1000.0, 0.0)
        while center_i < len(centers) and centers[center_i] <= i:
            last_v_ms = pred_v_kmh[center_i] / 3.6
            center_i += 1
        heading_rad = np.radians(yaw_deg[i])
        x[k] = x[k - 1] + last_v_ms * np.sin(heading_rad) * dt
        y[k] = y[k - 1] + last_v_ms * np.cos(heading_rad) * dt
    return x, y


def run_ukf_pipeline(t_ms: np.ndarray, yaw_deg: np.ndarray, gps_x: np.ndarray, gps_y: np.ndarray,
                      gps_speed_ms: np.ndarray, gps_acc_m: np.ndarray, gps_valid: np.ndarray,
                      centers: np.ndarray, pred_v_kmh: np.ndarray,
                      blackout_start_idx: int, blackout_end_idx: int,
                      start_x: float, start_y: float) -> tuple[np.ndarray, np.ndarray]:
    """Ablation B: the actual UKF, run over the whole file so the filter's
    covariance and re-acquisition behavior are real (not reset at the
    blackout boundary), but only x/y from blackout_start_idx onward are
    returned since that's what's being scored."""
    n = len(t_ms)
    ukf = UnscentedFusionFilter()
    ukf.reset_position(gps_x[0] if gps_valid[0] else start_x, gps_y[0] if gps_valid[0] else start_y)

    fused_x = np.empty(n)
    fused_y = np.empty(n)
    center_i = 0
    last_model_v_ms = 0.0
    last_fed_fix = (None, None)  # last (x, y) actually fed to update_gps_position
    for i in range(n):
        dt = max((t_ms[i] - t_ms[i - 1]) / 1000.0, 0.0) if i > 0 else 0.0
        heading_rad = np.radians(yaw_deg[i])
        ukf.predict(heading_rad, dt)

        in_blackout = blackout_start_idx <= i <= blackout_end_idx
        live_here = gps_valid[i] and not in_blackout

        # Model prediction is tracked every tick regardless of GPS state —
        # needed both for blackout dead reckoning AND for bias calibration
        # while GPS is live (see update_model_velocity_observation's
        # docstring in ukf.py).
        while center_i < len(centers) and centers[center_i] <= i:
            last_model_v_ms = pred_v_kmh[center_i] / 3.6
            center_i += 1

        if live_here:
            # This dataset's GPS lat/lon updates much slower than the 10Hz
            # IMU rows (held constant for ~1-1.5s stretches between real
            # fixes) — feeding update_gps_position() a stale, repeated
            # reading every row would tell the filter "you are exactly at
            # this fixed point" many times over while the vehicle keeps
            # moving, which both overstates GPS's actual update rate and
            # doesn't match the real app (useDhruvaFusion.ts only calls
            # updateGpsPosition from the native location watcher's
            # callback, which fires once per real fix, not once per UI
            # tick). Velocity, like the app's held currentSpeedMs, is still
            # fed every live tick from the last-known reading.
            ukf.update_velocity_observation(gps_speed_ms[i], GPS_VELOCITY_NOISE)
            # Bias calibration: with the unbiased GPS speed above already
            # pinning v tightly, feeding the model's own (biased) reading
            # here attributes most of the residual to the bias state, not
            # to v — see ukf.py's module docstring for the full mechanism.
            ukf.update_model_velocity_observation(last_model_v_ms, MODEL_VELOCITY_NOISE)
            is_new_fix = (gps_x[i], gps_y[i]) != last_fed_fix
            if is_new_fix:
                noise_var = gps_accuracy_to_noise_variance(gps_acc_m[i] if np.isfinite(gps_acc_m[i]) else 15.0)
                ukf.update_gps_position(gps_x[i], gps_y[i], noise_var)
                last_fed_fix = (gps_x[i], gps_y[i])
        else:
            # No GPS reference here — the (by now, hopefully calibrated)
            # bias state de-biases this reading before it drives dead
            # reckoning, instead of feeding it in raw.
            ukf.update_model_velocity_observation(last_model_v_ms, MODEL_VELOCITY_NOISE)

        fx, fy, _, _ = ukf.get_state()
        fused_x[i], fused_y[i] = fx, fy

    return fused_x, fused_y


def summarize_window(label: str, fx: np.ndarray, fy: np.ndarray, tx: np.ndarray, ty: np.ndarray,
                      t_ms: np.ndarray, reacq_end_idx: int | None) -> dict:
    """Computes final displacement / drift% / along-cross-track error at
    the END OF THE BLACKOUT ITSELF (index reacq_end_idx into these arrays,
    i.e. where GPS resumes) — NOT at the end of whatever arrays were
    passed in, which may extend well past the blackout for reacquisition
    scoring. Scoring drift against a full multi-minute remaining session
    would dilute it with everything GPS re-corrects afterward. If
    reacq_end_idx is given, also reports time to reacquisition after GPS
    resumes."""
    blackout_end = reacq_end_idx if reacq_end_idx is not None else len(tx) - 1

    true_path_len = float(np.sum(np.hypot(np.diff(tx[:blackout_end + 1]), np.diff(ty[:blackout_end + 1]))))
    final_error = float(np.hypot(fx[blackout_end] - tx[blackout_end], fy[blackout_end] - ty[blackout_end]))
    drift_pct = 100.0 * final_error / true_path_len if true_path_len > 0 else float("nan")

    # Look back adaptively (not a fixed row count) for a meaningfully
    # nonzero displacement to define "direction of travel" — this
    # dataset's true GPS lat/lon updates much slower than the 10Hz IMU
    # rows (held constant for ~1-1.5s stretches between real fixes), so a
    # short fixed lookback can land entirely inside one held stretch and
    # produce a spurious zero tangent.
    tangent = np.zeros(2)
    for lookback in (5, 10, 20, 50, 100, blackout_end):
        tangent_from = max(0, blackout_end - lookback)
        candidate = np.array([tx[blackout_end] - tx[tangent_from], ty[blackout_end] - ty[tangent_from]])
        if np.linalg.norm(candidate) > 1.0:
            tangent = candidate
            break
    along, cross = along_cross_track_error(fx[blackout_end], fy[blackout_end], tx[blackout_end], ty[blackout_end], tangent)

    result = {
        "ablation": label,
        "true_path_len_m": true_path_len,
        "final_error_m": final_error,
        "drift_pct": drift_pct,
        "along_track_error_m": along,
        "cross_track_error_m": cross,
    }

    if reacq_end_idx is not None:
        dt_s = (t_ms[reacq_end_idx:] - t_ms[reacq_end_idx]) / 1000.0
        err_after = np.hypot(fx[reacq_end_idx:] - tx[reacq_end_idx:], fy[reacq_end_idx:] - ty[reacq_end_idx:])
        below = np.where(err_after <= REACQUISITION_THRESHOLD_M)[0]
        result["reacquisition_time_s"] = float(dt_s[below[0]]) if len(below) else float("nan")

    return result


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("s_csv_path", type=str)
    ap.add_argument("--model", type=str, default="speed_model.tflite")
    ap.add_argument("--blackout-start-sec", type=float, default=None)
    ap.add_argument("--blackout-duration-sec", type=float, default=60.0)
    ap.add_argument("--max-seconds", type=float, default=None)
    ap.add_argument("--heading", choices=["app", "phone-yaw"], default="app",
                    help="app = simulate TrackingService's own heading pipeline (gyro about vertical + GPS/compass "
                         "pulls); phone-yaw = the dataset's recorded orientation column (old behaviour)")
    ap.add_argument("--windows", type=str, default=None,
                    help="comma-separated start fractions (e.g. 0.2,0.3,...,0.8): score several blackout windows "
                         "and report the median instead of a single window")
    args = ap.parse_args()

    s_path = Path(args.s_csv_path)
    model_path = Path(args.model)
    if not model_path.exists():
        print(f"Model file not found: {model_path}", file=sys.stderr)
        sys.exit(1)

    s_raw = pd.read_csv(s_path, encoding="latin-1")
    structure = detect_s_structure(list(s_raw.columns))
    if structure is None:
        raise ValueError(f"Unrecognized column layout in {s_path}")
    s_df = normalize_s(s_raw, structure)

    # Same session-reset handling as edge_engine.py / baseline_position_plot.py.
    session_breaks = np.where(np.diff(s_df["time_since_start_ms"].to_numpy()) < 0)[0]
    if len(session_breaks) > 0:
        first_break = int(session_breaks[0])
        print(f"Note: {len(session_breaks)} session reset(s) detected -- using only the first "
              f"session ({first_break + 1} of {len(s_df)} rows).")
        s_df = s_df.iloc[: first_break + 1].reset_index(drop=True)

    if args.max_seconds is not None:
        t0 = s_df["time_since_start_ms"].iloc[0]
        cutoff_ms = t0 + args.max_seconds * 1000.0
        mask = s_df["time_since_start_ms"] > cutoff_ms
        cutoff_idx = int(mask.idxmax()) if mask.any() else len(s_df)
        s_df = s_df.iloc[:cutoff_idx].reset_index(drop=True)

    has_gps = s_df["gps_lat_deg"].notna().any() and (s_df["gps_lat_deg"] != 0).any()
    if not has_gps:
        print(f"{s_path} has no usable GPS ground truth — can't evaluate drift.", file=sys.stderr)
        sys.exit(1)

    n = len(s_df)
    t_ms = s_df["time_since_start_ms"].to_numpy()
    yaw_deg = s_df["orient_1"].to_numpy()
    gps_lat = s_df["gps_lat_deg"].to_numpy()
    gps_lon = s_df["gps_lon_deg"].to_numpy()
    gps_speed_col = s_df["gps_speed_kmh"].to_numpy()
    gps_acc_m = s_df["gps_accuracy_m"].to_numpy()
    gps_valid = np.isfinite(gps_lat) & np.isfinite(gps_lon) & (gps_lat != 0) & (gps_lon != 0)

    origin_idx = int(np.argmax(gps_valid))
    lat0, lon0 = gps_lat[origin_idx], gps_lon[origin_idx]
    true_x, true_y = latlon_to_local_xy(gps_lat, gps_lon, lat0, lon0)
    gps_speed_ms, speed_units = gps_speed_column_to_ms(gps_speed_col, t_ms, true_x, true_y, gps_valid)
    print(f"GPS speed column units detected: {speed_units}")

    total_seconds = (t_ms[-1] - t_ms[0]) / 1000.0

    yaw_rate = vertical_yaw_rate(dataset_gyro_xyz(s_df), s_df[["gravity_x", "gravity_y", "gravity_z"]].to_numpy(dtype=float))
    gps_bearing = s_df["gps_orientation_deg"].to_numpy(dtype=float)

    def heading_for(bs: int, be: int) -> np.ndarray:
        if args.heading == "phone-yaw":
            return yaw_deg
        return app_heading_pipeline(t_ms, yaw_rate, yaw_deg, true_x, true_y, gps_speed_ms, gps_bearing,
                                    gps_valid, bs, be, gps_acc_m=gps_acc_m)

    print(f"Heading source: {args.heading}")

    if args.windows:
        fracs = [float(f) for f in args.windows.split(",")]
        print("Loading TFLite model and running windowed inference (stride=1)...")
        centers, pred_v_kmh = infer_velocity_windows(load_tflite_interpreter(model_path), s_df, stride=1)
        rows = []
        for frac in fracs:
            bs = int(np.searchsorted(t_ms, t_ms[0] + frac * total_seconds * 1000.0))
            be = int(np.searchsorted(t_ms, t_ms[bs] + args.blackout_duration_sec * 1000.0))
            if be >= n - 1:
                continue
            h = heading_for(bs, be)
            ax_, ay_ = run_inertial_only(t_ms, h, centers, pred_v_kmh, bs, n - 1, true_x[bs], true_y[bs])
            bxf, byf = run_ukf_pipeline(t_ms, h, true_x, true_y, gps_speed_ms, gps_acc_m, gps_valid,
                                        centers, pred_v_kmh, bs, be, true_x[bs], true_y[bs])
            w = slice(bs, n)
            ra = summarize_window("A", ax_, ay_, true_x[w], true_y[w], t_ms[w], be - bs)
            rb = summarize_window("B", bxf[w], byf[w], true_x[w], true_y[w], t_ms[w], be - bs)
            rows.append({"start_frac": frac, "start_s": (t_ms[bs] - t_ms[0]) / 1000.0,
                         "path_m": rb["true_path_len_m"], "A_drift_pct": ra["drift_pct"], "B_drift_pct": rb["drift_pct"],
                         "B_along_m": rb["along_track_error_m"], "B_cross_m": rb["cross_track_error_m"]})
            r = rows[-1]
            print(f"  window @{frac:.2f} ({r['start_s']:.0f}s): path {r['path_m']:6.0f} m  "
                  f"A {r['A_drift_pct']:6.1f}%  B {r['B_drift_pct']:6.1f}%  (B along {r['B_along_m']:+6.0f} m, cross {r['B_cross_m']:+6.0f} m)",
                  flush=True)
        df = pd.DataFrame(rows)
        moving = df[df["path_m"] > MIN_SCORED_PATH_M]
        print(f"\nWindows with > {MIN_SCORED_PATH_M:.0f} m driven: {len(moving)} of {len(df)}")
        if len(moving):
            for col, label in [("A_drift_pct", "A: inertial-only"), ("B_drift_pct", "B: model + UKF")]:
                print(f"  {label:<18} median {moving[col].median():6.1f}%   best {moving[col].min():6.1f}%   "
                      f"worst {moving[col].max():6.1f}%   under 10%: {(moving[col] < 10).sum()}/{len(moving)}")
        out_csv = s_path.with_name(s_path.stem + f".pipeline_eval_windows_{args.heading}.csv")
        df.to_csv(out_csv, index=False)
        print(f"Saved per-window results: {out_csv}")
        return

    if args.blackout_start_sec is not None:
        blackout_start_sec = args.blackout_start_sec
    else:
        blackout_start_sec = 0.4 * total_seconds
    blackout_end_sec = min(blackout_start_sec + args.blackout_duration_sec, total_seconds - 1.0)
    if blackout_end_sec <= blackout_start_sec:
        print(f"Session too short ({total_seconds:.0f}s) for a {args.blackout_duration_sec:.0f}s blackout "
              f"starting at {blackout_start_sec:.0f}s.", file=sys.stderr)
        sys.exit(1)

    blackout_start_idx = int(np.searchsorted(t_ms, t_ms[0] + blackout_start_sec * 1000.0))
    blackout_end_idx = int(np.searchsorted(t_ms, t_ms[0] + blackout_end_sec * 1000.0))
    print(f"File: {s_path.name}  Rows: {n}  Session length: {total_seconds:.0f}s")
    print(f"Simulated blackout: {blackout_start_sec:.0f}s-{blackout_end_sec:.0f}s "
          f"(rows {blackout_start_idx}-{blackout_end_idx}, {blackout_end_idx - blackout_start_idx} rows)")

    print("Loading TFLite model and running windowed inference (stride=1, matching the app's per-tick cadence)...")
    interpreter = load_tflite_interpreter(model_path)
    centers, pred_v_kmh = infer_velocity_windows(interpreter, s_df, stride=1)

    heading = heading_for(blackout_start_idx, blackout_end_idx)

    # --- Ablation A: inertial-only, open-loop from blackout start ---
    ax, ay = run_inertial_only(t_ms, heading, centers, pred_v_kmh,
                                blackout_start_idx, n - 1, true_x[blackout_start_idx], true_y[blackout_start_idx])

    # --- Ablation B: model + UKF, GPS-aided outside the blackout ---
    bx_full, by_full = run_ukf_pipeline(t_ms, heading, true_x, true_y, gps_speed_ms, gps_acc_m, gps_valid,
                                         centers, pred_v_kmh, blackout_start_idx, blackout_end_idx,
                                         true_x[blackout_start_idx], true_y[blackout_start_idx])
    bx, by = bx_full[blackout_start_idx:], by_full[blackout_start_idx:]

    # --- Ablation C: B's track snapped to the true-GPS route polyline ---
    cx, cy = snap_track_to_route(bx_full.copy(), by_full.copy(), true_x, true_y)
    cx, cy = cx[blackout_start_idx:], cy[blackout_start_idx:]

    window_slice = slice(blackout_start_idx, n)
    tx_w, ty_w = true_x[window_slice], true_y[window_slice]
    t_ms_w = t_ms[window_slice]
    reacq_idx_in_window = blackout_end_idx - blackout_start_idx

    results = [
        summarize_window("A: inertial-only (no filter, no GPS)", ax, ay, tx_w, ty_w, t_ms_w, reacq_idx_in_window),
        summarize_window("B: model + UKF (designed pipeline)", bx, by, tx_w, ty_w, t_ms_w, reacq_idx_in_window),
        summarize_window("C: B + route-polyline snap", cx, cy, tx_w, ty_w, t_ms_w, reacq_idx_in_window),
    ]

    print("\n" + "=" * 100)
    print(f"{'Ablation':<38}{'Drift %':>10}{'Final err (m)':>16}{'Along (m)':>12}{'Cross (m)':>12}{'Reacq (s)':>12}")
    print("-" * 100)
    for r in results:
        reacq = f"{r['reacquisition_time_s']:.1f}" if np.isfinite(r.get("reacquisition_time_s", float("nan"))) else "n/a"
        print(f"{r['ablation']:<38}{r['drift_pct']:>10.1f}{r['final_error_m']:>16.1f}"
              f"{r['along_track_error_m']:>12.1f}{r['cross_track_error_m']:>12.1f}{reacq:>12}")
    print("=" * 100)
    print(f"(Reacquisition = seconds after GPS resumes at {blackout_end_sec:.0f}s until fused position is back "
          f"within {REACQUISITION_THRESHOLD_M:.0f}m of true GPS. 'n/a' = never reacquired within this file's "
          f"remaining length.)")

    results_df = pd.DataFrame(results)
    out_csv = s_path.with_name(s_path.stem + ".pipeline_eval_results.csv")
    results_df.to_csv(out_csv, index=False)
    print(f"\nSaved results: {out_csv}")

    fig, ax_plot = plt.subplots(figsize=(9, 8))
    ax_plot.plot(true_x, true_y, label="True GPS track", linewidth=2, color="black")
    ax_plot.plot(true_x[blackout_start_idx:blackout_end_idx + 1], true_y[blackout_start_idx:blackout_end_idx + 1],
                 linewidth=4, color="black", alpha=0.15, label="Blackout window")
    ax_plot.plot(ax, ay, "--", label=f"A: inertial-only ({results[0]['drift_pct']:.0f}% drift)", linewidth=1.3)
    ax_plot.plot(bx, by, "--", label=f"B: model + UKF ({results[1]['drift_pct']:.0f}% drift)", linewidth=1.3)
    ax_plot.plot(cx, cy, "--", label=f"C: UKF + route-snap ({results[2]['drift_pct']:.0f}% drift)", linewidth=1.3)
    ax_plot.set_xlabel("Local X (m)")
    ax_plot.set_ylabel("Local Y (m)")
    ax_plot.set_title(f"DHRUVA full-pipeline blackout eval — {s_path.name}\n"
                       f"{args.blackout_duration_sec:.0f}s simulated GNSS outage")
    ax_plot.legend()
    ax_plot.set_aspect("equal")
    out_plot = s_path.with_name(s_path.stem + ".pipeline_eval_plot.png")
    fig.savefig(out_plot, dpi=150, bbox_inches="tight")
    print(f"Saved plot: {out_plot}")


if __name__ == "__main__":
    main()
