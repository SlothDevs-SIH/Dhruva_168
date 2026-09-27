"""One-screen report for DHRUVA drive-recorder CSVs.

    python ml/drive_report.py path/to/drive.csv [more.csv ...]
    python ml/drive_report.py "G:/My Drive/DATA_CSV"        # every CSV in a folder

Per drive: length, GPS quality, GPS vs shown speed, every GPS-off test and
real GPS loss with its drift %, time the direction was not trusted, and how
far the speed model is from GPS (for retraining).
"""
import sys
from pathlib import Path

import numpy as np
import pandas as pd


def report(path: Path) -> str:
    df = pd.read_csv(path)
    t = df[df.type == "tick"]
    g = df[df.type == "gps"]
    out = [f"=== {path.name}"]
    if df.empty:
        return out[0] + ": empty"
    dur_min = (df.t_ms.max() - df.t_ms.min()) / 60000
    good = g[g.gps_acc <= 25]
    out.append(f"  {dur_min:.1f} min | {len(g)} GPS fixes ({len(good) / max(1, len(g)):.0%} accurate), "
               f"median acc {g.gps_acc.median():.1f} m")

    gps_kmh = g.gps_speed * 3.6
    moving = gps_kmh[gps_kmh > 5]
    if len(moving):
        out.append(f"  GPS speed: max {gps_kmh.max():.0f} km/h, moving median {moving.median():.0f} km/h")
    if "app_speed_kmh" in t:
        live = t[(t.gnss_age_s < 3) & (t.blackout != 1)]
        out.append(f"  shown speed: max {t.app_speed_kmh.max():.0f} km/h "
                   f"(while GPS live: max {live.app_speed_kmh.max():.0f})")

    tests = df[df.type == "blackout"]
    real = df[df.type == "outage"] if "outage" in set(df.type) else df.iloc[0:0]
    for label, rows in (("GPS-off test", tests), ("real GPS loss", real)):
        for _, r in rows.iterrows():
            drift = f"{r.bo_drift_pct:.1f}% drift" if pd.notna(r.bo_drift_pct) else "no %"
            err = f"{r.bo_error_m:.0f} m off" if pd.notna(r.bo_error_m) else "no GPS to score"
            out.append(f"  {label}: {r.bo_duration_s:.0f} s, {r.bo_true_path_m:.0f} m travelled -> {err}, {drift}")
    drifts = pd.concat([tests.bo_drift_pct, real.bo_drift_pct]).dropna()
    if len(drifts):
        out.append(f"  drift: median {drifts.median():.1f}%, {np.mean(drifts < 10):.0%} of {len(drifts)} under 10%")

    if "heading_trusted" in t:
        untrusted = 1 - t.heading_trusted.mean()
        out.append(f"  direction not trusted {untrusted:.0%} of the time")

    if "model_kmh" in t and len(good):
        m = pd.merge_asof(t.drop(columns=["gps_speed"]).sort_values("t_ms"), good[["t_ms", "gps_speed"]].sort_values("t_ms"),
                          on="t_ms", direction="backward", tolerance=1500).dropna(subset=["model_kmh", "gps_speed"])
        m = m[m.gps_speed * 3.6 > 10]
        if len(m) > 20:
            err = m.model_kmh - m.gps_speed * 3.6
            corr = np.corrcoef(m.model_kmh, m.gps_speed)[0, 1]
            out.append(f"  AI speed model vs GPS: MAE {err.abs().mean():.1f} km/h, bias {err.mean():+.1f}, corr {corr:.2f}")
    return "\n".join(out)


def main():
    paths = []
    for arg in sys.argv[1:]:
        p = Path(arg)
        paths += sorted(p.glob("*.csv"), key=lambda f: f.stat().st_mtime) if p.is_dir() else [p]
    if not paths:
        print(__doc__)
        return
    for p in paths:
        try:
            print(report(p))
        except Exception as e:  # one bad file must not hide the rest
            print(f"=== {p.name}: could not read ({e})")


if __name__ == "__main__":
    main()
