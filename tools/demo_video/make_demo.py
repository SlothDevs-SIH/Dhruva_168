"""Render the 3-minute DHRUVA demo raw cut (1920x1080, 30 fps, no audio).

    ml/.venv/Scripts/python tools/demo_video/make_demo.py

Inputs (paths below): Dhruva_demo.mp4 (UI walkthrough), harsh_7.mp4 + harsh_7.csv
(road test with a real GPS loss and a GPS-off test), demo_architecture.png.
Section 1 (0:00-0:12) is a slot for the AI-generated tunnel clip: the text
overlay is drawn over a dark background so the cut also works without it.
All numbers shown come from harsh_7.csv or the drive database - none invented.
"""
import math
import subprocess
from pathlib import Path

import cv2
import imageio_ffmpeg
import numpy as np
import pandas as pd
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(r"C:\Soham\college work\SlothDevs_DHRUVA")
DEMO = ROOT / "Dhruva_demo.mp4"
DRIVE_VIDEO = Path(r"G:\My Drive\SIH_168\DATA_VIDEO\harsh_7.mp4")
DRIVE_CSV = Path(r"G:\My Drive\SIH_168\DATA_CSV\harsh_7.csv")
ARCH = ROOT / "demo_architecture.png"
OUT = ROOT / "DHRUVA_demo_raw_3min.mp4"

W, H, FPS = 1920, 1080, 30
NAVY, ORANGE, GREEN, WHITE = (27, 42, 107), (232, 121, 43), (30, 138, 60), (255, 255, 255)
FONT = r"C:\Windows\Fonts\segoeui.ttf"
FONT_B = r"C:\Windows\Fonts\segoeuib.ttf"
_font_cache = {}


def font(size, bold=True):
    key = (size, bold)
    if key not in _font_cache:
        _font_cache[key] = ImageFont.truetype(FONT_B if bold else FONT, size)
    return _font_cache[key]


def ease(x):
    x = min(1.0, max(0.0, x))
    return x * x * (3 - 2 * x)


# ---------------- drawing helpers ----------------

