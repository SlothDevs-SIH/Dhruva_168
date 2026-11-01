"""Tests for schema.py's S/V structure detection and normalization."""

import math

import pandas as pd
import pytest

from schema import (
    S_CANONICAL_COLUMNS,
    V_CANONICAL_COLUMNS,
    STRUCTURE_1,
    STRUCTURE_3,
    STRUCTURE_4,
    STRUCTURE_5,
    STRUCTURE_6,
    detect_s_structure,
    normalize_s,
    normalize_v,
)


def _row_for(raw_columns):
    """One dummy numeric row matching the given raw column list."""
    return {c: i for i, c in enumerate(raw_columns)}


def _df_for(structure):
    return pd.DataFrame([_row_for(structure.raw_columns), _row_for(structure.raw_columns)])


# ---------------------------------------------------------------------------
# detect_s_structure
# ---------------------------------------------------------------------------

def test_detect_unambiguous_18_columns_is_structure_6():
    assert detect_s_structure(STRUCTURE_6.raw_columns) is STRUCTURE_6


def test_detect_unambiguous_25_columns_is_structure_5():
    assert detect_s_structure(STRUCTURE_5.raw_columns) is STRUCTURE_5


def test_detect_24_columns_with_gyroscope_yaw_is_structure_1():
    assert detect_s_structure(STRUCTURE_1.raw_columns) is STRUCTURE_1


def test_detect_24_columns_with_gyroscope_x_is_structure_3_or_4():
    result = detect_s_structure(STRUCTURE_3.raw_columns)
    assert result in (STRUCTURE_3, STRUCTURE_4)
    assert result.gyro_convention == "xyz"


def test_detect_unknown_column_count_returns_none():
    assert detect_s_structure(["a", "b", "c"]) is None


def test_detect_ambiguous_count_with_no_disambiguating_marker_falls_back_to_first_candidate():
    # 24 raw columns, but with none of the columns containing "GYROSCOPE Yaw"
    # or "GYROSCOPE X" -- the disambiguation loop's `for` completes without
    # returning, so detect_s_structure() falls through to `candidates[0]`.
    columns = [f"col_{i}" for i in range(24)]
    result = detect_s_structure(columns)
    assert result is not None
    assert result.n_columns == 24


# ---------------------------------------------------------------------------
# normalize_s
# ---------------------------------------------------------------------------

def test_normalize_s_structure_1_renames_to_canonical_columns():
    df = _df_for(STRUCTURE_1)
    out = normalize_s(df, STRUCTURE_1)
    assert list(out.columns) == S_CANONICAL_COLUMNS
    assert out.attrs["structure_id"] == 1
    assert out.attrs["gyro_convention"] == "ypr"
    assert out.attrs["orient_convention"] == "yaw"


def test_normalize_s_structure_5_drops_trailing_unnamed_column():
    df = _df_for(STRUCTURE_5)
    assert len(df.columns) == 25
    out = normalize_s(df, STRUCTURE_5)
    assert list(out.columns) == S_CANONICAL_COLUMNS
    assert len(out.columns) == 24
    assert out.attrs["structure_id"] == 5


def test_normalize_s_structure_5_drop_path_only_triggers_at_25_columns():
    # drop_trailing_unnamed is True but a 24-column frame shouldn't be sliced.
    df = _df_for(STRUCTURE_1)
    structure_5_like = STRUCTURE_5
    # Build a 24-col frame (not 25) but reuse structure_5's drop flag/id to
    # exercise the `len(df.columns) == 25` guard's False branch directly.
    out = normalize_s(df, structure_5_like)
    assert list(out.columns) == S_CANONICAL_COLUMNS
    assert out.attrs["structure_id"] == 5


def test_normalize_s_structure_6_pads_missing_sensors_with_nan():
    df = _df_for(STRUCTURE_6)
    out = normalize_s(df, STRUCTURE_6)
    assert list(out.columns) == S_CANONICAL_COLUMNS
    # First 18 canonical columns came from real data (int, not NaN).
    for col in S_CANONICAL_COLUMNS[:18]:
        assert not out[col].isna().any()
    # Remaining 6 (mag_x/y/z, orient_1/2/3) must be padded NaN.
    for col in S_CANONICAL_COLUMNS[18:]:
        assert out[col].isna().all()
    assert out.attrs["structure_id"] == 6
    assert out.attrs["gyro_convention"] == "ypr"
    assert out.attrs["orient_convention"] == "yaw"


def test_normalize_s_does_not_mutate_the_input_dataframe():
    df = _df_for(STRUCTURE_1)
    original_columns = list(df.columns)
    normalize_s(df, STRUCTURE_1)
    assert list(df.columns) == original_columns


# ---------------------------------------------------------------------------
# normalize_v
# ---------------------------------------------------------------------------

def test_normalize_v_renames_to_canonical_columns():
    df = pd.DataFrame([{c: i for i, c in enumerate(
        ["No. GPS satellites", "Time since start of day", "Latitude", "Longitude",
         "Velocity", "Heading", "Height", "Vertical velocity", "Sample period",
         "Steering angle", "Wheel speed FL", "Wheel speed FR", "Wheel speed RL", "Wheel speed RR",
         "Yaw rate", "Indicated vehicle speed", "Indicated longitudinal acceleration",
         "Indicated lateral acceleration", "Handbrake", "Gear requested", "Gear",
         "Engine speed", "Coolant temperature", "Clutch", "Brake pressure", "Brake position",
         "Battery voltage", "Air temperature", "Accelerator pedal position"])}])
    out = normalize_v(df)
    assert list(out.columns) == V_CANONICAL_COLUMNS


def test_normalize_v_does_not_mutate_input():
    df = pd.DataFrame([[0] * len(V_CANONICAL_COLUMNS)])
    original_columns = list(df.columns)
    normalize_v(df)
    assert list(df.columns) == original_columns
