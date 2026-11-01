"""Can the accelerometer track stop-and-go speed during a GPS loss?

On real drives (DHRUVA recorder CSVs) take 60 s windows where GPS was good
(so the truth is known), pretend GPS is lost, and compare speed estimates:

  hold   - last GPS speed held (current app)
  accel  - last GPS speed + integrated forward acceleration, the forward
           axis/bias learned from the preceding GPS-good minutes by least
           squares of horizontal linear acceleration against GPS dv/dt

Metric: along-track distance error at the end of the window, as % of the
distance really travelled (speed error only; heading is common to both).

    python ml/stopgo_eval.py "G:/My Drive/SIH_168/DATA_CSV"
"""
import sys
from pathlib import Path

import numpy as np
import pandas as pd

WINDOW_S = 60.0
TRAIN_S = 120.0
STEP_S = 60.0


def horizontal_linear_accel(t: pd.DataFrame) -> np.ndarray:
    """Linear acceleration in a gravity-levelled frame, horizontal part only
    (2 components, fixed to the phone's own heading)."""
    a = t[["ax", "ay", "az"]].to_numpy(float)
    g = t[["grx", "gry", "grz"]].to_numpy(float)
    lin = a - g
    gu = g / np.linalg.norm(g, axis=1, keepdims=True)
    horiz = lin - np.sum(lin * gu, axis=1, keepdims=True) * gu
    # horizontal basis per sample: e1 = device y projected, e2 = gu x e1
    y = np.array([0.0, 1.0, 0.0])
    e1 = y - (gu @ y)[:, None] * gu
    small = np.linalg.norm(e1, axis=1) < 0.3  # phone upright: use -z instead
    e1[small] = (np.array([0, 0, -1.0]) - (gu[small] @ np.array([0, 0, -1.0]))[:, None] * gu[small])
    e1 /= np.linalg.norm(e1, axis=1, keepdims=True)
    e2 = np.cross(gu, e1)
    return np.stack([np.sum(horiz * e1, 1), np.sum(horiz * e2, 1)], axis=1)


def evaluate(path: Path):
    df = pd.read_csv(path)
    t = df[df.type == "tick"].dropna(subset=["ax", "grx"]).copy()
    g = df[(df.type == "gps") & (df.gps_acc <= 25) & df.gps_speed.notna()][["t_ms", "gps_speed"]].sort_values("t_ms")
    if len(t) < 600 or len(g) < 100:
        return []
    t = pd.merge_asof(t.drop(columns=["gps_speed"]).sort_values("t_ms"), g, on="t_ms", direction="nearest", tolerance=1500)
    t["s"] = (t.t_ms - t.t_ms.iloc[0]) / 1000
    ah = horizontal_linear_accel(t)
    # smooth to ~1 s so it lines up with 1 Hz GPS speed changes
    k = 10
    ah_s = np.stack([np.convolve(ah[:, i], np.ones(k) / k, mode="same") for i in range(2)], axis=1)
    v = t.gps_speed.to_numpy()
    s = t.s.to_numpy()
    dvdt = np.gradient(pd.Series(v).interpolate(limit_direction="both").to_numpy(), s)

    results = []
    start = TRAIN_S
    while start + WINDOW_S <= s[-1]:
        tr = (s >= start - TRAIN_S) & (s < start) & np.isfinite(v)
        win = (s >= start) & (s < start + WINDOW_S)
        truth = v[win]
        if tr.sum() < 600 or np.isnan(truth).mean() > 0.2 or np.nanmean(truth) < 3:
            start += STEP_S
            continue
        X = np.column_stack([ah_s[tr], np.ones(tr.sum())])
        w, *_ = np.linalg.lstsq(X, dvdt[tr], rcond=None)
        v0 = v[tr][np.isfinite(v[tr])][-1]
        dt = np.diff(np.r_[s[win][0], s[win]])
        truth_i = pd.Series(truth).interpolate(limit_direction="both").to_numpy()
        dist_true = np.sum(truth_i * dt)
        # hold
        d_hold = v0 * np.sum(dt)
        # accel: integrate forward accel, clamp at >= 0
        va, d_acc = v0, 0.0
        for a2, step in zip(ah_s[win], dt):
            va = max(0.0, va + (a2 @ w[:2] + w[2]) * step)
            d_acc += va * step
        results.append(dict(file=path.name, start=start, true_m=dist_true,
                            hold=abs(d_hold - dist_true) / dist_true * 100,
                            accel=abs(d_acc - dist_true) / dist_true * 100,
                            fit_gain=float(np.linalg.norm(w[:2])),
                            speed_var=float(np.nanstd(truth))))
        start += STEP_S
    return results


def main():
    paths = []
    for arg in sys.argv[1:]:
        p = Path(arg)
        paths += [f for f in sorted(p.glob("*.csv")) if "(" not in f.name] if p.is_dir() else [p]
    rows = []
    for p in paths:
        try:
            rows += evaluate(p)
        except Exception as e:
            print(f"{p.name}: skipped ({e})")
    if not rows:
        print("no usable windows")
        return
    r = pd.DataFrame(rows)
    print(r.round(1).to_string(index=False))
    print(f"\n{len(r)} windows from {r.file.nunique()} drives")
    for m in ("hold", "accel"):
        print(f"  {m:5s}: median {r[m].median():.1f}%  p75 {r[m].quantile(.75):.1f}%  under 10%: {np.mean(r[m] < 10):.0%}")
    busy = r[r.speed_var > r.speed_var.median()]
    print(f"  stop-and-go half (speed std > {r.speed_var.median():.1f} m/s): hold {busy.hold.median():.1f}% vs accel {busy.accel.median():.1f}%")


if __name__ == "__main__":
    main()
