"""Demo asset: the true GPS track vs DHRUVA's estimate during each GPS loss.

    python ml/demo_track_plot.py path/to/drive.csv out.png

Draws the whole drive (grey), and for every scored GPS loss (recorder rows
type=blackout/outage) the real path during the loss (green, from the GPS
fixes that were logged but ignored) against the position DHRUVA showed
(orange), with the final error written next to it.
"""
import math
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import pandas as pd

R = 6371000.0


def main():
    csv, out = sys.argv[1], sys.argv[2]
    df = pd.read_csv(csv)
    df["s"] = (df.t_ms - df.t_ms.min()) / 1000
    g = df[(df.type == "gps") & (df.gps_acc <= 25)]
    t = df[df.type == "tick"].dropna(subset=["app_lat"])
    lat0, lon0 = g.gps_lat.iloc[0], g.gps_lon.iloc[0]

    def xy(lat, lon):
        return ((lon - lon0) * math.pi / 180 * R * math.cos(math.radians(lat0)), (lat - lat0) * math.pi / 180 * R)

    fig, ax = plt.subplots(figsize=(7, 9), dpi=160)
    gx, gy = xy(g.gps_lat, g.gps_lon)
    ax.plot(gx, gy, color="#c8c8c8", lw=6, solid_capstyle="round", zorder=1, label="Whole drive (GPS)")
    colors = ["#1E8A3C", "#1B2A6B"]
    events = df[df.type.isin(["blackout", "outage"]) & df.bo_drift_pct.notna()]
    for i, (_, r) in enumerate(events.iterrows()):
        a, b = r.s - r.bo_duration_s, r.s
        truth = g[(g.s >= a - 1) & (g.s <= b + 1)]
        est = t[(t.s >= a) & (t.s <= b)]
        tx, ty = xy(truth.gps_lat, truth.gps_lon)
        ex, ey = xy(est.app_lat, est.app_lon)
        if r.type == "outage":
            # Real loss: no GPS in between, so only the fixes either side are
            # known - draw them joined by a thin straight line, not a "path".
            ax.plot([tx.iloc[0], tx.iloc[-1]], [ty.iloc[0], ty.iloc[-1]], color="#1E8A3C", lw=1.5, ls=":",
                    zorder=2, label="Real GPS loss: last and next GPS fix (no GPS in between)")
        else:
            ax.plot(tx, ty, color="#1B2A6B", lw=3.5, zorder=2,
                    label="GPS-off test: true path (real GPS logged, app ignored it)")
        ax.plot(ex, ey, color="#E8792B", lw=2, ls="--", zorder=3,
                label="DHRUVA estimate (no GPS)" if i == 0 else None)
        ax.scatter([tx.iloc[-1]], [ty.iloc[-1]], s=60, color="#1E8A3C" if r.type == "outage" else "#1B2A6B", zorder=4)
        ax.scatter([ex.iloc[-1]], [ey.iloc[-1]], s=60, color="#E8792B", marker="X", zorder=5)
        ax.annotate(f"{r.bo_duration_s:.0f} s without GPS\n{r.bo_true_path_m:.0f} m driven\n"
                    f"off by {r.bo_error_m:.0f} m ({r.bo_drift_pct:.1f}%)",
                    (ex.iloc[-1], ey.iloc[-1]), textcoords="offset points", xytext=(14, -10),
                    fontsize=10, fontweight="bold", color="#1B2A6B",
                    bbox=dict(boxstyle="round,pad=0.4", fc="white", ec="#E8792B"))
    ax.set_aspect("equal")
    ax.set_xlabel("metres east")
    ax.set_ylabel("metres north")
    ax.set_title("DHRUVA — position without GPS vs the real path", fontsize=13, fontweight="bold", color="#1B2A6B")
    ax.grid(alpha=0.25)
    ax.legend(loc="best", fontsize=8.5, framealpha=0.95)
    fig.tight_layout()
    fig.savefig(out)
    print("saved", out)


if __name__ == "__main__":
    main()
