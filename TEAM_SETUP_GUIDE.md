# DHRUVA — Team Setup Guide

One file, everything a teammate needs to install to get this repo running
on their own machine — what to download through a browser/installer, what
to install from a terminal, and the exact versions this project was built
and verified against (mismatched versions, especially the Android NDK, are
the most common way this breaks).

Two independent pieces live in this repo:
- **`app/`** — the React Native Android app. This is what you need for the
  live demo. **Most people only need this section.**
- **`ml/`** — the Python training pipeline that produced the trained speed
  model. The trained model (`ml/speed_model.tflite`) is already committed
  and bundled into the app — you do **not** need Python or anything in
  `ml/` just to run or demo the app. Only set this up if you're retraining
  the model.

---

## TL;DR (fastest path to a running app)

1. Install: Git, Node.js ≥22.11, a JDK 17, Android Studio (with SDK/NDK/CMake
   per §1 below).
2. `git clone https://github.com/SlothDevs-SIH/Dhruva_168.git && cd Dhruva_168/app && npm install`
3. Plug in an Android phone (USB debugging on), confirm with `adb devices`.
4. `cd android && ./gradlew assembleRelease` then
   `adb install -r app/build/outputs/apk/release/app-release.apk`.

Everything below explains each step and the gotchas already solved in this
codebase — read on if step 4 doesn't just work.

---

## 1. Install these first (one-time, via browser/installer)

| Tool | Version | Where |
|---|---|---|
| Git | any recent | https://git-scm.com |
| Git LFS | any recent | https://git-lfs.com (only needed if you'll pull the external IO-VNBD dataset — see §6) |
| Node.js | **≥ 22.11.0** (built/tested on v24.12.0) | https://nodejs.org |
| JDK | **Temurin 17** (built/tested on 17.0.17) | https://adoptium.net — pick "Temurin 17 (LTS)" |
| Android Studio | latest | https://developer.android.com/studio |
| Python | **3.12.x specifically** — only if touching `ml/` | https://www.python.org/downloads |

**Why Python 3.12 specifically:** TensorFlow does not support Python 3.14
as of when this was built. Don't install the newest Python if you're
setting up `ml/` — get 3.12.

**Why JDK 17 specifically:** this project's Gradle wrapper is Gradle 9.4.1,
which needs a JDK in that range; 17 is what was actually used to build
every APK produced so far.

After installing Android Studio, open it once and use **Settings → SDK
Manager** (or the SDK Manager on the welcome screen) to install these
exact components — the versions matter, they're hardcoded in
`app/android/build.gradle`:

- **SDK Platforms** tab: Android 16 / API **37** (compileSdk), plus Android
  API 36 if the manager pulls it in as a dependency
- **SDK Tools** tab (check "Show Package Details" to see exact versions):
  - Android SDK Build-Tools **37.0.0**
  - NDK (Side by side) **27.1.12297006** — a different NDK version will
    cause native build failures for the MapLibre/TFLite native modules
  - CMake **3.22.1**
  - Android SDK Platform-Tools (this is what gives you `adb`)

## 2. Environment variables

