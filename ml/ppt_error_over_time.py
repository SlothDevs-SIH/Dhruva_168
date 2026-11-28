"""PPT line chart: position error, second by second, while GPS is switched off.

One real road test (harsh_7 GPS-off test): the app was not allowed to use GPS
for 60 s while the real GPS kept being logged, so the error is known at every
moment. DHRUVA = distance from the app's position to the real position.
Frozen map = distance from the last GPS fix before the test (where a normal
app's dot stays) to the real position.
"""
import math

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

CSV = r"G:\My Drive\SIH_168\DATA_CSV\harsh_7.csv"
OUT = r"C:\Soham\college work\SlothDevs_DHRUVA\ppt_error_over_time.png"
NAVY, ORANGE, GREY, INK, MUTED = "#1B2A6B", "#E8792B", "#9AA0AE", "#1F2433", "#5B6275"


def dist(lat1, lon1, lat2, lon2):
    p = np.pi / 180
    x = np.sin((lat2 - lat1) * p / 2) ** 2 + np.cos(lat1 * p) * np.cos(lat2 * p) * np.sin((lon2 - lon1) * p / 2) ** 2
    return 2 * 6371000 * np.arcsin(np.sqrt(x))


df = pd.read_csv(CSV)
df["s"] = (df.t_ms - df.t_ms.min()) / 1000
test = df[df.type == "blackout"].iloc[0]
a, b = test.s - test.bo_duration_s, test.s
gps = df[(df.type == "gps") & (df.gps_acc <= 25)]
before = gps[gps.s <= a].iloc[-1]
truth = gps[(gps.s >= a - 1) & (gps.s <= b + 1)]
ticks = df[(df.type == "tick") & (df.s >= a) & (df.s <= b)].dropna(subset=["app_lat"])
t = ticks.s.to_numpy()
tlat = np.interp(t, truth.s, truth.gps_lat)
tlon = np.interp(t, truth.s, truth.gps_lon)
dhruva = dist(ticks.app_lat.to_numpy(), ticks.app_lon.to_numpy(), tlat, tlon)
frozen = dist(before.gps_lat, before.gps_lon, tlat, tlon)
x = t - a
# the app's own score at the end (first real fix after the test)
end_err, path = test.bo_error_m, test.bo_true_path_m

fig = plt.figure(figsize=(16, 9), dpi=150, facecolor="white")
fig.text(0.05, 0.915, "GPS switched off for 60 seconds on a real road", fontsize=30, weight="bold", color=NAVY)
fig.text(0.05, 0.868, "Position error every second, measured against real GPS logged in the background (road test, Sept 2026)",
         fontsize=15, color=MUTED)
ax = fig.add_axes([0.07, 0.17, 0.62, 0.64])
ax.plot(x, frozen, color=GREY, lw=3, solid_capstyle="round")
ax.plot(x, dhruva, color=NAVY, lw=3.5, solid_capstyle="round")
ax.fill_between(x, dhruva, frozen, color=ORANGE, alpha=0.08, lw=0)
ax.scatter([x[-1]], [frozen[-1]], s=90, color=GREY, zorder=5, edgecolor="white", linewidth=2)
ax.scatter([x[-1]], [end_err], s=110, color=NAVY, zorder=5, edgecolor="white", linewidth=2)
ax.text(x[-1] - 1, frozen[-1] + 18, f"Normal map app: {frozen[-1]:.0f} m off", ha="right", fontsize=17, weight="bold", color=INK)
ax.text(x[-1] - 1, end_err + 34, f"DHRUVA: {end_err:.0f} m off", ha="right", fontsize=17, weight="bold", color=INK)
ax.annotate("dead reckoning takes over", (x[25], dhruva[25]), xytext=(13, 60), fontsize=12, color=MUTED,
            arrowprops=dict(arrowstyle="-", color=MUTED, lw=1))
ax.text(30, frozen[len(frozen) // 2] + 40, "dot frozen where GPS was lost", fontsize=13, color=MUTED, ha="center")
ax.set_xlim(0, 63)
ax.set_ylim(0, max(frozen) * 1.15)
ax.set_xlabel("seconds without GPS", fontsize=14, color=MUTED)
ax.set_ylabel("metres from the real position", fontsize=14, color=MUTED)
ax.tick_params(colors=MUTED, labelsize=12)
for s in ["top", "right"]:
    ax.spines[s].set_visible(False)
for s in ["left", "bottom"]:
    ax.spines[s].set_color("#D5D8E0")
ax.grid(axis="y", color="#EEF0F4")
ax.set_axisbelow(True)

side = fig.add_axes([0.73, 0.17, 0.23, 0.64])
side.axis("off")
side.add_patch(plt.Rectangle((0, 0.5), 1, 0.5, color=NAVY, transform=side.transAxes))
side.text(0.5, 0.8, f"{100 * end_err / path:.1f}%", fontsize=64, weight="bold", color="white", ha="center", va="center", transform=side.transAxes)
side.text(0.5, 0.6, f"drift in this test\n{end_err:.0f} m off after {path:.0f} m", fontsize=15, color="white", ha="center", va="center", transform=side.transAxes)
side.add_patch(plt.Rectangle((0, 0.05), 1, 0.38, facecolor="#F3F5FA", edgecolor="#E1E5EE", transform=side.transAxes))
side.text(0.5, 0.3, f"{frozen[-1] / end_err:.0f}x", fontsize=46, weight="bold", color=NAVY, ha="center", va="center", transform=side.transAxes)
side.text(0.5, 0.14, "closer to the real position\nthan a frozen map", fontsize=14, color=MUTED, ha="center", va="center", transform=side.transAxes)
fig.text(0.05, 0.05, "DHRUVA: phone sensors + AI-assisted speed + road-aware map matching, no GPS. Frozen map: position held at the last GPS fix.",
         fontsize=12, color=MUTED)
fig.savefig(OUT, facecolor="white")
print("saved", OUT, "| frozen end %.0f m, dhruva end %.0f m (tick %.0f m)" % (frozen[-1], end_err, dhruva[-1]))
