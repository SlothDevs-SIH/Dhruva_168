"""Which "speed to hold" best predicts distance during a GPS loss?

The current app holds the last GPS speed. On real drives the remaining
error is mostly that speed guess (the vehicle speeds up / slows down / stops
during the loss). Candidates, all computable from GPS before the loss:

  last        last GPS speed (current app)
  mean_Ns     mean GPS speed over the last N s, stops included
  blend_N     0.5 last + 0.5 mean_Ns

Scored on every 60 s window with good GPS in the team drives (pretend GPS
is lost; truth = GPS distance travelled). Metric: |distance error| / true %.

    python ml/held_speed_eval.py "G:/My Drive/SIH_168/DATA_CSV" [--window 60]
"""
import argparse
from pathlib import Path

import numpy as np
import pandas as pd


def gps_series(path: Path):
    df = pd.read_csv(path, usecols=lambda c: c in {"t_ms", "type", "gps_acc", "gps_speed"})
    g = df[(df.type == "gps") & (df.gps_acc <= 25) & df.gps_speed.notna()].sort_values("t_ms")
    if len(g) < 120:
        return None
    s = (g.t_ms.to_numpy() - g.t_ms.iloc[0]) / 1000.0
    return s, g.gps_speed.to_numpy()


def candidates(s, v, start):
    pre = lambda n: v[(s >= start - n) & (s < start)]
    last = v[s < start][-1]
    out = {"last": last}
    for n in (10, 30, 60, 120):
        p = pre(n)
        m = p.mean() if len(p) else last
        out[f"mean_{n}s"] = m
        out[f"blend_{n}s"] = 0.5 * last + 0.5 * m
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("dir")
    ap.add_argument("--window", type=float, default=60.0)
    args = ap.parse_args()
    rows = []
    for p in sorted(Path(args.dir).glob("*.csv")):
        d = gps_series(p)
        if d is None:
            continue
        s, v = d
        start = 60.0
        while start + args.window <= s[-1]:
            w = (s >= start) & (s < start + args.window)
            if w.sum() < args.window * 0.7 or (s < start).sum() < 30:
                start += 20
                continue
            ss, vv = s[w], v[w]
            true_m = np.trapezoid(vv, ss) + vv[0] * (ss[0] - start) + vv[-1] * (start + args.window - ss[-1])
            if true_m < 100:
                start += 20
                continue
            for name, spd in candidates(s, v, start).items():
                rows.append(dict(drive=p.name, start=start, method=name,
                                 err_pct=abs(spd * args.window - true_m) / true_m * 100))
            start += 20
    d = pd.DataFrame(rows)
    if d.empty:
        print("no windows")
        return
    n = d[d.method == "last"].shape[0]
    print(f"{n} windows of {args.window:.0f} s from {d.drive.nunique()} drives\n")
    summ = d.groupby("method").err_pct.agg(median="median", p75=lambda x: x.quantile(.75),
                                           under10=lambda x: np.mean(x < 10) * 100).round(1)
    base = d[d.method == "last"].set_index(["drive", "start"]).err_pct
    summ["beats_last_%"] = [
        round(float((d[d.method == m].set_index(["drive", "start"]).err_pct < base).mean() * 100), 0) for m in summ.index
    ]
    print(summ.sort_values("median").to_string())


if __name__ == "__main__":
    main()
