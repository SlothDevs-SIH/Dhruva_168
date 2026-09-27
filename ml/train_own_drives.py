"""Retrain the speed model on DHRUVA's own drive-recorder CSVs.

The IO-VNBD model does not transfer to real phones (IO-VNBD phones all lie
flat; ours are tilted in car/bike mounts): on testers' drives its output
barely correlates with GPS speed. This trains on our own recordings, where
every tick has raw accel/gravity/gyro and every GPS fix gives the true speed.

Variants (run each in its own process):
  finetune_level   start from speed_model.keras, levelled inputs (x,z,y gyro, IO-VNBD frame)
  finetune_raw     start from speed_model.keras, raw inputs exactly as the app feeds today
  scratch_level    new model, levelled inputs
  scratch_level_aug  new model, levelled inputs + random rotation about vertical (any mount yaw)

Test drives (one per tester, never trained on) are scored on:
  - speed MAE / bias / correlation vs GPS
  - 60 s pretend-GPS-loss windows: distance error of the model's speed vs
    holding the last GPS speed (what the app does now). The model is worth
    switching on only if it beats hold.

    python ml/train_own_drives.py --variant scratch_level_aug
"""
import argparse
import json
import os
import time
from pathlib import Path

import numpy as np
import pandas as pd
import tensorflow as tf

from train_speed_model import build_model

# Own drive-recorder CSVs (the team Drive folder). Override for Colab:
# DHRUVA_DRIVE_DIR=/content/drive/MyDrive/SIH_168/DATA_CSV
DRIVE_DIR = Path(os.environ.get("DHRUVA_DRIVE_DIR", r"G:\My Drive\SIH_168\DATA_CSV"))
# A tester's earlier recordings that only exist as downloads.
_EXTRA_DIR = Path(os.environ.get("DHRUVA_EXTRA_DIR", str(Path.home() / "Downloads")))
EXTRA_CSVS = [_EXTRA_DIR / n for n in ("Shreyas_1.csv", "Shreyas_2.csv", "shreyas_3.csv")]
TEST_DRIVES = {"Ayush_5.csv", "Harsh_4.csv", "Shreyas_3.csv", "katraj.csv"}
SKIP = {"harsh_test.csv", "test_ayush.csv", "Harsh_2.csv"}  # parked / a few seconds long
WINDOW = 100
STRIDE = 5
FEATURES = ["ax", "ay", "az", "grx", "gry", "grz", "gx", "gy", "gz"]
OUT = Path(os.environ.get("DHRUVA_MODEL_OUT", str(Path(__file__).parent / "own_drive_models")))


def level_rotation(gravity: np.ndarray) -> np.ndarray:
    """Per-sample rotation taking gravity onto +z (Rodrigues), shape (n,3,3)."""
    g = gravity / np.linalg.norm(gravity, axis=1, keepdims=True)
    z = np.array([0.0, 0.0, 1.0])
    v = np.cross(g, z)
    s = np.linalg.norm(v, axis=1)
    c = g @ z
    k = np.zeros((len(g), 3, 3))
    k[:, 0, 1], k[:, 0, 2], k[:, 1, 0] = -v[:, 2], v[:, 1], v[:, 2]
    k[:, 1, 2], k[:, 2, 0], k[:, 2, 1] = -v[:, 0], -v[:, 1], v[:, 0]
    factor = np.where(s > 1e-9, (1 - c) / np.maximum(s, 1e-9) ** 2, 0.5)
    return np.eye(3)[None] + k + (k @ k) * factor[:, None, None]


def to_level_frame(x: np.ndarray) -> np.ndarray:
    """(n,9) app channels -> levelled accel, gravity, gyro in IO-VNBD (x,z,y) order."""
    r = level_rotation(x[:, 3:6])
    a = np.einsum("nij,nj->ni", r, x[:, 0:3])
    g = np.einsum("nij,nj->ni", r, x[:, 3:6])
    w = np.einsum("nij,nj->ni", r, x[:, 6:9])
    return np.concatenate([a, g, w[:, [0, 2, 1]]], axis=1)


def load_drive(path: Path, level: bool):
    df = pd.read_csv(path)
    t = df[df.type == "tick"].dropna(subset=FEATURES).sort_values("t_ms")
    g = df[(df.type == "gps") & (df.gps_acc <= 25) & df.gps_speed.notna()][["t_ms", "gps_speed"]].sort_values("t_ms")
    if len(t) < WINDOW * 3 or len(g) < 30:
        return None
    t = pd.merge_asof(t.drop(columns=["gps_speed"]), g, on="t_ms", direction="backward", tolerance=1500)
    x = t[FEATURES].to_numpy(np.float64)
    if level:
        x = to_level_frame(x)
    y = (t.gps_speed * 3.6).to_numpy()
    s = ((t.t_ms - t.t_ms.iloc[0]) / 1000).to_numpy()
    return x.astype(np.float32), y, s


def windows(x, y, stride=STRIDE):
    idx = [i for i in range(WINDOW, len(x) + 1, stride) if np.isfinite(y[i - 1])]
    if not idx:
        return np.zeros((0, WINDOW, 9), np.float32), np.zeros(0, np.float32)
    return np.stack([x[i - WINDOW:i] for i in idx]), y[np.array(idx) - 1].astype(np.float32)


