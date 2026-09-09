"""
Tests for data_loader.py — dataset discovery, session splitting, and
windowing. Everything here uses synthetic CSVs under tmp_path; no real
IO-VNBD dataset or IOVNBD_ROOT is touched.
"""

from pathlib import Path

import numpy as np
import pandas as pd
import pytest

import data_loader as dl
from schema import (
    STRUCTURE_1,
    V_RAW_COLUMNS,
    S_CANONICAL_COLUMNS,
    V_CANONICAL_COLUMNS,
    SPEED_MODEL_INPUT_COLUMNS,
    SPEED_MODEL_LABEL_COLUMN,
)

S_COLUMNS = STRUCTURE_1.raw_columns
TIME_COL = "TIME SINCE START (ms)"


def build_s_df(n, time_values=None):
    if time_values is None:
        time_values = list(np.arange(n) * 10.0)
    data = {c: np.zeros(n) for c in S_COLUMNS}
    data[TIME_COL] = time_values
    return pd.DataFrame(data, columns=S_COLUMNS)


def build_v_df(n):
    data = {c: np.zeros(n) for c in V_RAW_COLUMNS}
    return pd.DataFrame(data, columns=V_RAW_COLUMNS)


def write_pair(tmp_path, name, s_df, v_df):
    s_path = tmp_path / f"S-{name}.csv"
    v_path = tmp_path / f"V-{name}.csv"
    # Written as plain utf-8 (pandas default); load_pair reads back with
    # encoding="latin-1" per production code, which mangles the non-ASCII
    # "°"/"μ" chars in a couple of header names but never raises — and
    # normalize_s() overwrites df.columns positionally afterwards anyway,
    # so the mangling doesn't affect anything these tests assert on.
    s_df.to_csv(s_path, index=False)
    v_df.to_csv(v_path, index=False)
    return s_path, v_path


# --------------------------------------------------------------------------
# dataset_root
# --------------------------------------------------------------------------

def test_dataset_root_missing_env(monkeypatch):
    monkeypatch.delenv("IOVNBD_ROOT", raising=False)
    with pytest.raises(RuntimeError, match="Set IOVNBD_ROOT"):
        dl.dataset_root()


def test_dataset_root_nonexistent_path(monkeypatch, tmp_path):
    missing = tmp_path / "does_not_exist"
    monkeypatch.setenv("IOVNBD_ROOT", str(missing))
    with pytest.raises(RuntimeError, match="does not exist"):
        dl.dataset_root()


def test_dataset_root_valid(monkeypatch, tmp_path):
    monkeypatch.setenv("IOVNBD_ROOT", str(tmp_path))
    assert dl.dataset_root() == tmp_path


# --------------------------------------------------------------------------
# find_synchronised_pairs
# --------------------------------------------------------------------------

def test_find_synchronised_pairs_missing_subtree(tmp_path):
    with pytest.raises(RuntimeError, match="Expected"):
        dl.find_synchronised_pairs(root=tmp_path)


def test_find_synchronised_pairs_matches_case_insensitive_and_skips_unmatched(tmp_path):
    sync_root = tmp_path / dl.SYNCHRONISED_SUBTREE
    driver_dir = sync_root / "S (Driver A)" / "S1"
    driver_dir.mkdir(parents=True)
    (driver_dir / "S-Vta2.csv").write_text("dummy")
    (driver_dir / "V-vta2.csv").write_text("dummy")
    (driver_dir / "S-Orphan.csv").write_text("dummy")  # no matching V file -> skipped

    pairs = dl.find_synchronised_pairs(root=tmp_path)

    assert len(pairs) == 1
    pair = pairs[0]
    assert pair.s_path.name == "S-Vta2.csv"
    assert pair.v_path.name == "V-vta2.csv"
    assert pair.group == str(Path("S (Driver A)") / "S1")


def test_find_synchronised_pairs_uses_dataset_root_when_root_omitted(monkeypatch, tmp_path):
    monkeypatch.setenv("IOVNBD_ROOT", str(tmp_path))
    sync_root = tmp_path / dl.SYNCHRONISED_SUBTREE
    d = sync_root / "grp"
    d.mkdir(parents=True)
    (d / "S-a.csv").write_text("x")
    (d / "V-a.csv").write_text("x")

    pairs = dl.find_synchronised_pairs()  # root=None -> falls back to dataset_root()

    assert len(pairs) == 1
    assert pairs[0].group == "grp"


# --------------------------------------------------------------------------
# load_pair
# --------------------------------------------------------------------------

def test_load_pair_success(tmp_path):
    n = 10
    s_df = build_s_df(n)
    v_df = build_v_df(n)
    s_path, v_path = write_pair(tmp_path, "ok", s_df, v_df)
    pair = dl.FilePair(s_path=s_path, v_path=v_path, group="g")

    s_norm, v_norm = dl.load_pair(pair)

    assert list(s_norm.columns) == S_CANONICAL_COLUMNS
    assert list(v_norm.columns) == V_CANONICAL_COLUMNS
    assert len(s_norm) == n
    assert len(v_norm) == n
    assert s_norm.attrs["structure_id"] == 1  # STRUCTURE_1's ypr/yaw columns disambiguate to id 1


def test_load_pair_row_mismatch(tmp_path):
    s_df = build_s_df(10)
    v_df = build_v_df(8)
    s_path, v_path = write_pair(tmp_path, "mismatch", s_df, v_df)
    pair = dl.FilePair(s_path=s_path, v_path=v_path, group="g")

    with pytest.raises(ValueError, match="not actually row-synchronised"):
        dl.load_pair(pair)


