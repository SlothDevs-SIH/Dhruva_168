"""
Multi-recording GNSS-blackout drift benchmark — the number that decides
whether a fusion or model change actually helps.

pipeline_eval.py scores one 60 s blackout in one file, which is far too
noisy to choose between models or heading variants. This runs the same
pipeline (app heading port + the UKF from ukf.py + the TFLite speed model)
over every recording in a split (default: the held-out test set from
splits.json), with a simulated blackout every --every-s seconds, and reports
the distribution of drift% (distance error at the end of the blackout /
distance actually driven during it).

Speed-model predictions are computed with batched TFLite inference and
cached per (recording, model) under .pred_cache/, so re-running with a
different heading/fusion setting is fast.

    python drift_benchmark.py --model speed_model.tflite
    python drift_benchmark.py --model speed_model.tflite --compass-pull 0
"""
from __future__ import annotations
import argparse
import hashlib
from pathlib import Path

import numpy as np
import pandas as pd

import pipeline_eval as pe
from data_loader import load_pair, split_sessions
from edge_engine import load_tflite_interpreter
from schema import SPEED_MODEL_INPUT_COLUMNS
from splits import load_split

CACHE_DIR = Path(__file__).with_name(".pred_cache")


def batched_predict(model_path: Path, x: np.ndarray, batch: int = 512) -> tuple[np.ndarray, np.ndarray]:
    """Same result as edge_engine.infer_velocity_windows(stride=1), batched."""
    interp = load_tflite_interpreter(model_path)
    inp = interp.get_input_details()[0]
    w = int(inp["shape"][1])
    n_win = len(x) - w + 1
    if n_win <= 0:
        return np.array([], dtype=int), np.array([], dtype=np.float32)
    interp.resize_tensor_input(inp["index"], [batch, w, x.shape[1]])
    interp.allocate_tensors()
    inp = interp.get_input_details()[0]
    out = interp.get_output_details()[0]
    idx = np.arange(w)[None, :]
    preds = np.empty(n_win, dtype=np.float32)
    for s in range(0, n_win, batch):
        starts = np.arange(s, min(s + batch, n_win))
        win = x[starts[:, None] + idx]
        if len(starts) < batch:
            win = np.concatenate([win, np.zeros((batch - len(starts), w, x.shape[1]), np.float32)])
        interp.set_tensor(inp["index"], win.astype(np.float32))
        interp.invoke()
        preds[s:s + len(starts)] = interp.get_tensor(out["index"])[: len(starts), 0]
    return np.arange(n_win) + w // 2, preds


def cached_predict(model_path: Path, key: str, x: np.ndarray):
    CACHE_DIR.mkdir(exist_ok=True)
    mh = hashlib.md5(model_path.read_bytes()).hexdigest()[:10]
    f = CACHE_DIR / f"{hashlib.md5(key.encode()).hexdigest()[:12]}_{mh}.npz"
    if f.exists():
        d = np.load(f)
        return d["centers"], d["pred"]
    c, p = batched_predict(model_path, x)
    np.savez(f, centers=c, pred=p)
    return c, p


def score_session(name: str, s: pd.DataFrame, v: pd.DataFrame, model_path: Path, args) -> tuple[list[dict], dict]:
    n = len(s)
    t_ms = s["time_since_start_ms"].to_numpy(dtype=float)
    lat, lon = s["gps_lat_deg"].to_numpy(), s["gps_lon_deg"].to_numpy()
    valid = np.isfinite(lat) & np.isfinite(lon) & (lat != 0) & (lon != 0)
    if valid.sum() < 100:
        return [], {}
    o = int(np.argmax(valid))
    tx, ty = pe.latlon_to_local_xy(lat, lon, lat[o], lon[o])
    speed_ms, _ = pe.gps_speed_column_to_ms(s["gps_speed_kmh"].to_numpy(dtype=float), t_ms, tx, ty, valid)
    acc = s["gps_accuracy_m"].to_numpy(dtype=float)
    bearing = s["gps_orientation_deg"].to_numpy(dtype=float)
    compass = s["orient_1"].to_numpy(dtype=float)
    yaw_rate = pe.vertical_yaw_rate(pe.dataset_gyro_xyz(s), s[["gravity_x", "gravity_y", "gravity_z"]].to_numpy(float))

    centers, pred = cached_predict(model_path, name, s[SPEED_MODEL_INPUT_COLUMNS].to_numpy(dtype=np.float32))
    if len(centers) == 0:
        return [], {}

    # speed-model accuracy against the vehicle's own speed (V file), km/h
    v_true = v["v_velocity_kmh"].to_numpy(dtype=float)[centers]
    ok = np.isfinite(v_true)
    speed_stats = {"recording": name, "speed_mae_kmh": float(np.mean(np.abs(pred[ok] - v_true[ok]))),
                   "speed_bias_kmh": float(np.mean(pred[ok] - v_true[ok])), "mean_speed_kmh": float(np.mean(v_true[ok]))}

    rows = []
    dt_rows = max(1.0, float(np.median(np.diff(t_ms))) if n > 1 else 100.0)
    warm = int(args.warmup_s * 1000 / dt_rows)
    blk = int(args.blackout_s * 1000 / dt_rows)
    step = int(args.every_s * 1000 / dt_rows)
    for bs in range(warm, n - blk - 1, step):
        be = bs + blk
        lo = bs - warm
        sl = slice(lo, be + 1)
        b0, b1 = bs - lo, be - lo
        path = float(np.sum(np.hypot(np.diff(tx[bs:be + 1]), np.diff(ty[bs:be + 1]))))
        if path < pe.MIN_SCORED_PATH_M or not (valid[bs] and valid[be]):
            continue
        in_c = (centers >= lo) & (centers <= be)
        c_loc, p_loc = centers[in_c] - lo, pred[in_c]
        if args.heading == "app":
            h = pe.app_heading_pipeline(t_ms[sl], yaw_rate[sl], compass[sl], tx[sl], ty[sl], speed_ms[sl],
                                        bearing[sl], valid[sl], b0, b1, compass_pull=args.compass_pull,
                                        gps_acc_m=acc[sl])
        else:
            h = compass[sl]
        ax, ay = pe.run_inertial_only(t_ms[sl], h, c_loc, p_loc, b0, b1, tx[bs], ty[bs])
        bx, by = pe.run_ukf_pipeline(t_ms[sl], h, tx[sl], ty[sl], speed_ms[sl], acc[sl], valid[sl],
                                     c_loc, p_loc, b0, b1, tx[bs], ty[bs])
        err_a = float(np.hypot(ax[-1] - tx[be], ay[-1] - ty[be]))
        err_b = float(np.hypot(bx[-1] - tx[be], by[-1] - ty[be]))
        rows.append({"recording": name, "start_s": (t_ms[bs] - t_ms[0]) / 1000.0, "path_m": path,
                     "A_drift_pct": 100 * err_a / path, "B_drift_pct": 100 * err_b / path})
    return rows, speed_stats


