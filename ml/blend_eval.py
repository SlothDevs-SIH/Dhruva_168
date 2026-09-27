"""Blend of held GPS speed and the (offset-corrected) model speed.

Cross-validation showed hold wins on steady drives and the mount-augmented
model wins on stop-and-go drives. Their errors are in opposite situations,
so a weighted blend may beat both. Scores the same 60 s GPS-off windows as
cross_validate.py with signed distances, for several blend weights.

    python ml/blend_eval.py path/to/model.keras
"""
import sys

import numpy as np
import pandas as pd
import tensorflow as tf

import train_own_drives as own
from cross_validate import load_own

WEIGHTS = [0.0, 0.25, 0.5, 0.75, 1.0]  # share of the model in the speed


def windows_signed(model, x, y, s, window_s=60.0, step_s=20.0):
    pred = model.predict(own.windows(x, np.ones(len(x)), stride=1)[0], verbose=0, batch_size=2048).ravel()
    full = np.full(len(x), np.nan)
    full[own.WINDOW - 1:] = pred
    out = []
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
        vm = np.where(np.isfinite(vm), vm, v0)
        d_hold = v0 / 3.6 * dt.sum()
        d_model = np.sum(vm / 3.6 * dt)
        out.append(dict(true_m=true_m, d_hold=d_hold, d_model=d_model))
        start += step_s
    return out


def main():
    model = tf.keras.models.load_model(sys.argv[1])
    drives = load_own(level=False)
    rows = []
    for k, (x, y, s) in drives.items():
        for w in windows_signed(model, x, y, s):
            rows.append(dict(drive=k, **w))
    df = pd.DataFrame(rows)
    print(f"{len(df)} windows, {df.drive.nunique()} drives")
    hold_err = (df.d_hold - df.true_m).abs() / df.true_m * 100
    for a in WEIGHTS:
        d = (1 - a) * df.d_hold + a * df.d_model
        err = (d - df.true_m).abs() / df.true_m * 100
        print(f"  model share {a:.2f}: median {err.median():5.1f}%  p75 {err.quantile(.75):5.1f}%  "
              f"under 10% {np.mean(err < 10):4.0%}  beats hold in {np.mean(err < hold_err):4.0%}")


if __name__ == "__main__":
    main()
