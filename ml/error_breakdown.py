"""Where does the dead-reckoning error come from? For every scored GPS loss
(recorder rows type=blackout / outage) in the team's drive CSVs, split the
final position error into:

  along-track  - along the true direction of travel  -> speed estimate wrong
  cross-track  - sideways                            -> heading / map matching wrong

and report which dominates, overall and per speed band.

    python ml/error_breakdown.py "G:/My Drive/SIH_168/DATA_CSV"
"""
import math
import sys
from pathlib import Path

import numpy as np
import pandas as pd

R = 6371000.0


def to_xy(lat, lon, lat0, lon0):
    return (math.radians(lon - lon0) * R * math.cos(math.radians(lat0)), math.radians(lat - lat0) * R)


def events(path: Path):
    df = pd.read_csv(path)
    if "bo_error_m" not in df:
        return []
    df["s"] = (df.t_ms - df.t_ms.min()) / 1000
    good = df[(df.type == "gps") & (df.gps_acc <= 25)]
    ticks = df[df.type == "tick"]
    out = []
    for _, r in df[df.type.isin(["blackout", "outage"])].iterrows():
        if pd.isna(r.bo_error_m) or r.bo_true_path_m < 50:
            continue
        a, b = r.s - r.bo_duration_s, r.s
        before, after = good[good.s <= a + 0.5], good[good.s >= b - 0.5]
        if before.empty or after.empty:
            continue
        p0, p1 = before.iloc[-1], after.iloc[0]
        app = ticks[ticks.s <= p1.s].iloc[-1]
        tx, ty = to_xy(p1.gps_lat, p1.gps_lon, p0.gps_lat, p0.gps_lon)
        ax, ay = to_xy(app.app_lat, app.app_lon, p0.gps_lat, p0.gps_lon)
        chord = math.hypot(tx, ty)
        if chord < 30:
            continue
        ux, uy = tx / chord, ty / chord
        ex, ey = ax - tx, ay - ty
        along = ex * ux + ey * uy  # + = app ahead of truth (too fast)
        cross = -ex * uy + ey * ux
        w = ticks[(ticks.s >= a) & (ticks.s <= b)]
        speed_before = (p0.gps_speed or 0) * 3.6 if pd.notna(p0.gps_speed) else np.nan
        speed_after = p1.gps_speed * 3.6 if pd.notna(p1.gps_speed) else np.nan
        out.append(dict(
            drive=path.name, kind=r.type, dur_s=r.bo_duration_s, path_m=r.bo_true_path_m,
            err_m=r.bo_error_m, drift_pct=r.bo_drift_pct,
            along_m=along, cross_m=cross,
            true_kmh=r.bo_true_path_m / r.bo_duration_s * 3.6, held_kmh=speed_before,
            speed_change_kmh=speed_after - speed_before,
            shown_kmh=w.app_speed_kmh.mean() if len(w) else np.nan,
        ))
    return out


def main():
    paths = []
    for arg in sys.argv[1:]:
        p = Path(arg)
        paths += [f for f in sorted(p.glob("*.csv"))] if p.is_dir() else [p]
    rows = []
    for p in paths:
        try:
            rows += events(p)
        except Exception as e:
            print(f"{p.name}: skipped ({e})")
    d = pd.DataFrame(rows)
    if d.empty:
        print("no scored GPS losses")
        return
    d["along_share"] = d.along_m.abs() / (d.along_m.abs() + d.cross_m.abs())
    pd.set_option("display.width", 200)
    print(d[["drive", "kind", "dur_s", "path_m", "err_m", "drift_pct", "along_m", "cross_m", "true_kmh", "held_kmh", "speed_change_kmh"]]
          .round(1).sort_values("drift_pct").to_string(index=False))
    print(f"\n{len(d)} scored GPS losses from {d.drive.nunique()} drives")
    print(f"median drift {d.drift_pct.median():.1f}%  | under 10%: {np.mean(d.drift_pct < 10):.0%}")
    print(f"median |along-track| {d.along_m.abs().median():.0f} m vs |cross-track| {d.cross_m.abs().median():.0f} m;"
          f" along-track is the bigger part in {np.mean(d.along_share > 0.5):.0%} of losses")
    print(f"app too fast (ahead) in {np.mean(d.along_m > 0):.0%}, too slow (behind) in {np.mean(d.along_m < 0):.0%}")
    bad = d[d.drift_pct >= 20]
    if len(bad):
        print(f"worst losses (>=20%): {len(bad)}; along-track dominates in {np.mean(bad.along_share > 0.5):.0%};"
              f" median true speed {bad.true_kmh.median():.0f} km/h vs held {bad.held_kmh.median():.0f} km/h")


if __name__ == "__main__":
    main()
