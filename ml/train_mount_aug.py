"""Retrain the speed model on IO-VNBD with random-mount augmentation.

Every IO-VNBD phone lay flat facing the same way, so the original model
learned that pose as "normal" and failed on phones tilted in car/bike
mounts. Here every training window is rotated by a random mount rotation
(any yaw, tilt 0-85 deg), applied consistently to accelerometer, gravity and
gyroscope, so speed must be read from the vibration pattern, not the pose.
The model is trained in the APP's raw frame (device x,y,z; IO-VNBD gyro
columns are device (x,z,y), converted here), so the app can feed it as is.

Variants:
  iovnbd_mountaug      IO-VNBD train split, mount augmentation
  iovnbd_mountaug_ft   the same, then fine-tuned on our own drives

Both are scored exactly like train_own_drives.py on the same held-out own
drives (speed error + 60 s GPS-off windows vs holding the last GPS speed).

    IOVNBD_ROOT=... python ml/train_mount_aug.py --variant iovnbd_mountaug_ft
"""
import argparse
import json
import time

import numpy as np
import pandas as pd
import tensorflow as tf

from splits import load_split
from train_speed_model import build_model, load_windows
import train_own_drives as own

WINDOW = own.WINDOW
MAX_TILT_RAD = np.radians(85.0)


def random_mount_rotations(n: int, rng) -> np.ndarray:
    """n random mount rotations: tilt about a random horizontal axis, then
    any yaw about vertical. (n,3,3)."""
    tilt = rng.uniform(0, MAX_TILT_RAD, n)
    axis_ang = rng.uniform(0, 2 * np.pi, n)
    yaw = rng.uniform(0, 2 * np.pi, n)
    ax = np.stack([np.cos(axis_ang), np.sin(axis_ang), np.zeros(n)], axis=1)
    k = np.zeros((n, 3, 3))
    k[:, 0, 2], k[:, 1, 2] = ax[:, 1], -ax[:, 0]
    k[:, 2, 0], k[:, 2, 1] = -ax[:, 1], ax[:, 0]
    s, c = np.sin(tilt)[:, None, None], np.cos(tilt)[:, None, None]
    r_tilt = np.eye(3)[None] + s * k + (1 - c) * (k @ k)
    cy, sy = np.cos(yaw), np.sin(yaw)
    r_yaw = np.zeros((n, 3, 3))
    r_yaw[:, 0, 0], r_yaw[:, 0, 1], r_yaw[:, 1, 0], r_yaw[:, 1, 1], r_yaw[:, 2, 2] = cy, -sy, sy, cy, 1
    return r_yaw @ r_tilt


def rotate_windows(xw: np.ndarray, rots: np.ndarray) -> np.ndarray:
    out = np.empty_like(xw)
    for j in (0, 3, 6):
        out[:, :, j:j + 3] = np.einsum("nij,ntj->nti", rots, xw[:, :, j:j + 3])
    return out


class MountAugSequence(tf.keras.utils.Sequence):
    """Fresh random mount rotation for every window, every epoch."""

    def __init__(self, x, y, batch=128, seed=0):
        super().__init__()
        self.x, self.y, self.batch = x, y, batch
        self.rng = np.random.default_rng(seed)
        self.order = self.rng.permutation(len(x))

    def __len__(self):
        return int(np.ceil(len(self.x) / self.batch))

    def __getitem__(self, i):
        idx = self.order[i * self.batch:(i + 1) * self.batch]
        xw = self.x[idx]
        return rotate_windows(xw, random_mount_rotations(len(idx), self.rng)).astype(np.float32), self.y[idx]

    def on_epoch_end(self):
        self.order = self.rng.permutation(len(self.x))


