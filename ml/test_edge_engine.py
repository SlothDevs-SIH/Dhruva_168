"""
Tests for edge_engine.py — the standalone CNN-LSTM speed-model inference +
naive dead-reckoning CLI. Uses the real speed_model.tflite via tensorflow's
Interpreter (no mocking) since both are already project dependencies and
the model file ships in the repo — this exercises the real model end to
end, the same way the app itself does.
"""
import matplotlib
matplotlib.use("Agg")

import sys
from pathlib import Path

import numpy as np
import pandas as pd
import pytest

import edge_engine
from schema import STRUCTURE_1, S_CANONICAL_COLUMNS, SPEED_MODEL_INPUT_COLUMNS

MODEL_PATH = Path(__file__).resolve().parent / "speed_model.tflite"


def _s_dataframe(n, dt_ms=100.0, with_gps=True, session_reset_at=None, yaw_deg=0.0):
    """Build a canonical-column S dataframe (post-normalize_s shape)."""
    t = np.arange(n, dtype=np.float64) * dt_ms
    if session_reset_at is not None:
        t[session_reset_at:] = np.arange(n - session_reset_at, dtype=np.float64) * dt_ms

    if with_gps:
        lat = 10.0 + np.arange(n) * 1e-5
        lon = 20.0 + np.arange(n) * 1e-5
    else:
        lat = np.zeros(n)
        lon = np.zeros(n)

    df = pd.DataFrame({
        "gps_lat_deg": lat,
        "gps_lon_deg": lon,
        "gps_alt_m": np.zeros(n),
        "gps_speed_kmh": np.zeros(n),
        "gps_accuracy_m": np.full(n, 5.0),
        "gps_orientation_deg": np.zeros(n),
        "gps_satellites": np.full(n, 8),
        "time_since_start_ms": t,
        "timestamp_raw": ["2026-01-01 00:00:00_000"] * n,
        "accel_x": np.zeros(n),
        "accel_y": np.zeros(n),
        "accel_z": np.full(n, 9.8),
        "gravity_x": np.zeros(n),
        "gravity_y": np.zeros(n),
        "gravity_z": np.full(n, 9.8),
        "gyro_1": np.zeros(n),
        "gyro_2": np.zeros(n),
        "gyro_3": np.zeros(n),
        "mag_x": np.zeros(n),
        "mag_y": np.zeros(n),
        "mag_z": np.zeros(n),
        "orient_1": np.full(n, yaw_deg),
        "orient_2": np.zeros(n),
        "orient_3": np.zeros(n),
    })
    assert list(df.columns) == S_CANONICAL_COLUMNS
    return df


def _write_s_csv(tmp_path, n, name="S-test.csv", **kwargs):
    """Write a raw STRUCTURE_1-layout CSV (pre-normalize_s), matching what
    edge_engine.main() actually reads off disk."""
    canon = _s_dataframe(n, **kwargs)
    raw = canon.copy()
    raw.columns = STRUCTURE_1.raw_columns
    path = tmp_path / name
    # Written as utf-8 (not latin-1): a couple of the raw STRUCTURE_1 header
    # strings contain a Greek mu (U+03BC, "MAGNETIC FIELD X (μT)") which
    # latin-1 cannot encode. main() reads with encoding="latin-1", which
    # never raises on decode (it just maps bytes 1:1 to code points), so the
    # header text comes back slightly mangled for that one column -- fine,
    # since detect_s_structure() only keys off column count plus the
    # "GYROSCOPE Yaw"/"GYROSCOPE X" substrings, neither of which touches the
    # magnetometer header.
    raw.to_csv(path, index=False, encoding="utf-8")
    return path


class TestLoadTfliteInterpreter:
    def test_loads_real_model_and_allocates(self):
        interpreter = edge_engine.load_tflite_interpreter(MODEL_PATH)
        interpreter.allocate_tensors()
        input_details = interpreter.get_input_details()
        output_details = interpreter.get_output_details()
        assert input_details[0]["shape"].tolist() == [1, edge_engine.WINDOW_SIZE, len(SPEED_MODEL_INPUT_COLUMNS)]
        assert len(output_details) == 1