def score_pair(job) -> tuple[str, list[dict], list[dict]]:
    """One recording (all its sessions). Top-level so multiprocessing can pickle it."""
    pair, model_path, args = job
    try:
        s_df, v_df = load_pair(pair)
    except ValueError as e:  # same rule as data_loader.streaming_dataset: skip unaligned pairs
        return f"[skip] {pair.group}: {str(e)[:90]}", [], []
    rows, speed = [], []
    for k, (s, v) in enumerate(split_sessions(s_df, v_df)):
        r, st = score_session(f"{pair.group}#{k}", s.reset_index(drop=True), v.reset_index(drop=True), model_path, args)
        rows += r
        if st:
            speed.append(st)
    return f"  {pair.group:<50} {len(rows)} windows", rows, speed


def summarize(df: pd.DataFrame, col: str) -> str:
    x = df[col].to_numpy()
    return (f"median {np.median(x):6.1f}%  p25 {np.percentile(x, 25):6.1f}%  p75 {np.percentile(x, 75):6.1f}%  "
            f"p90 {np.percentile(x, 90):6.1f}%  under 10%: {100 * np.mean(x < 10):5.1f}% of {len(x)} windows")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--model", default="speed_model.tflite")
    ap.add_argument("--split", default="test", choices=["train", "val", "test"])
    ap.add_argument("--heading", default="app", choices=["app", "phone-yaw"])
    ap.add_argument("--compass-pull", type=float, default=pe.APP_COMPASS_PULL)
    ap.add_argument("--blackout-s", type=float, default=60.0)
    ap.add_argument("--every-s", type=float, default=120.0)
    ap.add_argument("--warmup-s", type=float, default=180.0,
                    help="GPS-live history fed to heading/UKF before each blackout")
    ap.add_argument("--jobs", type=int, default=12, help="recordings scored in parallel")
    ap.add_argument("--out", default=None, help="per-window CSV path")
    args = ap.parse_args()
    model_path = Path(args.model)

    pairs = load_split()[args.split]
    all_rows, speed = [], []
    from multiprocessing import Pool
    with Pool(processes=min(args.jobs, len(pairs))) as pool:
        for msg, rows, st in pool.imap_unordered(score_pair, [(p, model_path, args) for p in pairs]):
            print(msg, flush=True)
            all_rows += rows
            speed += st

    df = pd.DataFrame(all_rows)
    sp = pd.DataFrame(speed)
    print(f"\nModel {model_path.name} | split={args.split} | heading={args.heading} compass_pull={args.compass_pull} "
          f"| {args.blackout_s:.0f}s blackouts every {args.every_s:.0f}s")
    if len(sp):
        print(f"Speed model vs vehicle speed: MAE {sp.speed_mae_kmh.mean():.2f} km/h, "
              f"bias {sp.speed_bias_kmh.mean():+.2f} km/h (mean over {len(sp)} sessions)")
    if len(df):
        print(f"A open-loop : {summarize(df, 'A_drift_pct')}")
        print(f"B UKF       : {summarize(df, 'B_drift_pct')}")
        df["driver"] = df.recording.map(lambda r: Path(r.split('#')[0]).parts[1])
        for g, gdf in df.groupby("driver"):
            print(f"   {g:<16} B median {gdf.B_drift_pct.median():6.1f}%  ({len(gdf)} windows)")
    if args.out:
        df.to_csv(args.out, index=False)
        print(f"saved {args.out}")


if __name__ == "__main__":
    main()
