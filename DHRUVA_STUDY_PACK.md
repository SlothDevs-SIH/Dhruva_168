# DHRUVA Study Pack — for the GDG/GDC App Dev Interview

Built 2026-10-26 by reading the real code in `dhruva-kotlin/`, not from project documents. Where this disagrees with `App_Dev_Interview_Prep_QA.docx` (which was written *without* reading the code — see its own line 7), the code wins. Read this once, then explain it in your own words — don't memorize it.

---

## 1. One-page architecture overview

DHRUVA has no backend and no Activity-owned sensor code. Everything that has to keep running when the screen is off lives in one foreground `Service`.

```
Sensors (Accel/Gyro/Mag/Gravity/RotationVector) ─┐
GPS (FusedLocationProviderClient)               ─┼─► TrackingService (10 Hz loop)
                                                  │     ├─ OrientationFilter   → heading (deg)
                                                  │     ├─ SpeedModel (TFLite) → speed (km/h), only used
                                                  │     │                        once de-biased & blended
                                                  │     ├─ UnscentedFusionFilter (UKF) → fused (x, y, v, b)
                                                  │     └─ exposes StateFlow<DhruvaFusionState>
                                                  │
                                                  ▼
                                          MainActivity observes TrackingService.state directly
                                          (NOT through MainViewModel — see the correction below)
                                                  │
                                                  ├─ computeDisplayLatLon(): HmmMapMatcher (free-roam) or
                                                  │   snapToRoute() (active route) decides what to draw,
                                                  │   and — this is the part people miss — calls back
                                                  │   into TrackingService.applyRoadConstraint() to pull
                                                  │   the *filter's own estimate* sideways onto the road.
                                                  │   The display layer feeds the fusion layer; it's a loop,
                                                  │   not a one-way pipeline.
                                                  │
                                                  ├─ VoiceGuidance: speaks turns off the same fused position
                                                  ├─ Routing.kt: TomTom (primary, keyed) + Nominatim/Overpass/
                                                  │   Photon (free fallbacks) for search; TomTom only for routing
                                                  └─ renders the map, driver card, route sheet (MapLibre + XML views)

MainViewModel (separate, small): only theme / language / map-mode / traffic / online-status,
backed by PrefsRepository (DataStore). It does not see fusion state at all.
```

**The one sentence that matters for "walk me through the architecture":** position comes from a Service that never stops, not an Activity; the UI reads it, decides what to draw, and occasionally writes back into it (road constraints) — it's a loop, and the loop is why the system can show *and* correct a dead-reckoned position without GPS.

---

## 2. File-by-file guide