def test_load_pair_unrecognized_structure(tmp_path):
    s_df = pd.DataFrame({f"col{i}": [1, 2, 3] for i in range(5)})  # 5 cols matches no known structure
    v_df = build_v_df(3)
    s_path, v_path = write_pair(tmp_path, "bad_layout", s_df, v_df)
    pair = dl.FilePair(s_path=s_path, v_path=v_path, group="g")

    with pytest.raises(ValueError, match="unrecognized column layout"):
        dl.load_pair(pair)


# --------------------------------------------------------------------------
# split_sessions
# --------------------------------------------------------------------------

def build_canonical_s_df(time_values):
    # split_sessions only ever touches the canonical "time_since_start_ms"
    # column, so a single-column frame is enough here (unlike build_s_df,
    # which builds a *raw*-column-named frame for the CSV/load_pair tests).
    return pd.DataFrame({"time_since_start_ms": time_values})


def test_split_sessions_no_break_returns_single_pair():
    s_df = build_canonical_s_df([0, 10, 20, 30, 40])
    v_df = pd.DataFrame({"v_velocity_kmh": np.zeros(5)})

    segs = dl.split_sessions(s_df, v_df)

    assert len(segs) == 1
    assert segs[0][0] is s_df
    assert segs[0][1] is v_df


def test_split_sessions_splits_on_backward_jump():
    # diff: [10, 10, -15, 10, 10, 10] -> single break at index 2
    times = [0, 10, 20, 5, 15, 25, 35]
    s_df = build_canonical_s_df(times)
    v_df = pd.DataFrame({"v_velocity_kmh": np.zeros(7)})

    segs = dl.split_sessions(s_df, v_df)

    assert len(segs) == 2
    assert len(segs[0][0]) == 3
    assert len(segs[1][0]) == 4
    # reset_index(drop=True) means every segment restarts at 0
    assert list(segs[0][0].index) == [0, 1, 2]
    assert list(segs[1][0].index) == [0, 1, 2, 3]


def test_split_sessions_drops_degenerate_single_row_segment():
    # diff: [10, -5] -> break at index 1 -> bounds [0, 2, 3]
    # segment (0,2) has 2 rows (kept), segment (2,3) has 1 row (dropped by end-start>1 guard)
    times = [0, 10, 5]
    s_df = build_canonical_s_df(times)
    v_df = pd.DataFrame({"v_velocity_kmh": np.zeros(3)})

    segs = dl.split_sessions(s_df, v_df)

    assert len(segs) == 1
    assert len(segs[0][0]) == 2


# --------------------------------------------------------------------------
# window_generator
# --------------------------------------------------------------------------

def test_window_generator_shapes_and_labels():
    n = 12
    input_cols = ["accel_x", "accel_y"]
    label_col = "v_velocity_kmh"
    s_df = pd.DataFrame({
        "accel_x": np.arange(n, dtype=float),
        "accel_y": np.arange(n, dtype=float) * 2,
    })
    v_df = pd.DataFrame({label_col: np.arange(n, dtype=float)})
    window_size = 5
    stride = 3

    windows = list(dl.window_generator(s_df, v_df, input_cols, label_col,
                                        window_size=window_size, stride=stride))

    # n - window_size + 1 = 8; range(0, 8, 3) -> starts 0, 3, 6
    expected_starts = [0, 3, 6]
    assert len(windows) == len(expected_starts)
    for (window, label), start in zip(windows, expected_starts):
        end = start + window_size
        assert window.shape == (window_size, 2)
        assert window[0, 0] == pytest.approx(start)
        expected_label = float(np.mean(np.arange(n, dtype=float)[start:end]))
        assert label == pytest.approx(expected_label)


def test_window_generator_empty_when_shorter_than_window():
    s_df = pd.DataFrame({"accel_x": np.zeros(3)})
    v_df = pd.DataFrame({"v_velocity_kmh": np.zeros(3)})

    windows = list(dl.window_generator(s_df, v_df, ["accel_x"], "v_velocity_kmh", window_size=10, stride=5))

    assert windows == []


# --------------------------------------------------------------------------
# streaming_dataset
# --------------------------------------------------------------------------

def test_streaming_dataset_skips_failed_pairs_and_yields_from_good_ones(tmp_path, capsys):
    n_good = 105
    s_good = build_s_df(n_good)
    v_good = build_v_df(n_good)
    s_good_path, v_good_path = write_pair(tmp_path, "good", s_good, v_good)

    s_bad = build_s_df(10)
    v_bad = build_v_df(8)  # mismatched row count -> load_pair raises ValueError
    s_bad_path, v_bad_path = write_pair(tmp_path, "bad", s_bad, v_bad)

    pairs = [
        dl.FilePair(s_path=s_bad_path, v_path=v_bad_path, group="bad"),
        dl.FilePair(s_path=s_good_path, v_path=v_good_path, group="good"),
    ]

    results = list(dl.streaming_dataset(
        pairs, SPEED_MODEL_INPUT_COLUMNS, SPEED_MODEL_LABEL_COLUMN,
        window_size=100, stride=50,
    ))

    assert len(results) == 1  # only the good pair: range(0, 105-100+1=6, 50) -> start=0 only
    window, label = results[0]
    assert window.shape == (100, len(SPEED_MODEL_INPUT_COLUMNS))

    captured = capsys.readouterr()
    assert "[skip]" in captured.out
