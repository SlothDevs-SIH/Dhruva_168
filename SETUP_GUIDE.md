# DHRUVA — Setup Guide

Two parts: **testers** (install the app, record drives) and **developers**
(build the app, upload setup).

---

## Part 1 — Testers

### 1. Get the app
Get **`DHRUVA_final.apk`** from the team (WhatsApp *Document* or a Drive
link). Only use the APK the team sends: it is the build that uploads your
drives to the team Drive. An APK built by someone else from GitHub will
**not** upload anything.

### 2. Install
1. Open the APK file on your phone → **Install**.
2. If Android blocks it: tap **Settings** → allow **Install unknown apps**
   for WhatsApp / Files → go back → **Install**.
3. If it says **"App not installed"**: an old DHRUVA is signed differently.
   Uninstall it first, then install again. (Uninstalling deletes any
   recordings that were never uploaded — if you have some, first copy the
   folder `Android/data/com.dhruvaapp.kt/files/drives/` with a file manager.)
4. Open DHRUVA and allow:
   - **Location → While using the app**, with **Precise** ON
   - **Notifications**

### 3. Before a drive
- Mount the phone firmly (holder, not loose), plug in a charger.
- Turn on **Location/GPS** and **mobile data**.
- Wait until the card shows **GNSS · ±5m** (or similar).
- Indoors next to a laptop the direction arrow looks **faded** — normal: the
  compass is disturbed there. It turns solid once you start moving.

### 4. Record
1. Tap **⏺ Rec** on the top card.
2. Name the test: **yourname_route**, e.g. `shreyas_baner_bike`.
3. Options:
   - **Also record the screen (proof video)** — keep ticked.
   - **Automatic GPS-off tests** — keep ticked for test drives (the app
     ignores GPS for 60 s every few minutes to test itself). Untick for a
     normal ride.
4. **Start** → on "Share your screen with DHRUVA?" choose
   **Share entire screen** (not "one app") → **Share screen**.
5. You'll see a red timer at the top and **● REC 0:05** under the card.

### 5. While driving
- Drive normally for 15–30 minutes. Don't touch the phone; keep DHRUVA open.
- During an automatic test the card shows, in orange,
  **GPS TEST · GPS ignored on purpose · 42s left** — speed and position
  are *estimated* then. This is expected, not a bug.
- After each test / each real tunnel a message shows the result, e.g.
  "GPS test 1: 12.4% drift".

### 6. Stop
- Park, tap **■ Stop**.
- The CSV and the video upload to the **team Drive automatically** — no
  sign-in. A notification says **"Uploaded to Google Drive"** for each file.
- No signal? They upload by themselves later; just open DHRUVA once when
  you're online. Don't uninstall until both notifications appear.
- Each drive is ~10 MB per minute of video — use Wi-Fi if data is limited.

### 7. If the app crashes
- It shows **"DHRUVA closed unexpectedly"** → tap **Share report** → send it
  to the team on WhatsApp. It contains exactly what went wrong.
- After two crashes in a row it opens a simple report screen instead of the
  map. Share the report, then tap **Try opening DHRUVA again**.

### Quick troubleshooting
| Problem | Fix |
|---|---|
| "App not installed" | Uninstall old DHRUVA, install again |
| No video uploaded | You chose "Share one app" — choose **Share entire screen** |
| "Saved … nothing was uploaded" | You have a build without team upload — install the team APK |
| Speed looks stuck during a drive | Check for the orange **GPS TEST** line — that's the self-test |
| Arrow faded / pointing wrong indoors | Compass disturbed — normal; fixes itself once moving |

---

## Part 2 — Developers

### Build
Requirements: Android Studio (JDK 17), Android SDK 35.
```
cd dhruva-kotlin
gradlew assembleDebug          # APK: app/build/outputs/apk/debug/app-debug.apk
gradlew testDebugUnitTest      # unit tests (155)
```
Install on a phone with USB debugging: `adb install -r app/build/outputs/apk/debug/app-debug.apk`

### Drive upload (team owner only)
Uploads go through a Google Apps Script that runs as the Drive owner —
testers need no account access. Setup: `tools/drive_upload/README.md`.

The script URL and token live **only** in `dhruva-kotlin/local.properties`
(gitignored — never commit them):
```
DRIVE_UPLOAD_URL=https://script.google.com/macros/s/…/exec
DRIVE_UPLOAD_TOKEN=…
```
A build without them records normally but never uploads (files stay on the
phone and upload once a team build is installed). So: build the tester APK
on the machine that has these lines, and share that APK.

Revoke access: change `UPLOAD_TOKEN` in the Apps Script project settings,
update `local.properties`, rebuild, re-share the APK.

### Where the data goes
| File | Drive folder |
|---|---|
| `<name>.csv` — 10 Hz sensors, GPS, app output, blackout results | DATA_CSV |
| `<name>.mp4` — screen recording | video folder |

On the phone: `Android/data/com.dhruvaapp.kt/files/drives/`.

### Analysing a drive
```
cd ml
.venv\Scripts\python replay_drive.py path\to\drive.csv          # speed model vs GPS
.venv\Scripts\python replay_drive.py path\to\drive.csv --level  # with levelled inputs
```
CSV row types: `tick` (10 Hz), `gps` (every fix, logged even when ignored),
`blackout` (a simulated GPS-off test result), `outage` (a real GPS loss
result).
