"""
Tests for pipeline_eval.py — the full-pipeline GNSS-blackout drift
evaluation harness (DHRUVA_MASTER.md's "Gap 1"). Unit-tests the geometry/
filter-orchestration logic directly with synthetic, hand-crafted inputs
(so assertions are exact, not dependent on the trained model's output on
data it never saw), plus one CLI smoke test against the real model,
matching test_edge_engine.py's existing pattern of exercising the real
speed_model.tflite end to end rather than mocking it.
"""
import subprocess
import sys
from pathlib import Path

import matplotlib
matplotlib.use("Agg")

import numpy as np
import pandas as pd
import pytest

import pipeline_eval as pe
from test_edge_engine import _s_dataframe, _write_s_csv

MODEL_PATH = Path(__file__).resolve().parent / "speed_model.tflite"


class TestNearestPointOnSegments:
    def test_snaps_onto_a_horizontal_segment(self):
        xs = np.array([0.0, 10.0, 20.0])
        ys = np.array([0.0, 0.0, 0.0])
        x, y = pe.nearest_point_on_segments(5.0, 3.0, xs, ys)
        assert x == pytest.approx(5.0)
        assert y == pytest.approx(0.0)

    def test_clamps_to_segment_endpoint_past_the_end(self):
        xs = np.array([0.0, 10.0])
        ys = np.array([0.0, 0.0])
        x, y = pe.nearest_point_on_segments(50.0, 5.0, xs, ys)
        assert x == pytest.approx(10.0)
        assert y == pytest.approx(0.0)

    def test_picks_the_nearer_of_two_segments(self):
        xs = np.array([0.0, 10.0, 10.0])
        ys = np.array([0.0, 0.0, 10.0])
        x, y = pe.nearest_point_on_segments(9.0, 8.0, xs, ys)
        assert x == pytest.approx(10.0)
        assert y == pytest.approx(8.0)


class TestGpsAccuracyToNoiseVariance:
    def test_clamped_to_min_std(self):
        # Very good accuracy (1m) would imply std < 1.2 uncorrected -- clamped up.
        assert pe.gps_accuracy_to_noise_variance(1.0) == pytest.approx(1.2 ** 2)

    def test_clamped_to_max_std(self):
        # Very poor accuracy (100m) would imply std > 3.0 uncorrected -- clamped down.
        assert pe.gps_accuracy_to_noise_variance(100.0) == pytest.approx(3.0 ** 2)

    def test_unclamped_middle_of_range(self):
        # accuracy=10 -> std=2.0, within [1.2, 3.0].
        assert pe.gps_accuracy_to_noise_variance(10.0) == pytest.approx(4.0)


class TestRunInertialOnly:
    def test_matches_constant_velocity_heading_north(self):
        """Model velocity held at a constant 10 m/s, heading due north
        (compass bearing 0) the whole window -- should match the exact
        closed-form displacement, not just "roughly north"."""
        n = 50
        t_ms = np.arange(n, dtype=np.float64) * 100.0  # 10Hz
        yaw_deg = np.zeros(n)
        centers = np.array([0])
        pred_v_kmh = np.array([36.0])  # 10 m/s
        x, y = pe.run_inertial_only(t_ms, yaw_deg, centers, pred_v_kmh, 0, n - 1, 0.0, 0.0)
        expected_final_y = 10.0 * ((n - 1) * 0.1)  # v * total_dt
        assert x[-1] == pytest.approx(0.0, abs=1e-6)
        assert y[-1] == pytest.approx(expected_final_y, rel=1e-3)

    def test_zero_velocity_stays_put(self):
        n = 20
        t_ms = np.arange(n, dtype=np.float64) * 100.0
        yaw_deg = np.zeros(n)
        centers = np.array([0])
        pred_v_kmh = np.array([0.0])
        x, y = pe.run_inertial_only(t_ms, yaw_deg, centers, pred_v_kmh, 0, n - 1, 5.0, 5.0)
        assert x[-1] == pytest.approx(5.0)
        assert y[-1] == pytest.approx(5.0)