def navy_bg():
    img = Image.new("RGB", (W, H), NAVY)
    d = ImageDraw.Draw(img)
    for y in range(H):  # subtle vertical gradient
        c = int(18 * y / H)
        d.line([(0, y), (W, y)], fill=(NAVY[0] + c // 2, NAVY[1] + c // 2, NAVY[2] + c))
    return img


BG = navy_bg()


def text_center(d, xy, text, size, fill=WHITE, bold=True, anchor="mm"):
    d.text(xy, text, font=font(size, bold), fill=fill, anchor=anchor)


def wrap(text, size, width, bold=True):
    words, lines, cur = text.split(), [], ""
    f = font(size, bold)
    for w in words:
        t = (cur + " " + w).strip()
        if f.getlength(t) <= width:
            cur = t
        else:
            lines.append(cur)
            cur = w
    lines.append(cur)
    return lines


def caption_panel(img, title, body, alpha=1.0, x=900, y=300, width=900, accent=ORANGE):
    """Right-hand caption block: accent bar, title, wrapped body."""
    if alpha <= 0:
        return img
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    a = int(255 * alpha)
    d.rectangle([x, y, x + 10, y + 70], fill=accent + (a,))
    yy = y
    for line in wrap(title, 54, width - 40):
        d.text((x + 36, yy), line, font=font(54), fill=WHITE + (a,))
        yy += 66
    yy += 18
    for line in wrap(body, 34, width - 40, bold=False):
        d.text((x + 36, yy), line, font=font(34, False), fill=(220, 226, 245, a))
        yy += 46
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def badge(img, text, x, y, size=40, fill=ORANGE, alpha=1.0, color=WHITE):
    if alpha <= 0:
        return img
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    f = font(size)
    tw = f.getlength(text)
    pad = size * 0.55
    d.rounded_rectangle([x, y, x + tw + 2 * pad, y + size * 1.7], radius=int(size * 0.5), fill=fill + (int(235 * alpha),))
    d.text((x + pad, y + size * 0.85), text, font=f, fill=color + (int(255 * alpha),), anchor="lm")
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def big_stat(img, line1, line2, alpha):
    """Bottom-centre results banner."""
    if alpha <= 0:
        return img
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    a = int(255 * alpha)
    d.rounded_rectangle([860, 700, 1840, 960], radius=28, fill=(255, 255, 255, int(245 * alpha)))
    d.rounded_rectangle([860, 700, 876, 960], radius=8, fill=ORANGE + (a,))
    d.text((1350, 790), line1, font=font(58), fill=NAVY + (a,), anchor="mm")
    d.text((1350, 880), line2, font=font(38, False), fill=(60, 70, 110, a), anchor="mm")
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def phone_composite(frame_rgb, highlight=None, zoom=1.0):
    """Phone screen (720x1600) in a device frame on a blurred, darkened copy of itself."""
    small = cv2.resize(frame_rgb, (192, 108), interpolation=cv2.INTER_AREA)
    bg = cv2.GaussianBlur(cv2.resize(small, (W, H), interpolation=cv2.INTER_LINEAR), (0, 0), 12)
    bg = (bg * 0.35 + np.array(NAVY) * 0.65).astype(np.uint8)
    img = Image.fromarray(bg)
    ph_h = int(940 * zoom)
    ph_w = int(ph_h * frame_rgb.shape[1] / frame_rgb.shape[0])
    screen = Image.fromarray(frame_rgb).resize((ph_w, ph_h), Image.LANCZOS)
    x0, y0 = 360 - (ph_w - 423) // 2, (H - ph_h) // 2
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([x0 - 14, y0 - 14, x0 + ph_w + 14, y0 + ph_h + 14], radius=48, fill=(12, 14, 22))
    mask = Image.new("L", (ph_w, ph_h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, ph_w, ph_h], radius=36, fill=255)
    img.paste(screen, (x0, y0), mask)
    if highlight is not None:
        (fx0, fy0, fx1, fy1), alpha = highlight
        if alpha > 0:
            layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
            ImageDraw.Draw(layer).rounded_rectangle(
                [x0 + fx0 * ph_w - 8, y0 + fy0 * ph_h - 8, x0 + fx1 * ph_w + 8, y0 + fy1 * ph_h + 8],
                radius=14, outline=ORANGE + (int(255 * alpha),), width=6)
            img = Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")
    return img


# Positions on the phone screen (fractions of 720x1600), measured on harsh_7.
STATUS_LINE = (0.23, 0.254, 0.79, 0.274)   # "GNSS LOST ..." / "GPS TEST ..." on the card
RESULT_LINE = (0.035, 0.338, 0.68, 0.360)  # "Real GPS loss 60 s: 0.3% drift ..." under REC


class Reader:
    """Sequential reader returning the frame at (or just after) a source time."""

    def __init__(self, path):
        self.cap = cv2.VideoCapture(str(path))
        self.frame, self.t = None, -1.0

    def at(self, t):
        if self.frame is None or t < self.t - 0.05 or t - self.t > 3.0:
            self.cap.set(cv2.CAP_PROP_POS_MSEC, max(0.0, t) * 1000)
            ok, f = self.cap.read()
            self.frame, self.t = cv2.cvtColor(f, cv2.COLOR_BGR2RGB), self.cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
        while self.t < t:
            ok, f = self.cap.read()
            if not ok:
                break
            self.frame, self.t = cv2.cvtColor(f, cv2.COLOR_BGR2RGB), self.cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
        return self.frame


# ---------------- data from the drive ----------------

df = pd.read_csv(DRIVE_CSV)
T0 = df.t_ms.min()
df["s"] = (df.t_ms - T0) / 1000
EV = {r.type: r for _, r in df[df.type.isin(["outage", "blackout"])].iterrows()}
LOSS, TEST = EV["outage"], EV["blackout"]
LOSS_START, LOSS_END = LOSS.s - LOSS.bo_duration_s, LOSS.s
TEST_START, TEST_END = TEST.s - TEST.bo_duration_s, TEST.s
gps = df[(df.type == "gps") & (df.gps_acc <= 25)].copy()


def haversine(a, b, c, d):
    p = math.pi / 180
    x = math.sin((c - a) * p / 2) ** 2 + math.cos(a * p) * math.cos(c * p) * math.sin((d - b) * p / 2) ** 2
    return 2 * 6371000 * math.asin(math.sqrt(x))


# cumulative true distance during the GPS-off test (real GPS logged in the background)
tg = gps[(gps.s >= TEST_START) & (gps.s <= TEST_END)]
cum, acc = [0.0], 0.0
for i in range(1, len(tg)):
    acc += haversine(tg.gps_lat.iloc[i - 1], tg.gps_lon.iloc[i - 1], tg.gps_lat.iloc[i], tg.gps_lon.iloc[i])
    cum.append(acc)
TEST_DIST_T, TEST_DIST_M = tg.s.to_numpy(), np.array(cum)


# ---------------- sections ----------------

def fade(t, dur, fin=0.5, fout=0.5):
    return min(1.0, t / fin if fin else 1.0, (dur - t) / fout if fout else 1.0)


def s1_cold_open(t, dur):
    img = Image.new("RGB", (W, H), (6, 8, 16))
    d = ImageDraw.Draw(img)
    a = ease((t - 1.5) / 1.2) * fade(t, dur, 0.01, 0.6)
    col = tuple(int(c * a) for c in WHITE)
    text_center(d, (W // 2, 470), "In tunnels, underpasses and jammed roads", 64, col)
    text_center(d, (W // 2, 560), "navigation goes blind.", 64, tuple(int(c * a) for c in ORANGE))
    b = ease((t - 6) / 1.0) * fade(t, dur, 0.01, 0.6)
    text_center(d, (W // 2, 700), "GPS SIGNAL LOST", 40, tuple(int(c * b) for c in (230, 80, 70)))
    text_center(d, (W // 2, 1020), "[ AI tunnel clip goes under this text ]", 22, (60, 64, 80), bold=False)
    return img


FACTS = [
    ("Nov 2025 · NH-59, Odisha", "A truck plunged into a gorge after its navigation app went offline in the dark Gazalbadi Ghat."),
    ("465 GPS spoofing reports", "Reported by aircraft near Amritsar and Jammu, Nov 2023 – Feb 2025 (Lok Sabha)."),
]


def s2_problem(t, dur):
    i = 0 if t < dur / 2 else 1
    lt = t - i * dur / 2
    a = fade(lt, dur / 2, 0.5, 0.4)
    img = BG.copy()
    d = ImageDraw.Draw(img)
    text_center(d, (W // 2, 200), "THE PROBLEM IS REAL", 34, tuple(int(c * a) for c in ORANGE))
    title, body = FACTS[i]
    text_center(d, (W // 2, 440), title, 76, tuple(int(c * a) for c in WHITE))
    yy = 560
    for line in wrap(body, 42, 1300, bold=False):
        text_center(d, (W // 2, yy), line, 42, tuple(int(c * a) for c in (210, 216, 240)), bold=False)
        yy += 60
    return img


def arrow_logo(d, cx, cy, s, fill):
    d.polygon([(cx, cy - s), (cx + s * 0.62, cy + s * 0.75), (cx, cy + s * 0.38), (cx - s * 0.62, cy + s * 0.75)], fill=fill)


def s3_meet(t, dur):
    a = fade(t, dur, 0.6, 0.5)
    img = BG.copy()
    d = ImageDraw.Draw(img)
    arrow_logo(d, W // 2, 330, 90 * (0.8 + 0.2 * ease(t / 1.0)), tuple(int(c * a) for c in WHITE))
    text_center(d, (W // 2, 520), "DHRUVA", 120, tuple(int(c * a) for c in WHITE))
    b = ease((t - 1.2) / 0.8) * a
    text_center(d, (W // 2, 660), "Keeps you on the right road when GPS is gone", 46, tuple(int(c * b) for c in (220, 226, 245)), bold=False)
    text_center(d, (W // 2, 740), "Only your phone · No extra hardware · Works offline", 40, tuple(int(c * b) for c in ORANGE))
    return img


demo_reader = Reader(DEMO)
TOUR_LABELS = [(0, "Clean, focused navigation"), (7, "Voice search · one-tap Petrol, Hospitals, ATMs"),
               (14, "Live speed, heading and GNSS status"), (19, "Map layers · light & dark"),
               (24, "Car · Two-wheeler · Walk routes"), (29, "9 languages")]


def s4_tour(t, dur):
    src = 5.0 + t * 2.0  # Dhruva_demo 0:05 -> 1:11 at 2x
    frame = demo_reader.at(src)
    img = Image.fromarray(cv2.resize(frame, (W, H)))
    label = [l for s, l in TOUR_LABELS if t >= s][-1]
    img = badge(img, label, 60, 960, 36, ORANGE, fade(t, dur, 0.4, 0.4))
    return img


drive_reader = Reader(DRIVE_VIDEO)


def s5_real_loss(t, dur):
    # a) 0-8 s: 1x from 38 s;  b) 8-31.5: sped through the loss;  c) freeze on the result
    if t < 8:
        src = 38 + t
    elif t < 31.5:
        src = 46 + (t - 8) * (LOSS_END + 0.8 - 46) / 23.5
    else:
        src = 130.0
    frame = drive_reader.at(src)
    in_loss = LOSS_START <= src <= LOSS_END + 0.3
    hl = None
    if 42 <= src <= 60:
        hl = (STATUS_LINE, ease((src - 44.3) / 0.5))
    if t >= 31.5:
        hl = (RESULT_LINE, ease((t - 32) / 0.6))
    img = phone_composite(frame, hl)
    img = badge(img, "REAL ROAD TEST · Thorghar Road", 900, 110, 30, NAVY, fade(t, dur, 0.4, 0.3), WHITE)
    if t < 31.5:
        if src < LOSS_START:
            img = caption_panel(img, "Driving with GPS", "The app follows the car normally, 10 times a second.", fade(t, 8, 0.4, 0.3))
        else:
            img = caption_panel(img, "GPS signal lost", "DHRUVA keeps tracking with the phone's own sensors, AI-assisted speed and road-aware map matching.",
                                ease((src - LOSS_START) / 0.8))
        if in_loss:
            secs = min(LOSS.bo_duration_s, src - LOSS_START)
            metres = LOSS.bo_true_path_m * secs / LOSS.bo_duration_s
            img = badge(img, f"Without GPS: {secs:4.0f} s", 936, 640, 40, ORANGE)
            img = badge(img, f"Distance: {metres:4.0f} m", 936, 730, 40, GREEN)
            if src > LOSS_START + 20:
                img = badge(img, "Blue circle = honest uncertainty", 936, 820, 30, NAVY,
                            ease((src - LOSS_START - 20) / 1.0))
    else:
        lt = t - 31.5
        img = caption_panel(img, "GPS is back — how far off were we?", "The app scores itself against the first real GPS fix.", ease(lt / 0.6), y=260)
        img = big_stat(img, f"{LOSS.bo_duration_s:.0f} s · {LOSS.bo_true_path_m:.0f} m without GPS",
                       f"arrived just {LOSS.bo_error_m:.0f} m off  ·  {LOSS.bo_drift_pct:.1f}% drift", ease((lt - 1.0) / 0.7) * fade(t, dur, 0.1, 0.4))
    return img


def s6_test(t, dur):
    if t < 3:
        img = BG.copy()
        a = fade(t, 3, 0.4, 0.4)
        d = ImageDraw.Draw(img)
        text_center(d, (W // 2, 440), "Now we switch GPS off on purpose", 64, tuple(int(c * a) for c in WHITE))
        text_center(d, (W // 2, 540), "…while the real GPS keeps being recorded as ground truth", 40, tuple(int(c * a) for c in (210, 216, 240)), bold=False)
        return img
    lt = t - 3
    if lt < 18:
        src = TEST_START - 1.5 + lt * (TEST_END + 1.0 - (TEST_START - 1.5)) / 18
    else:
        src = 183.0
    frame = drive_reader.at(src)
    hl = None
    if src < TEST_START + 12:
        hl = (STATUS_LINE, ease((src - TEST_START) / 0.5))
    if lt >= 18:
        hl = (RESULT_LINE, ease((lt - 18.2) / 0.5))
    img = phone_composite(frame, hl)
    img = badge(img, "CONTROLLED GPS-OFF TEST", 900, 110, 30, NAVY, fade(lt, dur - 3, 0.3, 0.3))
    if lt < 18:
        img = caption_panel(img, "GPS ignored on purpose", "The app is not allowed to use GPS for 60 seconds. Real GPS is still logged to score it.", ease(lt / 0.6))
        if TEST_START <= src <= TEST_END:
            secs = src - TEST_START
            metres = float(np.interp(src, TEST_DIST_T, TEST_DIST_M))
            img = badge(img, f"Without GPS: {secs:4.0f} s", 936, 640, 40, ORANGE)
            img = badge(img, f"Distance: {metres:4.0f} m", 936, 730, 40, GREEN)
    else:
        img = big_stat(img, f"{TEST.bo_duration_s:.0f} s · {TEST.bo_true_path_m:.0f} m without GPS",
                       f"only {TEST.bo_error_m:.0f} m off  ·  {TEST.bo_drift_pct:.1f}% drift", ease((lt - 18.3) / 0.5) * fade(t, dur, 0.1, 0.4))
    return img


# proof map geometry (metres, then fitted into a panel)
def xy(lat, lon, lat0, lon0):
    return ((lon - lon0) * math.pi / 180 * 6371000 * math.cos(math.radians(lat0)), (lat - lat0) * math.pi / 180 * 6371000)


LAT0, LON0 = gps.gps_lat.iloc[0], gps.gps_lon.iloc[0]
ALL = np.array([xy(a, b, LAT0, LON0) for a, b in zip(gps.gps_lat, gps.gps_lon)])
ticks = df[df.type == "tick"].dropna(subset=["app_lat"])
EST_TEST = np.array([xy(a, b, LAT0, LON0) for a, b in zip(*ticks[(ticks.s >= TEST_START) & (ticks.s <= TEST_END)][["app_lat", "app_lon"]].T.values)])
TRUE_TEST = np.array([xy(a, b, LAT0, LON0) for a, b in zip(tg.gps_lat, tg.gps_lon)])
EST_LOSS = np.array([xy(a, b, LAT0, LON0) for a, b in zip(*ticks[(ticks.s >= LOSS_START) & (ticks.s <= LOSS_END)][["app_lat", "app_lon"]].T.values)])
mn, mx = ALL.min(0), ALL.max(0)
PY0, PH = 70, 940
SCALE = PH / max(mx[1] - mn[1], (mx[0] - mn[0]) * 1.0)
PX0 = 1380 - (mx[0] - mn[0]) * SCALE / 2  # centred in the right-hand area


def to_px(p):
    return (PX0 + (p[0] - mn[0]) * SCALE, PY0 + PH - (p[1] - mn[1]) * SCALE)


def poly(d, pts, frac, color, width, dash=False):
    n = max(2, int(len(pts) * frac))
    px = [to_px(p) for p in pts[:n]]
    if dash:
        for i in range(0, len(px) - 1, 2):
            d.line([px[i], px[i + 1]], fill=color, width=width)
    else:
        d.line(px, fill=color, width=width, joint="curve")


def s7_map(t, dur):
    img = Image.new("RGB", (W, H), (246, 247, 251))
    d = ImageDraw.Draw(img)
    a = fade(t, dur, 0.4, 0.4)
    d.line([to_px(p) for p in ALL], fill=(205, 207, 215), width=26, joint="curve")
    k = ease((t - 0.5) / 3.0)
    poly(d, TRUE_TEST, k, NAVY, 18)
    e = ease((t - 3.5) / 6.0)
    poly(d, EST_TEST, e, ORANGE, 8, dash=True)
    poly(d, EST_LOSS, e, ORANGE, 8, dash=True)
    d.text((80, 120), "Where DHRUVA thought", font=font(52), fill=NAVY)
    d.text((80, 186), "the car was — with no GPS", font=font(52), fill=NAVY)
    d.rectangle([80, 300, 150, 312], fill=NAVY)
    d.text((170, 306), "Real path (GPS logged,", font=font(32, False), fill=(40, 40, 60), anchor="lm")
    d.text((170, 346), "app not allowed to use it)", font=font(32, False), fill=(40, 40, 60), anchor="lm")
    for i in range(0, 70, 20):
        d.rectangle([80 + i, 410, 92 + i, 422], fill=ORANGE)
    d.text((170, 416), "DHRUVA's estimate", font=font(32, False), fill=(40, 40, 60), anchor="lm")
    if t > 9.8:
        b = ease((t - 9.8) / 0.6)
        img = badge(img, f"GPS-off test: {TEST.bo_error_m:.0f} m off after {TEST.bo_true_path_m:.0f} m", 80, 560, 34, ORANGE, b)
        img = badge(img, f"Real GPS loss: {LOSS.bo_error_m:.0f} m off after {LOSS.bo_true_path_m:.0f} m", 80, 650, 34, GREEN, b)
    if a < 1:
        img = Image.blend(Image.new("RGB", (W, H), (0, 0, 0)), img, a)
    return img


arch = Image.open(ARCH).convert("RGB")
AW, AH = arch.size
ARCH_SHOTS = [  # (start s, frac box, caption)
    (0.0, (0.0, 0.0, 1.0, 1.0), "Everything runs on the phone"),
    (3.0, (0.01, 0.24, 0.27, 0.71), "Phone sensors: accelerometer, gyroscope, magnetometer, GNSS"),
    (7.0, (0.28, 0.24, 0.72, 0.71), "Engine at 10 Hz: heading fusion · AI-assisted speed · UKF · road-aware map matching"),
    (12.0, (0.73, 0.24, 0.99, 0.71), "What the driver gets: live position, confidence, voice in 9 languages, works offline"),
    (16.0, (0.01, 0.72, 0.99, 0.98), "Record · test · retrain: every drive makes it more accurate"),
]


def s8_arch(t, dur):
    idx = max(i for i, (s, _, _) in enumerate(ARCH_SHOTS) if t >= s)
    s0, box, cap = ARCH_SHOTS[idx]
    prev = ARCH_SHOTS[idx - 1][1] if idx > 0 else box
    k = ease((t - s0) / 1.0)
    b = [p + (q - p) * k for p, q in zip(prev, box)]
    x0, y0, x1, y1 = b[0] * AW, b[1] * AH, b[2] * AW, b[3] * AH
    # keep 16:9 around the box
    cx, cy, bw, bh = (x0 + x1) / 2, (y0 + y1) / 2, x1 - x0, y1 - y0
    if bw / bh > 16 / 9:
        bh = bw * 9 / 16
    else:
        bw = bh * 16 / 9
    crop = arch.crop((int(cx - bw / 2), int(cy - bh / 2), int(cx + bw / 2), int(cy + bh / 2)))
    img = Image.new("RGB", (W, H), WHITE)
    img.paste(crop.resize((W, H - 120), Image.LANCZOS), (0, 0))
    img = badge(img, "HOW IT WORKS", 40, 30, 28, NAVY, fade(t, dur, 0.3, 0.3))
    d = ImageDraw.Draw(img)
    d.rectangle([0, H - 120, W, H], fill=NAVY)
    d.text((W // 2, H - 60), cap, font=font(38), fill=WHITE, anchor="mm")
    a = fade(t, dur, 0.4, 0.4)
    if a < 1:
        img = Image.blend(Image.new("RGB", (W, H), (0, 0, 0)), img, a)
    return img


RESULTS = [
    ("Tested on 27 real car & bike drives", "since our final build · 35 GPS losses · 45 min without GPS"),
    ("Real GPS losses: median 9.9% drift", "problem-statement target: under 10%"),
    ("This drive: 0.3% and 2.9%", "best case 2 m off after 645 m"),
]


def s9_results(t, dur):
    img = BG.copy()
    d = ImageDraw.Draw(img)
    text_center(d, (W // 2, 170), "MEASURED ON REAL ROADS", 36, ORANGE)
    for i, (big, small) in enumerate(RESULTS):
        a = ease((t - 0.4 - i * 1.1) / 0.6) * fade(t, dur, 0.01, 0.5)
        y = 330 + i * 210
        text_center(d, (W // 2, y), big, 64, tuple(int(c * a) for c in WHITE))
        text_center(d, (W // 2, y + 70), small, 34, tuple(int(c * a) for c in (200, 208, 236)), bold=False)
    return img


def s10_close(t, dur):
    a = fade(t, dur, 0.5, 0.8)
    img = BG.copy()
    d = ImageDraw.Draw(img)
    arrow_logo(d, W // 2, 330, 80, tuple(int(c * a) for c in WHITE))
    text_center(d, (W // 2, 500), "DHRUVA", 110, tuple(int(c * a) for c in WHITE))
    text_center(d, (W // 2, 610), "Navigation Beyond Connectivity", 46, tuple(int(c * a) for c in ORANGE))
    text_center(d, (W // 2, 760), "Team Slothdevs  ·  SIH 2026  ·  PS SIH26168", 34, tuple(int(c * a) for c in (200, 208, 236)), bold=False)
    return img


SECTIONS = [(12, s1_cold_open), (12, s2_problem), (8, s3_meet), (33, s4_tour), (40, s5_real_loss),
            (25, s6_test), (15, s7_map), (20, s8_arch), (10, s9_results), (5, s10_close)]


def main():
    total = sum(d for d, _ in SECTIONS)
    cmd = [imageio_ffmpeg.get_ffmpeg_exe(), "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}",
           "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "18", "-preset", "medium",
           "-movflags", "+faststart", str(OUT)]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    n = 0
    for dur, fn in SECTIONS:
        for i in range(int(dur * FPS)):
            img = fn(i / FPS, dur)
            proc.stdin.write(np.asarray(img.convert("RGB"), dtype=np.uint8).tobytes())
            n += 1
        print(f"  {fn.__name__:<14} done ({n / FPS:6.1f} s of {total} s)", flush=True)
    proc.stdin.close()
    proc.wait()
    print("saved", OUT)


if __name__ == "__main__":
    main()