def yaw_augment(xw: np.ndarray, rng) -> np.ndarray:
    """Random rotation about vertical per window (levelled frame): the
    forward direction of a mounted phone is unknown, so make it irrelevant.
    Gyro columns are in (x,z,y) order: z (vertical) is column 7."""
    th = rng.uniform(0, 2 * np.pi, len(xw))
    c, s = np.cos(th)[:, None], np.sin(th)[:, None]
    out = xw.copy()
    for (ix, iy) in ((0, 1), (3, 4), (6, 8)):
        out[:, :, ix] = c * xw[:, :, ix] - s * xw[:, :, iy]
        out[:, :, iy] = s * xw[:, :, ix] + c * xw[:, :, iy]
    return out


def outage_scores(model, x, y, s, window_s=60.0, step_s=20.0):
    """Distance error % over 60 s windows: model speed (bias-corrected on the
    minute before, like the app's UKF bias state) vs holding the last speed."""
    pred = model.predict(windows(x, np.ones(len(x)), stride=1)[0], verbose=0, batch_size=1024).ravel()
    full = np.full(len(x), np.nan)
    full[WINDOW - 1:] = pred
    res = []
    start = 60.0
    while start + window_s <= s[-1]:
        pre = (s >= start - 60) & (s < start)
        win = (s >= start) & (s < start + window_s)
        yt = pd.Series(y[win]).interpolate(limit_direction="both").to_numpy()
        if np.isnan(y[win]).mean() > 0.2 or np.nanmean(yt) < 5 or not np.isfinite(y[pre]).any():
            start += step_s
            continue
        dt = np.diff(np.r_[s[win][0], s[win]])
        true_m = np.sum(yt / 3.6 * dt)
        v0 = y[pre][np.isfinite(y[pre])][-1]
        bias = np.nanmean(full[pre] - y[pre])
        vm = np.clip(full[win] - (bias if np.isfinite(bias) else 0), 0, None)
        res.append(dict(hold=abs(v0 / 3.6 * dt.sum() - true_m) / true_m * 100,
                        model=abs(np.nansum(vm / 3.6 * dt) - true_m) / true_m * 100))
        start += step_s
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", required=True,
                    choices=["finetune_level", "finetune_raw", "scratch_level", "scratch_level_aug"])
    ap.add_argument("--epochs", type=int, default=40)
    args = ap.parse_args()
    v = args.variant
    level = "level" in v
    OUT.mkdir(exist_ok=True)
    rng = np.random.default_rng(0)
    tf.random.set_seed(0)

    paths = [p for p in sorted(DRIVE_DIR.glob("*.csv")) if "(" not in p.name and p.name not in SKIP]
    paths += [p for p in EXTRA_CSVS if p.exists()]
    drives = {}
    for p in paths:
        key = ("old_" + p.name) if p.parent != DRIVE_DIR else p.name
        d = load_drive(p, level)
        if d is not None:
            drives[key] = d
    test_keys = [k for k in drives if k in TEST_DRIVES]
    train_keys = [k for k in drives if k not in TEST_DRIVES]
    val_keys = train_keys[::6]  # every 6th training drive for early stopping
    fit_keys = [k for k in train_keys if k not in val_keys]
    print(f"[{v}] drives: fit {len(fit_keys)}, val {len(val_keys)}, test {len(test_keys)} {test_keys}", flush=True)

    def stack(keys):
        ws = [windows(drives[k][0], drives[k][1]) for k in keys]
        return np.concatenate([w[0] for w in ws]), np.concatenate([w[1] for w in ws])

    xtr, ytr = stack(fit_keys)
    xva, yva = stack(val_keys)
    if v.endswith("_aug"):
        xtr = np.concatenate([xtr, yaw_augment(xtr, rng), yaw_augment(xtr, rng)])
        ytr = np.concatenate([ytr, ytr, ytr])
    print(f"[{v}] windows: train {len(xtr)}, val {len(xva)}", flush=True)

    if v.startswith("finetune"):
        model = tf.keras.models.load_model(Path(__file__).parent / "speed_model.keras")
        model.compile(optimizer=tf.keras.optimizers.Adam(1e-4), loss="mse", metrics=["mae"])
    else:
        flat = xtr.reshape(-1, 9)
        model = build_model(flat.mean(0), flat.std(0) + 1e-6, WINDOW)
    t0 = time.time()
    model.fit(
        xtr, ytr, validation_data=(xva, yva), epochs=args.epochs, batch_size=128, verbose=2,
        callbacks=[tf.keras.callbacks.EarlyStopping(monitor="val_loss", patience=6, restore_best_weights=True)],
    )
    print(f"[{v}] trained in {time.time() - t0:.0f}s", flush=True)

    report = {"variant": v, "test_drives": {}}
    all_out = []
    for k in test_keys:
        x, y, s = drives[k]
        xw, yw = windows(x, y, stride=5)
        p = model.predict(xw, verbose=0, batch_size=1024).ravel()
        mov = yw > 10
        o = outage_scores(model, x, y, s)
        all_out += o
        report["test_drives"][k] = dict(
            mae=float(np.mean(np.abs(p[mov] - yw[mov]))), bias=float(np.mean(p[mov] - yw[mov])),
            corr=float(np.corrcoef(p[mov], yw[mov])[0, 1]) if mov.sum() > 10 else None,
            outage_windows=len(o),
        )
    if all_out:
        o = pd.DataFrame(all_out)
        report["outage_median_pct"] = {"hold": float(o.hold.median()), "model": float(o.model.median())}
        report["outage_model_better_share"] = float((o.model < o.hold).mean())
    (OUT / f"{v}.json").write_text(json.dumps(report, indent=1))
    model.save(OUT / f"{v}.keras")
    conv = tf.lite.TFLiteConverter.from_keras_model(model)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]
    (OUT / f"{v}.tflite").write_bytes(conv.convert())
    print(f"[{v}] RESULT " + json.dumps(report), flush=True)


if __name__ == "__main__":
    main()