**Windows:**
- `ANDROID_HOME` = `%LOCALAPPDATA%\Android\Sdk` (Android Studio's default install location)
- `JAVA_HOME` = your Temurin 17 path, e.g. `C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot`
- Add to `PATH`: `%ANDROID_HOME%\platform-tools`

**macOS/Linux:** same three variables, set in `~/.zshrc`/`~/.bashrc`
instead — see React Native's own [environment setup
guide](https://reactnative.dev/docs/set-up-your-environment) if unsure of
the exact paths on your OS. Note: **this project has only been built and
tested on Android, on Windows** — the `ios/` folder exists (default RN
template) but has not been exercised at all this cycle. If you're on a Mac
and want to try iOS, you're the first — expect to debug it fresh.

Verify before moving on:
```
java -version      # should print 17.x
node -v             # should print >= 22.11
adb --version       # should print something, not "command not found"
```

## 3. Clone and install

```
git clone https://github.com/SlothDevs-SIH/Dhruva_168.git
cd Dhruva_168/app
npm install
```

`npm install` runs `patch-package` automatically via its `postinstall`
hook — this applies a required fix to `react-native-sensors` (see
`app/patches/`, fixes a `jcenter()`-removal Gradle failure plus missing ABI
filters). You don't need to do anything extra for this; just don't
interrupt `npm install` partway through.

## 4. Connect a phone and run

- On the phone: Settings → About phone → tap "Build number" 7 times to
  unlock Developer Options → enable **USB debugging**.
- Connect via USB, accept the "Allow USB debugging" prompt on the phone.
- Confirm it's detected: `adb devices` — should list the device as
  `device`, not `unauthorized` or empty.

**Debug build** (needs Metro + laptop connected the whole time):
```
npx react-native run-android
```

**Release build** (standalone — what's actually used for the live demo,
doesn't need Metro or the laptop connected once installed):
```
cd android
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```
(Windows Git Bash: `./gradlew` works as-is. Windows PowerShell/cmd: use
`.\gradlew.bat` instead.)

First build takes several minutes (native C++ compile across 4 CPU
architectures). Rebuilding after a JS/TS-only change is much faster
(~1-3 min) since the native code is cached and only the JS bundle gets
redone.

## 5. Known gotchas already solved in this codebase — don't "fix" these again

- **Gradle memory**: `app/android/gradle.properties` caps
  `org.gradle.workers.max=2`. On a machine with limited free RAM, higher
  worker counts alongside anything else running can silently OOM-kill the
  build (exit code 4, no error text at all). If you hit this, close other
  heavy apps rather than raising the worker count.
- **Map style**: `App.tsx`'s `MAP_STYLE_URL` deliberately points at
  OpenFreeMap, not MapLibre's own demo style. Using the demo style crashes
  `OfflineManager.createPack()` on a confirmed open upstream bug
  (maplibre-native#4403). Don't switch this back.
- **Speed model loading**: `src/fusion/speedModel.ts` loads the `.tflite`
  model from an embedded base64 constant
  (`src/assets/speedModelData.ts`), not via `require(...)`. The more
  "normal"-looking `require()` approach silently breaks in **release**
  builds only (works fine in debug, which is why it's an easy trap) — see
  that file's header comment for the full root cause. Don't refactor this
  back to `require()`.
- **Fusion filter**: `src/fusion/unscentedKalmanFilter.ts`
  (`UnscentedFusionFilter`) is the current, correct filter. If you see any
  reference to a `kalmanFilter.ts` or `SimpleFusionFilter` anywhere
  (old comments, old branches), that file was deleted — it had a real bug
  that crashed the app after a few minutes of runtime. See that file's
  header comment for the full story.

## 6. ML pipeline (optional — only if retraining the speed model)

The trained model (`ml/speed_model.tflite`) is already committed. Skip
this whole section unless you're changing the model itself.

```
cd ml
py -3.12 -m venv .venv
.venv\Scripts\activate        # macOS/Linux: source .venv/bin/activate
pip install -r requirements.txt
```

The raw IO-VNBD dataset is **not** in this repo (too large) — it lives in
its own upstream repo and needs a sparse `git lfs pull`. See `ml/README.md`
for the exact clone command and directory layout it expects
(`IOVNBD_ROOT` environment variable).

## 7. Where to read more

- `DHRUVA_PROJECT_CONTEXT.md` — the full architecture (5-stage pipeline),
  including what's fully built vs. scoped out of this prototype.
- `PROTOTYPE_PLAN.md` — the day-by-day build plan and what got built when.
- `app/src/fusion/README.md` — the sensor fusion module specifically
  (orientation filter + UKF), including every bug found and fixed on-device.
- `ml/README.md` — the ML pipeline, dataset schema, and training details.