class TestRunUkfPipeline:
    def test_tracks_true_position_closely_outside_blackout(self):
        """No blackout at all (start > end, so live_here is always true) --
        GPS-aided UKF should stay close to the true track for a simple
        constant-velocity-north drive."""
        n = 100
        dt_ms = 100.0
        t_ms = np.arange(n, dtype=np.float64) * dt_ms
        yaw_deg = np.zeros(n)
        v_ms = 10.0
        true_y = v_ms * (t_ms / 1000.0)
        true_x = np.zeros(n)
        gps_speed_ms = np.full(n, v_ms)
        gps_acc_m = np.full(n, 5.0)
        gps_valid = np.ones(n, dtype=bool)
        centers = np.array([0])
        pred_v_kmh = np.array([v_ms * 3.6])

        fx, fy = pe.run_ukf_pipeline(t_ms, yaw_deg, true_x, true_y, gps_speed_ms, gps_acc_m, gps_valid,
                                      centers, pred_v_kmh, blackout_start_idx=n, blackout_end_idx=n,
                                      start_x=0.0, start_y=0.0)
        assert fx[-1] == pytest.approx(true_x[-1], abs=5.0)
        assert fy[-1] == pytest.approx(true_y[-1], abs=5.0)

    def test_drifts_during_blackout_then_reacquires(self):
        """A real blackout window: GPS available before/after, only the
        model's (constant, correct) velocity available inside it. Fused
        position should still be in the right ballpark at blackout end
        (dead reckoning with a correct velocity shouldn't drift wildly over
        a short window), and should snap back close to true GPS once it
        resumes."""
        n = 300
        dt_ms = 100.0
        t_ms = np.arange(n, dtype=np.float64) * dt_ms
        yaw_deg = np.zeros(n)
        v_ms = 10.0
        true_y = v_ms * (t_ms / 1000.0)
        true_x = np.zeros(n)
        gps_speed_ms = np.full(n, v_ms)
        gps_acc_m = np.full(n, 5.0)
        gps_valid = np.ones(n, dtype=bool)
        centers = np.arange(0, n, 10)
        pred_v_kmh = np.full(len(centers), v_ms * 3.6)

        blackout_start, blackout_end = 100, 200
        fx, fy = pe.run_ukf_pipeline(t_ms, yaw_deg, true_x, true_y, gps_speed_ms, gps_acc_m, gps_valid,
                                      centers, pred_v_kmh, blackout_start, blackout_end, 0.0, 0.0)

        err_at_blackout_end = np.hypot(fx[blackout_end] - true_x[blackout_end], fy[blackout_end] - true_y[blackout_end])
        assert err_at_blackout_end < 20.0, f"drift during a correct-velocity blackout should stay small, got {err_at_blackout_end:.1f}m"

        err_well_after = np.hypot(fx[-1] - true_x[-1], fy[-1] - true_y[-1])
        assert err_well_after < 5.0, f"should reacquire close to true GPS after resuming, got {err_well_after:.1f}m"


class TestSnapTrackToRoute:
    def test_reduces_lateral_offset_from_a_straight_route(self):
        route_x = np.zeros(50)
        route_y = np.arange(50, dtype=np.float64)
        fx = np.full(50, 3.0)  # 3m lateral offset from the route the whole way
        fy = np.arange(50, dtype=np.float64)
        snapped_x, snapped_y = pe.snap_track_to_route(fx, fy, route_x, route_y)
        assert np.allclose(snapped_x, 0.0, atol=1e-6)
        assert np.allclose(snapped_y, fy, atol=1e-6)


class TestCliSmoke:
    def test_runs_end_to_end_and_writes_outputs(self, tmp_path):
        """Full CLI path against the real model on a synthetic but
        physically-consistent (constant-velocity-north) drive, long enough
        for the default 60s blackout to fit. Doesn't assert specific drift
        numbers (the model wasn't trained on this synthetic signal) -- just
        that the harness runs to completion and produces well-shaped
        output for all 3 ablations."""
        n = 2000  # 200s at 10Hz
        dt_ms = 100.0
        t = np.arange(n, dtype=np.float64) * dt_ms
        v_ms = 10.0
        lat = 10.0 + (v_ms * (t / 1000.0)) / 111320.0  # ~1 degree per 111.32km north
        lon = np.full(n, 77.0)

        canon = _s_dataframe(n, dt_ms=dt_ms, with_gps=True, yaw_deg=0.0)
        canon["gps_lat_deg"] = lat
        canon["gps_lon_deg"] = lon
        canon["gps_speed_kmh"] = v_ms * 3.6
        canon["accel_y"] = 0.3  # small nonzero signal so the model doesn't see pure silence

        from schema import STRUCTURE_1, S_CANONICAL_COLUMNS
        assert list(canon.columns) == S_CANONICAL_COLUMNS
        raw = canon.copy()
        raw.columns = STRUCTURE_1.raw_columns
        s_path = tmp_path / "S-synthetic.csv"
        raw.to_csv(s_path, index=False, encoding="utf-8")

        result = subprocess.run(
            [sys.executable, str(Path(__file__).resolve().parent / "pipeline_eval.py"),
             str(s_path), "--model", str(MODEL_PATH),
             "--blackout-start-sec", "60", "--blackout-duration-sec", "30"],
            capture_output=True, text=True, cwd=str(Path(__file__).resolve().parent),
        )
        assert result.returncode == 0, f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}"
        assert "A: inertial-only" in result.stdout
        assert "B: model + UKF" in result.stdout
        assert "C: B + route-polyline snap" in result.stdout

        out_csv = s_path.with_name(s_path.stem + ".pipeline_eval_results.csv")
        out_plot = s_path.with_name(s_path.stem + ".pipeline_eval_plot.png")
        assert out_csv.exists()
        assert out_plot.exists()

        df = pd.read_csv(out_csv)
        assert len(df) == 3
        assert set(["ablation", "drift_pct", "final_error_m", "along_track_error_m", "cross_track_error_m"]).issubset(df.columns)
        assert np.all(np.isfinite(df["drift_pct"]))


