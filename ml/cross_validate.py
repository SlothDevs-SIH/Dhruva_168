"""Cross-validate the speed-model variants on the team's own drives.

The first comparison scored only 8 GPS-off windows from 4 test drives. This
scores many more:

  iovnbd_mountaug     trained on IO-VNBD only (never sees our drives), so it
                      is scored on EVERY own drive; repeated for several
                      seeds to show the result is not a lucky initialisation
  iovnbd_mountaug_ft  k-fold: fine-tuned on the other folds' drives,
                      scored on the held-out fold
  finetune_level      k-fold, same way (current model, levelled inputs)

Every 60 s window where GPS was good is treated as a pretend GPS loss:
distance error of the model's speed (offset corrected on the minute before,
as the app's filter does) vs holding the last GPS speed.

    IOVNBD_ROOT=... python ml/cross_validate.py --folds 5 --seeds 3
Writes cv_windows.csv (every window) and cv_summary.json to DHRUVA_MODEL_OUT.
"""
import argparse
import json
import re
import time
from pathlib import Path

import numpy as np
import pandas as pd
import tensorflow as tf

import train_own_drives as own
from splits import load_split
from train_mount_aug import MountAugSequence, iovnbd_windows, random_mount_rotations, rotate_windows
from train_speed_model import build_model

BASE_MODEL = Path(__file__).parent / "speed_model.keras"


def is_duplicate_copy(p: Path) -> bool:
    """"name (1).csv" is an upload retry only if "name.csv" has the same size;
    otherwise it is a different drive whose name clashed by letter case."""
    m = re.match(r"^(.*) \(\d+\)$", p.stem)
    if not m:
        return False
    orig = p.with_name(m.group(1) + p.suffix)
    return orig.exists() and orig.stat().st_size == p.stat().st_size


def load_own(level: bool) -> dict:
    paths = [p for p in sorted(own.DRIVE_DIR.glob("*.csv")) if not is_duplicate_copy(p) and p.name not in own.SKIP]
    paths += [p for p in own.EXTRA_CSVS if p.exists()]
    drives = {}
    for p in paths:
        key = ("old_" + p.name) if p.parent != own.DRIVE_DIR else p.name
        d = own.load_drive(p, level)
        if d is not None:
            drives[key] = d
    return drives


def stack(drives, keys):
    ws = [own.windows(drives[k][0], drives[k][1]) for k in keys]
    return np.concatenate([w[0] for w in ws]), np.concatenate([w[1] for w in ws])


def score(model, drives, keys, variant, extra):
    rows = []
    for k in keys:
        x, y, s = drives[k]
        for w in own.outage_scores(model, x, y, s):
            rows.append(dict(variant=variant, drive=k, **extra, **w))
    return rows


def fine_tune(model, drives, keys):
    val = keys[::6] or keys[:1]
    fit = [k for k in keys if k not in val] or keys
    fx, fy = stack(drives, fit)
    vx, vy = stack(drives, val)
    model.compile(optimizer=tf.keras.optimizers.Adam(1e-4), loss="mse", metrics=["mae"])
    model.fit(fx, fy, validation_data=(vx, vy), epochs=40, batch_size=128, verbose=0,
              callbacks=[tf.keras.callbacks.EarlyStopping(monitor="val_loss", patience=6, restore_best_weights=True)])
    return model


def train_mountaug(xtr, ytr, xva, yva, seed, epochs):
    tf.keras.utils.set_random_seed(seed)
    rng = np.random.default_rng(seed)
    sample = xtr[:: max(1, len(xtr) // 3000)]
    flat = rotate_windows(sample, random_mount_rotations(len(sample), rng)).reshape(-1, 9)
    model = build_model(flat.mean(0), flat.std(0) + 1e-6, own.WINDOW)
    xva_aug = rotate_windows(xva, random_mount_rotations(len(xva), rng)).astype(np.float32)
    model.fit(MountAugSequence(xtr, ytr, seed=seed), validation_data=(xva_aug, yva), epochs=epochs, verbose=0,
              callbacks=[tf.keras.callbacks.EarlyStopping(monitor="val_loss", patience=3, restore_best_weights=True)])
    return model


def summarise(df: pd.DataFrame) -> dict:
    out = {}
    for v, g in df.groupby("variant"):
        diff = g.model - g.hold
        per_drive = g.groupby("drive").apply(lambda d: (d.model < d.hold).mean(), include_groups=False)
        out[v] = dict(
            windows=int(len(g)), drives=int(g.drive.nunique()),
            hold_median_pct=float(g.hold.median()), model_median_pct=float(g.model.median()),
            model_better_share=float((g.model < g.hold).mean()),
            median_improvement_pts=float(-diff.median()),
            drives_where_model_wins=int((per_drive > 0.5).sum()),
        )
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--folds", type=int, default=5)
    ap.add_argument("--seeds", type=int, default=3)
    ap.add_argument("--epochs", type=int, default=15)
    ap.add_argument("--stride", type=int, default=20)
    args = ap.parse_args()
    own.OUT.mkdir(parents=True, exist_ok=True)
    t0 = time.time()

    raw = load_own(level=False)
    lvl = load_own(level=True)
    keys = sorted(raw)
    print(f"own drives: {len(keys)}", flush=True)

    split = load_split()
    xtr, ytr = iovnbd_windows(split["train"], args.stride)
    xva, yva = iovnbd_windows(split["val"], args.stride)
    print(f"IO-VNBD windows: train {len(xtr)}, val {len(xva)}", flush=True)

    rows = []
    mountaug_seed0 = None
    for seed in range(args.seeds):
        m = train_mountaug(xtr, ytr, xva, yva, seed, args.epochs)
        if seed == 0:
            mountaug_seed0 = m
        rows += score(m, raw, keys, "iovnbd_mountaug", {"seed": seed, "fold": -1})
        print(f"[mountaug seed {seed}] done ({time.time() - t0:.0f}s)", flush=True)

    rng = np.random.default_rng(42)
    order = [str(k) for k in rng.permutation(keys)]
    folds = [order[i::args.folds] for i in range(args.folds)]
    for f, test_keys in enumerate(folds):
        train_keys = [k for k in keys if k not in test_keys]
        m = tf.keras.models.clone_model(mountaug_seed0)
        m.set_weights(mountaug_seed0.get_weights())
        m = fine_tune(m, raw, train_keys)
        rows += score(m, raw, test_keys, "iovnbd_mountaug_ft", {"seed": 0, "fold": f})
        b = fine_tune(tf.keras.models.load_model(BASE_MODEL), lvl, train_keys)
        rows += score(b, lvl, test_keys, "finetune_level", {"seed": 0, "fold": f})
        print(f"[fold {f + 1}/{args.folds}] test {test_keys} done ({time.time() - t0:.0f}s)", flush=True)

    df = pd.DataFrame(rows)
    df.to_csv(own.OUT / "cv_windows.csv", index=False)
    summary = summarise(df)
    summary["iovnbd_mountaug_by_seed"] = {
        int(s): float(g.model.median()) for s, g in df[df.variant == "iovnbd_mountaug"].groupby("seed")
    }
    (own.OUT / "cv_summary.json").write_text(json.dumps(summary, indent=1))
    mountaug_seed0.save(own.OUT / "cv_iovnbd_mountaug_seed0.keras")
    conv = tf.lite.TFLiteConverter.from_keras_model(mountaug_seed0)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]
    (own.OUT / "cv_iovnbd_mountaug_seed0.tflite").write_bytes(conv.convert())
    print("CV_SUMMARY " + json.dumps(summary), flush=True)
    print(f"total {time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