class TestInferVelocityWindows:
    def test_shapes_and_finite(self):
        s_df = _s_dataframe(150)
        interpreter = edge_engine.load_tflite_interpreter(MODEL_PATH)
        centers, preds = edge_engine.infer_velocity_windows(interpreter, s_df)
        expected_starts = list(range(0, 150 - edge_engine.WINDOW_SIZE + 1, edge_engine.STRIDE))
        assert len(centers) == len(expected_starts)
        assert len(preds) == len(expected_starts)
        assert np.all(np.isfinite(preds))
        assert centers.tolist() == [s + edge_engine.WINDOW_SIZE // 2 for s in expected_starts]

    def test_exactly_one_window(self):
        s_df = _s_dataframe(edge_engine.WINDOW_SIZE)
        interpreter = edge_engine.load_tflite_interpreter(MODEL_PATH)
        centers, preds = edge_engine.infer_velocity_windows(interpreter, s_df)
        assert len(centers) == 1
        assert centers[0] == edge_engine.WINDOW_SIZE // 2
        assert np.isfinite(preds[0])


class TestLatLonToLocalXY:
    def test_origin_maps_to_zero(self):
        lat = np.array([10.0, 10.001, 10.002])
        lon = np.array([20.0, 20.001, 20.002])
        x, y = edge_engine.latlon_to_local_xy(lat, lon)
        assert x[0] == pytest.approx(0.0)
        assert y[0] == pytest.approx(0.0)

    def test_known_offset_matches_formula(self):
        lat = np.array([0.0, 0.0])
        lon = np.array([0.0, 1.0])
        x, y = edge_engine.latlon_to_local_xy(lat, lon)
        expected_x = edge_engine.EARTH_RADIUS_M * np.radians(1.0) * np.cos(0.0)
        assert x[1] == pytest.approx(expected_x)
        assert y[1] == pytest.approx(0.0)


class TestDeadReckonFromModelVelocity:
    def test_hand_computed_three_points(self):
        s_df = pd.DataFrame({
            "time_since_start_ms": [0.0, 1000.0, 2000.0],
            "orient_1": [0.0, 0.0, 0.0],
        })
        center_idx = np.array([0, 1, 2])
        velocity_kmh = np.array([0.0, 36.0, 36.0])  # 36 km/h == 10 m/s
        x, y = edge_engine.dead_reckon_from_model_velocity(s_df, center_idx, velocity_kmh)
        assert x == pytest.approx([0.0, 10.0, 20.0])
        assert y == pytest.approx([0.0, 0.0, 0.0])

    def test_single_element_uses_zero_dt_branch(self):
        s_df = pd.DataFrame({
            "time_since_start_ms": [500.0],
            "orient_1": [90.0],
        })
        center_idx = np.array([0])
        velocity_kmh = np.array([36.0])
        x, y = edge_engine.dead_reckon_from_model_velocity(s_df, center_idx, velocity_kmh)
        assert x == pytest.approx([0.0])
        assert y == pytest.approx([0.0])


class TestMain:
    def test_model_not_found_exits(self, tmp_path, monkeypatch, capsys):
        csv_path = _write_s_csv(tmp_path, 150)
        missing_model = tmp_path / "nope.tflite"
        monkeypatch.setattr(sys, "argv", ["edge_engine.py", str(csv_path), "--model", str(missing_model)])
        with pytest.raises(SystemExit) as exc:
            edge_engine.main()
        assert exc.value.code == 1
        captured = capsys.readouterr()
        assert "Model file not found" in captured.err

    def test_unrecognized_column_layout_raises(self, tmp_path, monkeypatch):
        bad_csv = tmp_path / "S-bad.csv"
        pd.DataFrame({"a": [1, 2], "b": [3, 4]}).to_csv(bad_csv, index=False)
        monkeypatch.setattr(sys, "argv", ["edge_engine.py", str(bad_csv), "--model", str(MODEL_PATH)])
        with pytest.raises(ValueError, match="Unrecognized column layout"):
            edge_engine.main()

    def test_too_short_after_trimming_exits(self, tmp_path, monkeypatch, capsys):
        csv_path = _write_s_csv(tmp_path, edge_engine.WINDOW_SIZE - 1)
        monkeypatch.setattr(sys, "argv", ["edge_engine.py", str(csv_path), "--model", str(MODEL_PATH)])
        with pytest.raises(SystemExit) as exc:
            edge_engine.main()
        assert exc.value.code == 1
        captured = capsys.readouterr()
        assert "File too short" in captured.err

    def test_session_reset_and_gps_true_full_run(self, tmp_path, monkeypatch, capsys):
        csv_path = _write_s_csv(tmp_path, 200, session_reset_at=150, with_gps=True)
        monkeypatch.setattr(sys, "argv", ["edge_engine.py", str(csv_path), "--model", str(MODEL_PATH)])
        edge_engine.main()
        captured = capsys.readouterr()
        assert "session reset" in captured.out.lower()
        assert "150 of 200 rows" in captured.out
        assert "Drift" in captured.out
        out_png = csv_path.with_name(csv_path.stem + ".edge_engine_plot.png")
        assert out_png.exists()

    def test_no_gps_full_run_skips_drift(self, tmp_path, monkeypatch, capsys):
        csv_path = _write_s_csv(tmp_path, 150, with_gps=False)
        monkeypatch.setattr(sys, "argv", ["edge_engine.py", str(csv_path), "--model", str(MODEL_PATH)])
        edge_engine.main()
        captured = capsys.readouterr()
        assert "Drift" not in captured.out
        assert "velocity predictions produced" in captured.out
        out_png = csv_path.with_name(csv_path.stem + ".edge_engine_plot.png")
        assert out_png.exists()

    def test_max_seconds_trims_rows(self, tmp_path, monkeypatch, capsys):
        # dt=100ms/row -> 300 rows spans 30s; --max-seconds 15 should cut to 151 rows
        # (first row whose time exceeds the 15s cutoff is row 151 at t=15100ms).
        csv_path = _write_s_csv(tmp_path, 300, with_gps=True)
        monkeypatch.setattr(sys, "argv", [
            "edge_engine.py", str(csv_path), "--model", str(MODEL_PATH), "--max-seconds", "15",
        ])
        edge_engine.main()
        captured = capsys.readouterr()
        assert "Rows used: 151" in captured.out
        out_png = csv_path.with_name(csv_path.stem + ".edge_engine_plot.png")
        assert out_png.exists()
