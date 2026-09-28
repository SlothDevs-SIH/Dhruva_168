"""PPT results figure: DHRUVA vs a frozen map dot after GPS loss.

Numbers (drives recorded after the final 16:27 build, 34 scored GPS losses):
frozen-dot baseline = distance between the last GPS fix before the loss and the
first after it (where a normal map app's dot would be vs where the car is).
Run the analysis in the session notes to refresh them.
"""
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyBboxPatch

NAVY, ORANGE, GREY, INK, MUTED = "#1B2A6B", "#E8792B", "#9AA0AE", "#1F2433", "#5B6275"
OUT = r"C:\Soham\college work\SlothDevs_DHRUVA\ppt_results_dhruva_vs_frozen.png"

FROZEN_PCT, FROZEN_M = 98.5, 532
DHRUVA_PCT, DHRUVA_M = 12.1, 76
TARGET = 10

fig = plt.figure(figsize=(16, 9), dpi=150, facecolor="white")
fig.text(0.04, 0.92, "When GPS drops, where does your map think you are?", fontsize=30, weight="bold", color=NAVY)
fig.text(0.04, 0.875, "Median position error when GPS returns · % of the distance driven without GPS · lower is better",
         fontsize=15, color=MUTED)

ax = fig.add_axes([0.04, 0.2, 0.54, 0.58])
labels = ["Normal phone navigation (dot freezes where GPS was lost)", "DHRUVA (sensor fusion + AI, no GPS)"]
vals = [FROZEN_PCT, DHRUVA_PCT]
ys = [1, 0]
ax.barh(ys, vals, height=0.42, color=[GREY, NAVY], edgecolor="white", linewidth=2)
for y, lab in zip(ys, labels):
    ax.text(0, y + 0.33, lab, fontsize=16, weight="bold", color=INK, va="bottom")
for y, v, m in zip(ys, vals, [FROZEN_M, DHRUVA_M]):
    ax.text(v + 1.5, y, f"{v:.1f}%\n{m} m off", va="center", fontsize=19, weight="bold", color=INK, linespacing=1.1)
ax.axvline(TARGET, color=ORANGE, lw=2, ls=(0, (5, 4)))
ax.text(TARGET + 0.8, -0.5, "PS target < 10%", color=INK, fontsize=13, weight="bold")
ax.set_yticks([])
ax.set_xlim(0, 125)
ax.set_ylim(-0.6, 1.75)
ax.set_xticks([0, 25, 50, 75, 100], ["0%", "25%", "50%", "75%", "100%"], fontsize=12, color=MUTED)
for s in ["top", "right", "left"]:
    ax.spines[s].set_visible(False)
ax.spines["bottom"].set_color("#D5D8E0")
ax.tick_params(axis="y", length=0)
ax.grid(axis="x", color="#EEF0F4", lw=1)
ax.set_axisbelow(True)

# hero number + KPI tiles
hero = fig.add_axes([0.63, 0.2, 0.33, 0.62])
hero.axis("off")
hero.add_patch(FancyBboxPatch((0, 0.52), 1, 0.46, boxstyle="round,pad=0,rounding_size=0.04", color=NAVY, transform=hero.transAxes))
hero.text(0.5, 0.82, "87%", fontsize=72, weight="bold", color="white", ha="center", va="center", transform=hero.transAxes)
hero.text(0.5, 0.62, "less position error than a frozen map\n(median over 34 GPS losses: real + tests)", fontsize=15,
          color="white", ha="center", va="center", transform=hero.transAxes)
tiles = [("27", "real car & bike\ndrives"), ("94%", "of GPS losses\nDHRUVA was closer"), ("0.3%", "best: 2 m off\nafter 645 m")]
for i, (big, small) in enumerate(tiles):
    x = i / 3 + 0.01
    hero.add_patch(FancyBboxPatch((x, 0.05), 0.31, 0.4, boxstyle="round,pad=0,rounding_size=0.04",
                                  facecolor="#F3F5FA", edgecolor="#E1E5EE", transform=hero.transAxes))
    hero.text(x + 0.155, 0.31, big, fontsize=30, weight="bold", color=NAVY, ha="center", va="center", transform=hero.transAxes)
    hero.text(x + 0.155, 0.14, small, fontsize=12, color=MUTED, ha="center", va="center", transform=hero.transAxes)

fig.text(0.04, 0.07, "Measured on the team's own drives with the in-app recorder (Sept 2026, final build): real GPS losses and automatic "
         "60 s GPS-off tests, scored against real GPS logged in the background.", fontsize=11.5, color=MUTED)
fig.text(0.04, 0.04, "Frozen map = where a normal app's dot stays (last fix before the loss) vs where the car really is when GPS returns.",
         fontsize=11.5, color=MUTED)
fig.savefig(OUT, facecolor="white")
print("saved", OUT)