def iovnbd_windows(pairs, stride):
    x, y = load_windows(pairs, WINDOW, stride)
    x = x.copy()
    x[:, :, 6:9] = x[:, :, [6, 8, 7]]  # IO-VNBD gyro_1,2,3 = device x,z,y -> x,y,z
    ok = np.isfinite(x).all(axis=(1, 2)) & np.isfinite(y)
    return x[ok].astype(np.float32), y[ok].astype(np.float32)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", required=True, choices=["iovnbd_mountaug", "iovnbd_mountaug_ft"])
    ap.add_argument("--epochs", type=int, default=15)
    ap.add_argument("--stride", type=int, default=20)
    args = ap.parse_args()
    v = args.variant
    own.OUT.mkdir(exist_ok=True)
    tf.random.set_seed(0)
    rng = np.random.default_rng(0)

    t0 = time.time()
    split = load_split()
    xtr, ytr = iovnbd_windows(split["train"], args.stride)
    xva, yva = iovnbd_windows(split["val"], args.stride)
    print(f"[{v}] IO-VNBD windows: train {len(xtr)}, val {len(xva)} (loaded in {time.time() - t0:.0f}s)", flush=True)
    xva_aug = rotate_windows(xva, random_mount_rotations(len(xva), rng)).astype(np.float32)

    sample = rotate_windows(xtr[:: max(1, len(xtr) // 3000)], random_mount_rotations(len(xtr[:: max(1, len(xtr) // 3000)]), rng))
    flat = sample.reshape(-1, 9)
    model = build_model(flat.mean(0), flat.std(0) + 1e-6, WINDOW)
    t1 = time.time()
    model.fit(
        MountAugSequence(xtr, ytr), validation_data=(xva_aug, yva), epochs=args.epochs, verbose=2,
        callbacks=[tf.keras.callbacks.EarlyStopping(monitor="val_loss", patience=3, restore_best_weights=True)],
    )
    print(f"[{v}] IO-VNBD training {time.time() - t1:.0f}s", flush=True)

    # Our own drives, raw app frame (no levelling).
    paths = [p for p in sorted(own.DRIVE_DIR.glob("*.csv")) if "(" not in p.name and p.name not in own.SKIP]
    paths += [p for p in own.EXTRA_CSVS if p.exists()]
    drives = {}
    for p in paths:
        key = ("old_" + p.name) if p.parent != own.DRIVE_DIR else p.name
        d = own.load_drive(p, level=False)
        if d is not None:
            drives[key] = d
    test_keys = [k for k in drives if k in own.TEST_DRIVES]
    train_keys = [k for k in drives if k not in own.TEST_DRIVES]

    if v.endswith("_ft"):
        val_keys = train_keys[::6]
        fit_keys = [k for k in train_keys if k not in val_keys]

        def stack(keys):
            ws = [own.windows(drives[k][0], drives[k][1]) for k in keys]
            return np.concatenate([w[0] for w in ws]), np.concatenate([w[1] for w in ws])

        fx, fy = stack(fit_keys)
        vx, vy = stack(val_keys)
        model.compile(optimizer=tf.keras.optimizers.Adam(1e-4), loss="mse", metrics=["mae"])
        model.fit(fx, fy, validation_data=(vx, vy), epochs=40, batch_size=128, verbose=2,
                  callbacks=[tf.keras.callbacks.EarlyStopping(monitor="val_loss", patience=6, restore_best_weights=True)])
        print(f"[{v}] fine-tuned on {len(fit_keys)} own drives", flush=True)

    report = {"variant": v, "test_drives": {}}
    all_out = []
    for k in test_keys:
        x, y, s = drives[k]
        xw, yw = own.windows(x, y, stride=5)
        p = model.predict(xw, verbose=0, batch_size=1024).ravel()
        mov = yw > 10
        o = own.outage_scores(model, x, y, s)
        all_out += o
        report["test_drives"][k] = dict(
            mae=float(np.mean(np.abs(p[mov] - yw[mov]))), bias=float(np.mean(p[mov] - yw[mov])),
            corr=float(np.corrcoef(p[mov], yw[mov])[0, 1]) if mov.sum() > 10 else None, outage_windows=len(o),
        )
    if all_out:
        o = pd.DataFrame(all_out)
        report["outage_median_pct"] = {"hold": float(o.hold.median()), "model": float(o.model.median())}
        report["outage_model_better_share"] = float((o.model < o.hold).mean())
    (own.OUT / f"{v}.json").write_text(json.dumps(report, indent=1))
    model.save(own.OUT / f"{v}.keras")
    conv = tf.lite.TFLiteConverter.from_keras_model(model)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]
    (own.OUT / f"{v}.tflite").write_bytes(conv.convert())
    print(f"[{v}] RESULT " + json.dumps(report), flush=True)


if __name__ == "__main__":
    main()