### `MainActivity.kt` (2016 lines — see §4, this is the #1 weak spot)
Owns the map (MapLibre), search bar + voice search (Android's built-in `RecognizerIntent`, no `RECORD_AUDIO` needed), the Google-Maps-style route preview (mode chips: Car/Two-wheeler/Walk, each fetching its own TomTom route in parallel), the driver card, drive-recording UI, drawer/theme/language, and `computeDisplayLatLon()` — the function that decides what dot to draw and feeds road constraints back to the Service.
**Key functions:** `onCreate`, `computeDisplayLatLon`, `enterRoutePreview`, `observeState`, `renderDriverCard`, `applyThemeColors`.
**Ask-me-about-it:** "Why does `computeDisplayLatLon` call `trackingService.applyRoadConstraint()` — isn't that the UI changing the filter?" (Yes, deliberately — see §1.)

### `MainViewModel.kt` (110 lines)
Holds **only** `isDarkMode`, `mapViewMode`, `showTraffic`, `isOnline`, `languageCode` — survives rotation, backed by `PrefsRepository`. Does **not** hold position/speed/heading; that's `TrackingService.state`, observed by `MainActivity` directly via the service binder.
**Ask-me-about-it:** "Why doesn't MainViewModel hold the tracking state?" (Tracking has to survive the Activity being destroyed entirely — backgrounded, killed — a ViewModel doesn't; a Service does.)

### `TrackingService.kt` (1253 lines)
A foreground `Service` implementing `SensorEventListener`, running a 10 Hz tick loop (`tick()` → `tickFusion()`). This is where almost every real bug in the project was found and fixed — read the comments, they're a bug log: cached stale GPS bearing pointing the arrow backward at launch, a double-started tick loop racing on the same buffer (crash), network-position fixes misread as live GPS after a tunnel, heading frozen on gyro-less hardware, dead-reckoned position snapping onto the wrong parallel road. Also owns the **drive recorder** and **automatic simulated-GPS-blackout self-test** (records a real drive, blacks out GPS for 60 s windows while moving, scores the result) — this is how the honest drift numbers in §4 of the master doc were produced.
**Ask-me-about-it:** "What happens in `tickFusion()` when GPS is live vs. lost?" (Live: GPS speed/position feed the UKF directly. Lost: a *blend* of held GPS speed and a de-biased speed-model estimate feeds the UKF — see `blendedOutageSpeedMs`, and see the Q27 correction below, this is not what the pitch deck implies.)

### `LocationRepository.kt` (166 lines)
Wraps `FusedLocationProviderClient`: one fresh-fix attempt (high accuracy, falling back to balanced), continuous `requestLocationUpdates`, and a 4 s watchdog that restarts both if fixes go stale. Flags a fix's speed/bearing as unusable if it's older than 3 s (a real bug: a cached fix's stale bearing became "the GPS course" at app start).

### `fusion/UnscentedKalmanFilter.kt` (374 lines)
The actual Unscented Kalman Filter. State `[x, y, v, b]` — `b` is **not** a classical IMU bias, it's the trained speed model's own systematic offset. `alpha=1` (not the usual `1e-3`, which blows up for a 4-state filter). Hard covariance floor (`P ≥ 7.0`) after every GPS update so the filter never gets so confident it stops listening to GPS — this was a real production crash (2026-09-07) before the floor existed. `resetPosition()` keeps the bias; a separate `setPosition()` (newer) moves the anchor without zeroing velocity (resetting velocity made speed visibly dip at every GPS loss).
**Ask-me-about-it:** "Why unscented, not extended?" (No hand-derived Jacobians, and it handles large uncertainty growth during long outages better.)

### `fusion/OrientationFilter.kt` (218 lines)
Tilt-compensated compass — a line-for-line port of Android's own `SensorManager.getRotationMatrix`/`getOrientation` math, **not Madgwick** (a Madgwick object exists as genuinely dead code in the old TypeScript source this was ported from; it was never read). Two more functions live here now that aren't in the simple "compass filter" story: `azimuthFromRotationMatrix` (prefers Android's own `TYPE_ROTATION_VECTOR` sensor fusion, screen-rotation-aware — a real bug: landscape mode read the wrong phone edge as "up") and `verticalYawRateRadS` (projects the gyro onto gravity so a phone mounted upright in a car still integrates yaw correctly, not just a phone lying flat).

### `tracking/SpeedModel.kt` (160 lines)
Wraps a TFLite `Interpreter`, 10-second window (100 samples at 10 Hz — **not** 2 seconds; a shorter window was tried and reverted after real measurement showed 10 s was slightly better). **CPU only** — NNAPI/GPU delegates were tried and removed after a real tester's phone crashed natively on the LSTM graph (uncatchable by Kotlin `try/catch`). See the Q27 correction: this model's raw output does not transfer well to real phones.

### `navigation/HmmMapMatcher.kt` (327 lines)
Real Hidden Markov Model map matching with Viterbi decoding — online/streaming-scoped (single-step propagation, not full offline backpointer Viterbi, because there's no local routable road graph to path-search over). Now scores candidates by **road class** (a dead-reckoned position was snapping onto service lanes beside a highway) and **heading agreement** (a road at right angles to travel direction probably isn't the road you're on), on top of the original Gaussian-distance emission probability.
**Ask-me-about-it:** "What's the actual difference between this and `snapToRoute`?" (This picks among *multiple candidate roads* with no known destination — free-roam. `snapToRoute`, in `Routing.kt`, snaps onto one *already-known* route polyline. Different problems.)

### `navigation/Routing.kt` (929 lines)
**This file has changed the most since any earlier description of the project, and it's where most of the Q&A corrections below come from.** Destination search is now Google-Maps-style: TomTom typeahead (keyed, primary) → Photon (free, OSM) → Nominatim (free, last resort). Routing is **TomTom's `calculateRoute` API** with a real `travelMode` parameter (car/motorcycle/pedestrian) — OSRM is gone from the live path entirely, only the offline straight-line fallback remains if TomTom fails. `RouteStep`/`tomTomManeuverToStepType` translate TomTom's maneuver codes into what `VoiceGuidance` speaks.
**Ask-me-about-it:** see Q24 correction — this is the single biggest thing the old Q&A doc gets wrong.

### `voice/VoiceGuidance.kt` (257 lines)
`TextToSpeech` driven by `TrackingService`'s fused position, not a fresh GPS read — the actual point of the feature: guidance can't stall in a tunnel because the position feeding it doesn't either. Now does advance warnings (80–300 m out) and imminent warnings (≤50 m), plus a `ManeuverGuidance` model that feeds a visual turn-arrow banner, not just speech. Supports 8 Indian-language TTS locales plus English.

### `data/PrefsRepository.kt` (48 lines)
DataStore (not SharedPreferences, not Room) for dark mode, language, map mode, traffic toggle — four keys, four getters, four setters. The RN predecessor app had none of this (reset every restart); this is a real improvement, not a port.

### `tracking/DriveUpload.kt` (258 lines)
Resumable chunked upload (Google Drive's resumable protocol, 8 MiB chunks) of drive recordings to the team's Drive via a Google Apps Script acting as a one-file-upload proxy — no Google account on the phone. Backed by `WorkManager` (survives app kill, retries with backoff, resumes a half-sent file by asking Drive how many bytes it already has). URL/token come from `BuildConfig`, sourced from `local.properties`, which **is** gitignored — this part of Q7's claim is accurate.

### `CrashReport.kt` (119 lines)
Built after a real incident (a tester's phone crashed on every launch with nothing to debug from but a screen recording). Writes Java stack traces to a file before the app dies; for native crashes, reads Android's own `ApplicationExitInfo` (API 30+). Two crashed launches in a row boot into a safe-mode crash-report screen instead of starting tracking again.

---

## 3. Verifying the 50 Q&A answers against the code

Legend: ✅ accurate as written · ⚠️ accurate but missing something the code shows · ❌ wrong, corrected below.

**A. Core concepts (1–10):** all ✅. Generic enough that they don't depend on DHRUVA specifics the doc couldn't see.

**B. Android & Kotlin (11–20):**
- 12 (ViewModel) ⚠️ — "DHRUVA has MainViewModel for this" undersells it: MainViewModel holds *only* UI prefs. Fusion/position state lives in `TrackingService`'s own `StateFlow`, read directly by `MainActivity`. Say both, or an interviewer who's seen the code will catch the gap.
- 17 (RecyclerView) ✅ — `SearchResultsAdapter` still exists and is still used.
- 18 (XML vs Compose) ✅ — DHRUVA is still XML views; Compose is only in the separate Quiz App.
- 20 (DataStore/Room) ✅ for DHRUVA (DataStore only, no Room in this app — Room is in the Quiz App).
- Rest (11, 13–16, 19) ✅.

**C. DHRUVA (21–33) — most of the real corrections are here:**
- 21 (30-second pitch) ✅, use it, it's accurate.
- 22 (why no backend) ⚠️ — true, but say "no backend we host" — TomTom is now a real, keyed, paid-tier-capable third party doing a lot of the work (see 24).
- 23 (RN → Kotlin, hardware acceleration) ⚠️ — the *reasoning* was real at the time, but the NNAPI/GPU delegate work this justified was **since removed** (a tester's phone crashed natively on the LSTM graph; it's CPU-only now). Say "we tried it, a real crash on a real device outweighed the gain the model is tiny" — more honest and a better story than claiming an active benefit.
- 24 (APIs and keys) ❌ **— the most important correction in this document.** The real picture: TomTom (`TOMTOM_API_KEY`) is now the *primary* search, nearby-places, and routing provider — fuzzy typeahead, nearby POI search, and `calculateRoute` with per-mode (`car`/`motorcycle`/`pedestrian`) directions, all require the key. Nominatim, Overpass, and Photon are free OSM-based *fallbacks*, used only if TomTom fails or (for Nominatim) as a last resort. So: yes, the app's search/routing absolutely needs an API key now, and "the whole app works offline" is even less true than before — it's not just "search and routing aren't offline," it's "search and routing depend on a specific commercial provider with a key."
- 25, 26, 28 ✅, with one addition to 26: heading now prefers Android's own `TYPE_ROTATION_VECTOR` sensor fusion over the raw tilt-compensated compass when available (steadier in the hand); the compass math is the fallback, not the only path.
- 27 (CNN-LSTM) ❌ — the clean "train a model, feed it to the UKF" story is not what runs during an actual outage. Real finding (2026-09-27, a real test drive): the model reads a near-constant ~31 km/h regardless of real speed 38–55 km/h (correlation −0.26) — it does not transfer from the training dataset's phones to this team's phones. Production code works around this: during an outage, speed fed to the filter is `blendedOutageSpeedMs()` — half the **held GPS speed** (an average of the last reading and the last 30 s), half the model's output **with a learned per-phone offset removed**, and the model only participates at all once that offset has been learned over 60+ seconds of real GPS-confirmed driving. Say this, not the clean version — it's a better, more honest answer and shows you understand the actual failure mode, not just the textbook pipeline.
- 29 (testing) ⚠️ — the live count as of 2026-10-26 is **160 JUnit + 17 instrumented = 177**, not whatever number is in `TEST_PLAN.md` (verify it's current before the interview — a lot of test classes were added since that doc was last touched: `RotationVectorAzimuthTest`, `GpsCourseReliabilityTest`, `OutageSpeedTest`, `DriveRecorderTest`, `TomTomManeuverTest`, and more). CI exists (`.github/workflows/ci.yml`, a `kotlin` job running `testDebugUnitTest`), but **check it actually ran recently** before claiming "every push" — the last CI run in this repo was 2026-09-28; if you've pushed since without seeing a new run, say so honestly rather than assume it's still wired up.
- 30 (honest results) ✅ — exact and well-stated. Quote it with confidence: median ~23–24%, ~13% of blackouts under the 10% target, p90 ~69%, and the specific story of the unit-conversion bug (reading m/s as km/h, a 3.6× error) that invalidated every earlier number is one of the strongest "I understand what I built" answers in this whole document — use it.
- 31 ✅, 32 ✅ (9 languages confirmed: en default + 8 `values-xx` folders).
- 33 ✅ — Drive upload token/URL genuinely are gitignored (`local.properties`), unlike the TomTom key (see Q7 below).

**D. Flutter/full-stack (34–41):** can't verify against DHRUVA's code (different repos); nothing here contradicts anything found. Use as written, but only claim what you personally built in those projects.

**E. Databases & design (42–45):** ✅. 45 (Quiz App layers) matches what was actually built — see Part 2.

**F. Behavioural (46–50):**
- 48 (bug you fixed) ✅ — both examples are real and in the code (search-dropdown debounce bug, map-matcher jitter). A third, possibly stronger example from the same file history: the cached-GPS-fix-stale-bearing bug in `LocationRepository.kt` (a location fix good enough for position but with a *stale* bearing from the previous trip pointed the arrow the wrong way at app start until the car actually moved) — simpler to explain on a whiteboard than the debounce one.
- 49 (what would you improve) ⚠️ — the MainActivity answer is right and should stay. Add, if asked for more than one thing: **the hardcoded TomTom API key** (`ApiKeys.kt`, committed to git, not gitignored — the file's own comment admits "swap to a secrets manager before ever making the repo public") is a concrete, findable example of exactly the kind of mistake Q7's answer says not to make. Naming your own project's real inconsistency is a stronger interview answer than a generic "I'd write more tests."
- 7 (keeping secrets safe) ❌ **— partially wrong, and worth getting right since it's a security question.** The Drive-upload token genuinely is handled correctly (gitignored `local.properties` → `BuildConfig`). The TomTom API key is **not** — it's a string literal in `ApiKeys.kt`, which is tracked and committed. If asked "does DHRUVA do this everywhere," the honest answer is "no, we have one real counter-example, here's where it is and why it's lower-risk than it sounds" (free-tier key, private repo, gates only online features) — not "yes."
- 46, 47, 50 — no code to check; answer in your own words as the prompt already says.

---

## 4. Weak spots an interviewer could find — and what to say

1. **`MainActivity.kt` is 2016 lines, ~65 functions, one class.** This is real and findable by anyone who opens the file. Concrete refactoring plan (say this, don't just acknowledge the problem):
   - Extract `computeDisplayLatLon`/`constrainToRoad`/road-query-loop into a `DisplaySnapCoordinator` class that MainActivity holds a reference to, not inlines.
   - Extract the route-preview flow (`enterRoutePreview`, `showPreviewRoute`, `fitCameraToRoute`, `updateModeChipLabels`, `renderPreviewSheet`) into its own `RoutePreviewController`, driven by a small state holder instead of 6+ mutable fields on the Activity.
   - Extract drive-recording UI (`toggleDriveRecording`, `showRecordingNameDialog`, `beginDriveRecording`, `renderRecordingStatus`) similarly.
   - None of this needs a ViewModel rewrite to start — plain delegate classes constructed in `onCreate` and handed the `binding` are a safe first step; migrating pieces into ViewModel+StateFlow is a good second pass once the delegates exist and are tested in isolation.
2. **`TOMTOM_API_KEY` is hardcoded and committed** (see Q7/Q49 above) — real, findable, and the file's own comment admits it.
3. **The speed model doesn't generalize to real hardware** (Q27) — a genuinely humbling, genuinely honest thing to lead with if asked about weaknesses; it's also evidence you understand your own system rather than reciting its design doc.
4. **The drift numbers (23–24% median) are well above the 10% target.** Don't let this surprise you mid-answer — it's already the headline of Q30, own it.
5. **Two "two-wheeler mode"s exist, and they're not the same thing** — see extra question 1 below. If you only know the pitch-deck version, an interviewer who tries the app and sees working mode chips will catch the gap.

---

## 5. Demo script (3 minutes) and 30-second pitch

**30-second pitch:**
"DHRUVA is a native Android app that keeps showing your real position when GPS disappears — tunnels, dense parking, jammed signal — using only the phone's own sensors. A Kalman filter fuses compass heading, a trained speed model, and whatever GPS is available; when GPS comes back, it snaps back without jumping. Measured honestly on held-out real-world drives, it holds dead-reckoned position to within 10% of distance travelled about 13% of the time, median error around 23%, which we say plainly rather than round up — built for an ISRO-sponsored Smart India Hackathon problem statement."

**3-minute demo script:**
1. **(20s)** Launch, let the splash finish, point at the live driver card: "speed, heading, and this uncertainty circle — it grows the moment GPS goes away, so the app never shows false confidence."
2. **(30s)** Search a destination (type or tap the mic), show the directions screen's three mode chips (Car/Two-wheeler/Walk) each with a real ETA, pick one, start navigation — turn-by-turn voice guidance starts speaking.
3. **(60s)** The core demo: toggle airplane mode (or drive into a real covered area). Narrate live: "GPS is gone — watch the position keep updating from sensors alone, watch the uncertainty circle grow, and voice guidance keeps calling turns off this same dead-reckoned position, not a frozen GPS point." Toggle GPS back on: "and it snaps back cleanly, not a jump."
4. **(30s)** Share-location button: "a one-tap share of exactly where you are right now, by text — not continuous tracking, we're honest that a full always-on family-visibility feature needs a backend we don't have."
5. **(20s)** Close on the honest number: "measured on real recorded drives with a simulated blackout, not a cherry-picked one: median drift around 23%. Above the 10% target, and we say so — the differentiator is that this runs, live, on a phone, today, not as a research paper."

---

## 6. Ten extra questions you haven't been asked yet

1. **"The pitch deck mentions a two-wheeler mode — is that built?"** Two different things share that name. A two-wheeler **routing** mode is real and working: the directions screen has a dedicated chip, and it calls TomTom's routing API with `travelMode=motorcycle`, getting a different route and a heuristically adjusted ETA (TomTom returns the same travel time as a car for Indian roads, so there's a hand-tuned correction: 90% of free-flow time plus 35% of the traffic delay, modeling lane-filtering). A two-wheeler **sensor/speed model** — adapting the dead-reckoning itself to how a bike actually moves and vibrates — is **not** built; the trained model is one model, trained on one dataset recorded in a car. Say exactly this distinction; don't let "two-wheeler mode" come out as one claim.

2. **"If the speed model barely works on real phones, why keep it at all?"** Because it's not run alone — it's blended with held GPS speed, and even an imperfect, de-biased contribution measurably helps on stop-and-go drives (see `MODEL_BLEND_SHARE`'s comment: model-alone scored worse median but better on uneven driving than holding GPS speed alone). The honest framing is "a 50/50 blend beats either input alone on the held-out data," not "the model works."

3. **"Why TomTom and not just OSRM/Nominatim, if they're free?"** Reliability under real testing, not cost: a 2026-09-27 field note says both public Overpass mirrors were timing out entirely from the phone, while TomTom answered in under a second. Free-but-flaky lost to paid-tier-but-reliable for a live demo app.

4. **"What's the actual difference between HmmMapMatcher and snapToRoute?"** HMM solves "which of several nearby candidate roads am I probably on" (free-roam, no known destination) via Viterbi over a short history. `snapToRoute` solves "where on this one already-chosen route am I" via windowed nearest-segment search. Different inputs, different problems — don't describe one in terms that imply it does the other's job.

5. **"Where does the confidence-circle size actually come from?"** `outageRadiusM()`: a constant 5 m baseline plus 0.25 m of radius per metre driven since the last fresh GPS fix — calibrated to the *median* drift measured in `ml/drift_benchmark.py`, not an arbitrary UI choice.

6. **"What happens if the phone has no gyroscope at all?"** Confirmed by a 3-second "has any gyro reading arrived" timeout in `TrackingService`. If genuinely absent and GPS is also down, heading falls back to the *active route's own bearing* at the nearest point (Tier-3 fallback) rather than hallucinating a turn; with no route either, heading just holds frozen rather than drifting on fake gyro integration.

7. **"How do you decide a GPS fix from a cell tower or Wi-Fi shouldn't be trusted as 'back online'?"** `shouldIgnoreCoarseFix()`: a fix worse than 50 m accuracy is ignored for up to 3 minutes after the last *accurate* (≤25 m) fix — found because after a real tunnel, the phone gave only coarse network fixes for 80 seconds, and treating those as live GPS made the marker jump while actually still driving 45 km/h.

8. **"Is the app's offline map store Room or SQLite?"** Neither, directly — persistence is `DataStore` for small settings. Offline map tiles go through MapLibre's own offline-pack manager, which has its own internal storage DHRUVA's code never touches directly.

9. **"You mentioned CI — show me the last green run."** Be ready to actually open `.github/workflows/ci.yml` and the Actions tab live; don't claim a cadence ("every push") you haven't just checked.

10. **"What's one thing in this codebase that's genuinely well-engineered, not just working?"** The automatic field-test harness inside `TrackingService` — it records real drives, injects its own 60-second simulated GPS blackouts only once the car is confirmed actually moving, scores each one when it ends, and that self-generated data is what produced every honest number in this project. Most student projects claim an accuracy number from one lucky run; this one has an automated way to generate many.