if __name__ == "__main__":
    raise SystemExit(pytest.main([__file__, "-v"]))


class TestGpsSpeedUnits:
    """The IO-VNBD column says km/h but holds m/s on real files; detection is by data, not header."""

    def _track(self, v_ms, n=3000):
        t_ms = np.arange(n, dtype=np.float64) * 100.0
        y = v_ms * t_ms / 1000.0
        return t_ms, np.zeros(n), y, np.ones(n, dtype=bool)

    def test_column_in_ms_is_kept(self):
        t_ms, x, y, valid = self._track(8.0)
        out, units = pe.gps_speed_column_to_ms(np.full(len(t_ms), 8.0), t_ms, x, y, valid)
        assert units.startswith("m/s")
        assert out[0] == pytest.approx(8.0)

    def test_column_in_kmh_is_converted(self):
        t_ms, x, y, valid = self._track(8.0)
        out, units = pe.gps_speed_column_to_ms(np.full(len(t_ms), 8.0 * 3.6), t_ms, x, y, valid)
        assert units.startswith("km/h")
        assert out[0] == pytest.approx(8.0)


class TestAppHeadingPipeline:
    """pipeline_eval's port of TrackingService's heading logic."""

    def _drive(self, n=600, heading_deg=90.0, v_ms=10.0):
        t_ms = np.arange(n, dtype=np.float64) * 100.0
        s = v_ms * t_ms / 1000.0
        x = s * np.sin(np.radians(heading_deg))
        y = s * np.cos(np.radians(heading_deg))
        # GPS fixes held for 10 rows (1 Hz), like the dataset
        fx, fy = x.copy(), y.copy()
        for i in range(n):
            fx[i], fy[i] = x[i - i % 10], y[i - i % 10]
        return t_ms, fx, fy, np.full(n, v_ms), np.full(n, heading_deg), np.ones(n, dtype=bool)

    def test_locks_onto_gps_course_while_moving_even_if_compass_is_wrong(self):
        t_ms, x, y, v, bearing, valid = self._drive()
        compass = np.full(len(t_ms), 250.0)  # badly disturbed in-car compass
        h = pe.app_heading_pipeline(t_ms, np.zeros(len(t_ms)), compass, x, y, v, bearing, valid, len(t_ms), len(t_ms))
        assert abs(pe._wrap180(h[-1] - 90.0)) < 1.0

    def test_blackout_carries_heading_by_gyro(self):
        t_ms, x, y, v, bearing, valid = self._drive()
        n = len(t_ms)
        rate = np.zeros(n)
        rate[300:400] = np.radians(-9.0)  # clockwise 9 deg/s for 10 s => +90 deg of heading
        h = pe.app_heading_pipeline(t_ms, rate, np.full(n, 250.0), x, y, v, bearing, valid, 250, n - 1)
        # 14 s of stale-but-"live" GNSS keeps pulling toward the last GPS
        # heading (the app's hysteresis), then pure gyro: after the turn the
        # heading must have moved clockwise from 90 by most of the 90 deg.
        assert pe._wrap180(h[-1] - 90.0) > 45.0

    def test_vertical_yaw_rate_matches_kotlin(self):
        gyro = np.array([[0.0, 0.3, 0.0], [0.05, -0.02, 0.3]])
        grav = np.array([[0.0, 9.81, 0.0], [0.0, 0.0, 9.81]])
        assert pe.vertical_yaw_rate(gyro, grav) == pytest.approx([0.3, 0.3])
