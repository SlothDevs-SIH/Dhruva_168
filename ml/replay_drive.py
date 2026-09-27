"""Replay a DHRUVA drive-recorder CSV through the speed model offline.

The app logs raw accel / gravity / gyro at 10 Hz (type=tick rows) and every
GPS fix (type=gps rows), so the model's raw prediction on a real drive can be
compared with the receiver's true speed — the app itself only logs the
speed after its own gating.

    python ml/replay_drive.py path/to/drive.csv [--model ml/speed_model.tflite]
"""
import argparse
from pathlib import Path

import numpy as np
import pandas as pd

from edge_engine import load_tflite_interpreter

FEATURES = ["ax", "ay", "az", "grx", "gry", "grz", "gx", "gy", "gz"]  # SpeedModel.kt order


def level_rotation(gravity: np.ndarray) -> np.ndarray:
    """Smallest rotation taking the gravity direction onto +z (Rodrigues).
    IO-VNBD phones lay flat (gravity == (0, 0, 9.8) in every recording), so
    the model has only seen that frame; a tilted phone must be levelled."""
    g = gravity / np.linalg.norm(gravity)
    z = np.array([0.0, 0.0, 1.0])
    v = np.cross(g, z)
    s, c = np.linalg.norm(v), float(np.dot(g, z))
    if s < 1e-9:
        return np.eye(3) if c > 0 else np.diag([1.0, -1.0, -1.0])
    k = np.array([[0, -v[2], v[1]], [v[2], 0, -v[0]], [-v[1], v[0], 0]])
    return np.eye(3) + k + k @ k * ((1 - c) / s ** 2)


def to_model_frame(x: np.ndarray) -> np.ndarray:
    """App channels (accel xyz, gravity xyz, gyro xyz) -> the training frame:
    levelled by each sample's gravity, gyro in IO-VNBD's (x, z, y) order."""
    out = np.empty_like(x)
    for i, row in enumerate(x):
        r = level_rotation(row[3:6].astype(float))
        a, g, w = r @ row[0:3], r @ row[3:6], r @ row[6:9]
        out[i] = np.concatenate([a, g, [w[0], w[2], w[1]]])
    return out


def replay(csv_path: Path, model_path: Path, level: bool = False) -> pd.DataFrame:
    df = pd.read_csv(csv_path)
    ticks = df[df.type == "tick"].dropna(subset=FEATURES).reset_index(drop=True)
    gps = df[df.type == "gps"]
    interp = load_tflite_interpreter(model_path)
    interp.allocate_tensors()
    inp, out = interp.get_input_details()[0], interp.get_output_details()[0]
    win = int(inp["shape"][1])
    x = ticks[FEATURES].to_numpy(np.float32)
    if level:
        x = to_model_frame(x).astype(np.float32)
    pred = np.full(len(ticks), np.nan)
    for i in range(win, len(ticks) + 1):
        interp.set_tensor(inp["index"], x[i - win:i][None])
        interp.invoke()
        pred[i - 1] = float(interp.get_tensor(out["index"])[0][0])
    ticks["model_kmh"] = pred
    # true speed: latest accurate receiver speed within 1.5 s
    g = gps[(gps.gps_acc <= 25) & gps.gps_speed.notna()][["t_ms", "gps_speed"]].sort_values("t_ms")
    g = g.assign(gps_kmh=g.gps_speed * 3.6)[["t_ms", "gps_kmh"]]
    ticks = pd.merge_asof(ticks.drop(columns=["gps_kmh"], errors="ignore").sort_values("t_ms"), g,
                          on="t_ms", direction="backward", tolerance=1500)
    return ticks


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("csv", type=Path)
    ap.add_argument("--model", type=Path, default=Path(__file__).parent / "speed_model.tflite")
    ap.add_argument("--level", action="store_true", help="level + reorder channels like the training data")
    args = ap.parse_args()
    t = replay(args.csv, args.model, args.level)
    t["s"] = (t.t_ms - t.t_ms.min()) / 1000
    both = t.dropna(subset=["model_kmh", "gps_kmh"])
    moving = both[both.gps_kmh > 10]
    print(f"{args.csv.name}: {len(both)} ticks with model + GPS truth, {len(moving)} moving")
    if len(moving):
        err = moving.model_kmh - moving.gps_kmh
        ratio = (moving.model_kmh / moving.gps_kmh).median()
        print(f"  moving: GPS median {moving.gps_kmh.median():.1f} km/h, model median {moving.model_kmh.median():.1f} km/h")
        print(f"  MAE {err.abs().mean():.1f} km/h, bias {err.mean():+.1f} km/h, median model/GPS ratio {ratio:.2f}")
        print(f"  correlation {np.corrcoef(moving.model_kmh, moving.gps_kmh)[0, 1]:.2f}")
    agg = t.groupby((t.s // 10) * 10).agg(gps_kmh=("gps_kmh", "mean"), model_kmh=("model_kmh", "mean"),
                                          app_kmh=("app_speed_kmh", "mean"), ukf_kmh=("ukf_v", lambda v: v.mean() * 3.6))
    print(agg.round(1).to_string())


if __name__ == "__main__":
    main()
