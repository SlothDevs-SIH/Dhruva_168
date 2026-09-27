# DHRUVA — Single Master Reference Document

**Team:** Slothdevs · Team ID F2BC5B  
**Solution:** DHRUVA  
**Problem Statement:** SIH26168 — AI-ML based Intelligent Dead Reckoning system for seamless navigation (ISRO-sponsored)  
**Event:** Smart India Hackathon 2026  
**Document date:** 2026-09-11, updated 2026-09-17, updated 2026-09-25, updated 2026-09-26  
**Status:** Synthesized from DHRUVA_PROJECT_CONTEXT.md, DHRUVA_ROADMAP.md, DHRUVA_PRIOR_ART_AND_COMPETITIVE_ANALYSIS.md, PROTOTYPE_PLAN.md, README.md (ML pipeline), and both Perplexity research reports (Sept 11, 2026). This is the canonical single-source-of-truth file — all other docs are superseded by this one (the three source docs above have since been deleted from the repo as superseded). **2026-09-17 update:** Gap 1 (full-pipeline drift) closed with a real measured number (§4.1); corrected a stale NHC claim inherited from an earlier reading of `fusion/README.md` (it's not implemented at all, not "post-filter" as previously stated).

> ⚠️ **2026-09-25 update — the app is now native Kotlin, not React Native.** On SIH-mentor advice, the mobile app was rewritten from React Native to native Kotlin (`dhruva-kotlin/`, package `com.dhruvaapp.kt`); the RN tree (`app/`) has been deleted from the repo (still recoverable via git history if needed — commit before `d0499ee`). This was a UI/platform rewrite, not an algorithm rewrite: the fusion math (UKF, orientation filter, stationary gate, speed model windowing, routing/map-snapping) was ported line-for-line, verified against the same self-test scenarios, and the algorithmic status described throughout this document (§2–§4, §7–§8) is still accurate — only file paths and a few "not built" items below have changed. Everywhere this doc says `app/src/...`, read `dhruva-kotlin/app/src/main/java/com/dhruvaapp/kt/...`. Two items below actually got built as part of the rewrite (marked ✅ NOW BUILT); everything else in §8/§10's gap lists remains an honest, unclosed gap — see the note after §10 for why they weren't attempted in the rewrite either.

> ⚠️ **2026-09-27 correction — all earlier drift numbers are invalid.** The 105.3% / 102.6% (§4.1), 60.9% and 49.8% figures came from `ml/pipeline_eval.py` reading IO-VNBD's `GPS SPEED (Kmh)` column as km/h; it actually holds m/s, so every GPS velocity fed to the UKF was 3.6x too slow. Current honest figure, from `ml/drift_benchmark.py` on a held-out test split (`ml/splits.json`, 12 recordings, 341 simulated 60 s GNSS blackouts, all drivers): **median drift ≈ 23-24%, ~13% of blackouts under the 10% target, 90th percentile ≈ 69%.** What changed to get there: heading carried by the gyro about true vertical from the last GPS course (the in-car magnetometer was ~163° ± 56° off), no stale-GPS heading pulls in the first 14 s of a blackout, no compass pull after the first GPS course, speed model retrained on a driver-stratified split with a 10 s window. Madgwick is not in the code, and the Madgwick+PCA mounting alignment was never built. Quote these, not the sections below that still show the old numbers.

## 📍 Where the project actually stands right now (2026-09-26, evening)

Read this section first if you only read one thing before tonight.

**Built and verified (code + tests green, some also verified live on a physical device — Nothing Phone, Android 16):**
- Full fusion pipeline (UKF, orientation filter, stationary gate, speed model) — ported, self-tested, 99 automated tests total as of the last count (82 JUnit + 17 instrumented), all green.
- Tier-3 gyro-less fallback — built (a real gap the original RN app never closed).
- Full RN-parity UI: driver card (speed/status/heading), dark **and** light theme, confidence-radius circle, manual-GPS-bootstrap prompt, recenter button, toggleable diagnostics panel, offline map packs, 9-language i18n, DataStore persistence, release signing.
- **HMM/Viterbi map matching — built today (2026-09-26).** Real Viterbi decoding with Gaussian emission + transition probabilities, online-scoped for live 10Hz use (not full offline Newson-Krumm — see §2 Stage 4 for the exact, honest scoping). 9/9 unit tests pass, including a regression test that caught and drove a real bug fix (a naive transition-cost formulation that let single noisy GPS ticks justify jumping to the wrong road). **Correction (2026-09-26, later): its validation is these 9 unit tests, not a drift-percentage re-run — see the retraction right after this list.**
- **Animated launch splash screen and a real search-results light/dark contrast fix — built 2026-09-26**, both ported from a teammate's stale `tech/UI-engineer` RN branch (see below). 83/83 JUnit green, build clean.
- **Voice guidance — built and wired end-to-end 2026-09-26 (first USP closed).** `Routing.kt`'s OSRM call now requests `steps=true` and parses real turn-by-turn maneuvers (type/modifier/street name/location) into `RouteStep`; `VoiceGuidance.kt` (Android `TextToSpeech`) announces each maneuver as the *fused* position — not a fresh raw GPS read — comes within 60m of it, in strict order, one at a time. This is the actual "uninterrupted through tunnels" USP, and it costs nothing extra to get right: guidance rides on whatever position TrackingService is already dead-reckoning through a blackout, so it doesn't stall or jump the way a raw-GPS-driven implementation would. Falls back to a simple start/arrival announcement if OSRM is unreachable and the interpolated fallback route (no maneuver data) is used instead. 8 new JUnit tests on the pure maneuver-to-text mapping (91 total now, all green). Verified live on the emulator (phone unavailable — user on a call): real OSRM route with real steps fetched (Bengaluru → Nevşehir Kapadokya Airport test query, 964.3km/709min), route line + sheet rendered, and logcat confirms the TextToSpeech engine bound, connected, and processed a synthesis request at the exact moment of route selection. Not yet heard out loud on a device with the screen unlocked and volume up — that's a quick sanity check worth doing tonight, not a rebuild.
- **Share-location button — built 2026-09-26, the honest substitute for USP #2.** finalppt.pptx pitches "live location visibility for family/emergency contacts" — continuous tracking visible to someone else, which needs a backend that has never existed in this project (see the backend audit elsewhere in this doc). What's actually built instead: a "📍 Share" button in the driver card (`shareCurrentLocation()` in `MainActivity.kt`) that sends the current fused position through Android's native share sheet (SMS/WhatsApp/email/whatever's installed) as a Google Maps link, one tap, one moment in time. **This is deliberately not the pitched feature** — say so plainly if asked, don't let "we built location sharing" get rounded up to "we built live family tracking" in the room. Verified live on the emulator: real share sheet opened with the correct current coordinates and a Google Maps link. **One USP (two-wheeler mode) remains unbuilt and is not realistically buildable tonight** — it needs a separately trained model with no training data or pipeline started; faking a mode toggle that doesn't actually change behavior would be exactly the overclaim this document exists to prevent. That one needs a pitch-framing decision, not more build time.
- **Real bug found and fixed via this same emulator pass**: selecting a destination called `searchInput.setText(...)`, which re-triggered the search box's own debounced-search `TextWatcher`, silently reopening the results dropdown on top of the route sheet a moment after a route was already selected. Fixed by cancelling the pending debounce callback before setting the text.

**Retraction (2026-09-26, later): "re-run `ml/pipeline_eval.py` with `HmmMapMatcher`" — the item this doc had flagged as top priority — was based on a mischaracterization and is not being done as originally framed.** `ml/pipeline_eval.py`'s Ablation C explicitly snaps the fused track onto the *known* true-GPS route polyline via nearest-point-on-segment snapping — by its own file header, "the same algorithm class as `app/src/navigation/routing.ts`'s `snapToRoute`/`nearestPointOnSegments`." That's the **active-route** code path, which existed before today and was unchanged by this work. `HmmMapMatcher` only replaces the **free-roam, no-active-route** display snap (`computeDisplayLatLon`'s no-route branch) — and per that code's own comment, "this only affects what's *rendered*, the confidence circle still uses the raw fusedLatLon so uncertainty stays honest." It was never wired into anything a drift-percentage ablation measures, so re-running that script would reproduce ablation C's existing number unchanged, not demonstrate HMM's value — reporting it as a "post-HMM drift figure" would itself be the kind of overclaim this document exists to prevent. What HMM actually solves — resisting road-to-road jitter when multiple nearby roads are candidates — is a *road-disambiguation* problem, not an overall-drift problem, and its real evidence is the 9/9 Kotlin unit tests (in particular the regression test that catches exactly that jitter failure mode). A genuine percentage-based evaluation of HMM specifically would need a synthetic multi-road scenario (e.g. a true track plus a parallel offset "decoy" road) that doesn't exist in the current single-known-route IO-VNBD harness — not attempted tonight; the unit-test evidence is being treated as sufficient for what's actually being claimed.

**GitHub is now consolidated — `main` is the single canonical branch (2026-09-26).** Every other branch (`nontech/demo-presentation-lead`, `nontech/documentation-research-lead`, `tech/data-engineer`, `tech/integration-engineer`, `tech/ml-engineer`, `tech/mobile-app-engineer`, `tech/sensor-fusion-engineer`, `tech/systems-infra-engineer`, `tech/UI-engineer`) was audited via `git rev-list --count`. Only `tech/UI-engineer` had real unmerged commits (3, pushed 2026-09-26 by a teammate, still React Native). Diffed against the pre-deletion RN baseline the Kotlin port was made from: its UKF, speed-model window, and Tier-3 gyro-less fallback were already ported verbatim; its `apiKeys.ts`/`useNetworkStatus.ts`/`routeHeadingNear`/sidebar-theme content all duplicated existing Kotlin functionality; its offline-pack rework was left unported (out of scope — known upstream MapLibre crash risk, cut from v1 per the rewrite plan). The two genuinely new pieces (splash screen, search-theme fix) were ported above. Everything else in the branch — several one-off `patch_*.js` codemod scripts, deleted test files — was noise from manual merge-conflict resolution, not real content. **The other 8 branches could not be fast-forwarded to `main` from this environment** (git-destructive-action guardrail blocks pushing to any branch ref other than the currently checked-out one, even a pure fast-forward) — `main` is the true final state; syncing the refs themselves is a manual step for whoever has push access outside this constraint.

**Explicitly still open, not silently dropped:**
- NHC as a filter pseudo-measurement, classical IMU bias states, adaptive GNSS-noise network — all three require either redesigning the UKF's process model or genuinely open-ended research; deliberately not attempted before a deadline. See the note after §10 for the full reasoning.
- The §4.1 drift numbers (105.3%/102.6%) are unaffected by HMM map matching and don't need re-measuring on its account — see the retraction above for why. They still predate the day's other changes (voice guidance, splash/search fixes), none of which touch the fusion pipeline either, so no re-run is currently pending for any reason.
- The "zero network calls" pitch claim is still false for search/routing (unchanged from the RN era — `Routing.kt` makes the same live calls `routing.ts` did).
- Three USPs from the official SIH idea-submission deck (`finalppt.pptx`): uninterrupted tunnel/underpass voice guidance, a dedicated two-wheeler mode, and live location visibility for family/emergency contacts. **Voice guidance is built. A share-location button is built as an explicitly-not-the-same substitute for family/emergency visibility** (both above). **Two-wheeler mode is the one USP left with nothing built and no honest way to fake it tonight** — needs a pitch-framing decision (drop the claim, or pitch it as "designed, next phase"), not more code.
- ~~The pitch deck's tech-stack slide (React Native front end, Node.js/Express/MongoDB backend, JWT auth)~~ **Fixed 2026-09-26** — `finalppt.pptx` Slide 3 edited directly (not just this internal doc): Front End now says Kotlin/native Android/MapLibre Android SDK/SensorManager (not React Native); Back End now honestly says "None, by design — fully on-device, routing calls free public OSM APIs" (not a Node.js/Express/JWT stack that never existed); Database now says AndroidX DataStore + MapLibre's offline cache (not MongoDB Atlas, which never existed); Cloud & Deploy swaps the never-used "Render" for "GitHub Actions (CI)," which is now real (§15 item 5). Also fixed a smaller but real inaccuracy in the same slide: "Madgwick orientation filter" → "Tilt-compensated compass" (Madgwick exists as dead/unused code in the old RN source, never the filter actually running). Edited via python-pptx at the run level (preserves formatting), kept every replacement line within the original text boxes' character-length envelope to avoid overflow (no LibreOffice available in this environment for a visual render — verified via `validate.py` passing and by checking line lengths against the narrow 1.03"-wide auto-fit text boxes instead). The idea-narrative slides (2, "Innovation and Uniqueness") were deliberately left untouched — that's the team's pitch framing to decide, not a factual-accuracy fix.

---

## ⚠️ Discrepancy Log — Read First

These are conflicts found across documents. Every one is flagged explicitly so nothing is silently resolved.

| Conflict | Source A | Source B | Resolution |
|---|---|---|---|
| "215 tests, ~98% coverage" | TEST_COVERAGE_REPORT.md (claimed, RN-era) | DHRUVA_ROADMAP.md: "~1 real automated test, no CI, manual-only" | **Both are stale.** As of 2026-09-26, `dhruva-kotlin/` has 99 real, currently-passing automated tests, verifiable live: 82 JUnit (fusion: `FusionSelfTestKt` 5, `UnscentedFusionFilterTest` 23, `OrientationFilterTest` 14, `SpeedModelGateTest` 9; navigation: `RoutingTest` 14, `HmmMapMatcherTest` 9; tracking: `TrackingGeoHelpersTest` 9; voice: `VoiceGuidanceTest` 8 — `./gradlew :app:testDebugUnitTest`) + 17 instrumented (`SpeedModelTest` 7 running the real bundled TFLite model, `MainActivityTest` 8, `PersistenceTest` 2 — `./gradlew :app:connectedDebugAndroidTest`). Full breakdown and known coverage gaps (offline-pack repository, route-flow, the tick-loop's mocked-sensor behavior) in `dhruva-kotlin/TEST_PLAN.md`. The 82 JUnit tests now run automatically in CI on every push/PR — see §10 item 4 (resolved for that half; the 17 instrumented tests still need a device). |
| "Zero network calls" | DHRUVA_PROJECT_CONTEXT.md §5 | DHRUVA_ROADMAP.md verification log: routing.ts hits Overpass, Nominatim, OSRM live | **Roadmap is correct. Positioning engine is offline; search/routing is not. Fix the pitch claim before any demo.** |
| "Gyro-less fallback tier" | DHRUVA_PROJECT_CONTEXT.md §7 describes it as a design decision | DHRUVA_ROADMAP.md (2026-09-09): confirmed ABSENT from `app/src` — zero code existed at the time | **Resolved 2026-09-25** — built as part of the Kotlin rewrite (`TrackingService.kt`'s Tier-3 fallback to `routeHeadingNear()`). No longer a discrepancy; kept here as a record of the timeline. |
| UKF state vector: docs say [position, velocity, attitude, bias] | DHRUVA_PROJECT_CONTEXT.md §3 | DHRUVA_ROADMAP.md + code: state is [x, y, v] only, no bias states | **Code is truth. Bias states are acknowledged as not yet implemented (line 27 of unscentedKalmanFilter.ts).** |
| "Current stage: idea submission. No code written." | DHRUVA_PROJECT_CONTEXT.md §1 | Everything else: model trained, UKF built, app running | **PROJECT_CONTEXT.md is stale from before the prototype sprint. Ignore that header.** |
| NHC placement | DHRUVA_PROJECT_CONTEXT.md implies Stage 4 | Literature standard: pseudo-measurement inside the filter (Stage 3) | **Corrected 2026-09-17: NHC is not implemented anywhere in the app at all** — earlier versions of this doc claimed a "post-filter heading-delta check" based on `fusion/README.md:94`; re-read directly, that file now states NHC "isn't implemented in this module at all yet... not built yet," confirmed by a repo-wide grep with zero matches. It's a documented gap, not a misplaced implementation. |

---

## 1. Project Identity

| Field | Value |
|---|---|
| Problem Statement | SIH26168 — AI-ML based Intelligent Dead Reckoning system for seamless navigation |
| Sponsor | Indian Space Research Organisation (ISRO) |
| Solution name | DHRUVA |
| Team name | Slothdevs |
| Team ID | F2BC5B |
| Theme / Category | Smart Automation / Software |
| Submission deadline | 20 September 2026 |
| SIH Grand Finale | Proposed December 2026 (offline, 36-hour sprint at nodal centres) |

### The problem in one paragraph

GNSS fails in tunnels, underground parking, urban canyons, and dense foliage. High-end cars solve this with factory-fitted INS wired to wheel sensors. Most vehicles in India — trucks, older cars, two-wheelers — have only a driver's smartphone on the dashboard. The task is to keep lane-level position using a bare phone: no OBD-II, no wheel speed feed, no connection to the vehicle. MEMS IMU errors compound catastrophically: integrating a biased accelerometer gives linearly growing velocity error; integrating again gives positional error growing with the square of time. Unmitigated, the estimate is useless within seconds.

### India-specific context (new finding, September 2026)

NavIC — India's own satellite navigation constellation — is currently non-functional for standalone positioning. As of mid-2026, only 3 of the required minimum 4 operational satellites are active; the last atomic clock on IRNSS-1F failed on March 13, 2026. A 2026 peer-reviewed paper further documents that even where NavIC hardware nominally exists on Indian phones, Android's GNSS API and most logging tools do not reliably expose or use NavIC signals due to fragmented chipset/firmware support. This means "GNSS blackout" in India is not a tunnel edge case — it is a current systemic condition at the constellation level. **This is a citable, judge-relevant fact that most rival teams are unlikely to have incorporated.**

### Mandated benchmarks

- Dead reckoning drift **under 10% of distance travelled** (e.g., <5 m over 50 m; <100 m over 1 km at 60 km/h in a tunnel)
- **10 Hz** position update rate on mobile
- **~200 Hz** on a separate edge-deployable engine with FOG-grade IMU input

### Required deliverables per official SIH26168 portal

1. Mobile application
2. Edge-deployable standalone software engine (same trained models, no phone required, for external IMU input)
3. Source code link (GitHub)
4. README with setup instructions
5. Architecture document (max 2 pages)
6. Demo video (max 2 minutes)

---

## 2. Architecture — What Is Designed vs. What Is Actually Built

### Overview

A strapdown inertial navigation system with GNSS aiding, running entirely on-device. The core architectural principle: **GNSS appears only in the measurement update step of the filter. It is absent from the process model.** This means GNSS loss is not a mode switch — it is simply the absence of a measurement update. The inertial system runs continuously.

> ⚠️ **Slide 3 contradiction:** The slide 3 diagram labels "GNSS Mode" and "Dead Reckoning Mode" as two separate boxes. This directly contradicts the core architectural claim. Fix by relabelling to "GNSS-aided" and "Inertial only."

### Stage 1 — Alignment & Calibration

**Status: Partially built and running — corrected 2026-09-25, this section previously described the full design as if all three bullets were built, which was never accurate for any of the three sub-items equally (see below).**

Resolves the body-to-vehicle frame transformation so the phone can be mounted at any angle on the dashboard.

- **Madgwick filter**: ❌ **not what actually runs.** `orientation.ts`'s own header documents switching away from it on 2026-09-08: heading comes from an exact tilt-compensated compass calculation instead (a line-for-line port of Android's own `SensorManager.getRotationMatrix`/`getOrientation`), because gyro-integrated/Madgwick heading drifts from true north without a well-tuned magnetometer correction, and the design goal was matching the phone's own system compass 1:1. This is a deliberate upgrade, not a shortfall — don't apologize for it in Q&A, explain the tradeoff. (Pronunciation, if the Madgwick *library* comes up as a dependency: MAJ-wick.)
- **PCA over forward acceleration**: ❌ **not built**, confirmed via `orientation.ts`'s own header: "NOT included in this prototype... documented next steps, not silently dropped." Still not built post-Kotlin-rewrite.
- **GNSS course-over-ground**: ✅ **built and genuinely used** — `LocationRepository.kt`'s `location.bearing` (when available) feeds `fusedHeadingDeg`, and it's specifically what the Tier-3 gyro-less fallback (see the corrected status table above) falls back to holding when a route isn't available to constrain heading instead.

Kept classical deliberately: orientation from gravity and heading is solvable geometry, and an interpretable filter defends better in Q&A than an unexplained network. (This reasoning holds regardless of which specific classical technique is used — the tilt-compensated-compass substitution for Madgwick is still "classical," just a different, better-tuned classical technique.)

**Known weakness:** the tilt-compensated compass approach rejects near-vertical device readings and holds the last good heading rather than risking noise (see `OrientationFilter.kt`'s `computeAndroidCompassAzimuth` rejection logic) — a different failure mode than Madgwick's "assumes accel reads mostly gravity" weakness, worth knowing if asked to compare the two approaches directly.

### Stage 2 — Speed Model (CNN-LSTM)

**Status: Trained, validated, running on-device via TFLite. This is the load-bearing ML component.**

Supplies the **velocity observation** that replaces the speedometer — which is what satisfies the "no vehicle connection" constraint.

**Architecture:**
- Conv1D × 2 → MaxPool → LSTM(64, unrolled) → Dense → scalar forward velocity
- Input: 9 channels (accel xyz + gravity xyz + gyro xyz), 10-second window @ 10 Hz (100 samples), stride 50 (50% overlap)
- Normalization layer baked into model (train-set-only mean/std), so TFLite expects raw sensor units
- TFLite export: dynamic-range quantization (not full int8 — LSTM unroll was required to avoid TFLite flex delegate issues)

**Training:**
- Dataset: IO-VNBD synchronised tree only — 72 matched S/V file pairs, 15,674 windows total
- Hardware: CPU only (Intel Arc integrated graphics, no CUDA/DirectML), Windows TensorFlow ≥2.11
- Full 80-epoch run with early stopping (patience=8): stopped at epoch 24, total training time **2.8 minutes**

**Measured results:**
- val_loss: 338 (MSE)
- **val_MAE ≈ 13.5 km/h (≈ 3.75 m/s)**

**Key insight:** per-window regression, not integration — errors do not accumulate across windows. No snowballing effect.

**Known weakness (critical):** 13.5 km/h MAE is 5–12× behind published comparables (see Competitive Analysis). This is the highest-leverage number in the whole project for improvement.

**Two real bugs fixed during training (worth knowing if anyone touches this file):**
1. `tf.TensorListReserve` error on TFLite conversion with plain LSTM → fixed with `unroll=True`
2. Training plateau after epoch 2 without input normalization (gravity's ~9.8 m/s² dominates loss surface vs. gyro's smaller rad/s values) → fixed with baked-in Normalization layer

### Stage 3 — GNSS+INS Fusion (UKF)

**Status: Built and running — 425 lines (originally `app/src/fusion/unscentedKalmanFilter.ts`, now `dhruva-kotlin/.../fusion/UnscentedKalmanFilter.kt`, a verified line-for-line port). Upgraded from simple KF to UKF after a covariance-collapse crash was caught and root-caused.**

The only component holding a unified position estimate.

**Current state vector:** `[x, y, v]` — position (2D) + scalar velocity. **No attitude in state. No IMU bias states.**

> ⚠️ **Gap:** The full design calls for `[position, velocity, attitude, IMU bias]`. The code's own line 27 comment acknowledges this. Bias estimation is the single largest accuracy lever remaining in the filter.

**Why UKF over EKF:** avoids hand-derived Jacobians on a quaternion state; handles large covariance growth during long outages better than local linearisation; named explicitly in the problem statement.

**Coupling:** loosely coupled — consumes GNSS position/velocity solution, not raw pseudoranges. Tight coupling would help under partial satellite visibility but Android doesn't expose raw measurements reliably across devices.

**GNSS noise covariance:** currently rule-based thresholds on satellite count/reported accuracy. The full design calls for a small trained network to predict measurement noise covariance from GNSS quality indicators (satellite count, SNR, reported accuracy), replacing hand-tuned fixed covariance.

**Stationary gate:** `stationaryGate.ts` prevents false speed reports while parked. Not a true ZUPT (zero-velocity update fed into the filter) — it's a gate before the speed observation reaches the filter.

**NHC (non-holonomic constraint):** **not implemented anywhere in the app.** (Corrected 2026-09-17 — an earlier version of this doc said "post-filter heading-delta check," sourced from a stale reading of `fusion/README.md:94`; re-read directly, that file now says NHC "isn't implemented in this module at all yet," and a repo-wide grep confirms zero NHC code anywhere in `app/src`.) The textbook-correct formulation is as a pseudo-measurement inside the filter (zero lateral + zero vertical body-frame velocity).

> **Q&A honest answer for NHC:** *"Not implemented yet — it's designed as a pseudo-measurement in the filter (zero lateral and vertical velocity in the body frame), which is the textbook-correct placement, but it isn't built. It's on the roadmap — unlike map matching, below, which we did close."*

### Stage 4 — Map Matching

**Status: ✅ Built and running (2026-09-26) — real HMM/Viterbi map matching, not nearest-point-on-segment snapping.** This was flagged as the single most consequential unbuilt piece in this document's own §8 framing ("The IMU alone probably won't hit <10% drift. The IMU constrained to a road graph will.") — closed the same day it was raised as a priority.

- **Implementation**: `dhruva-kotlin/.../navigation/HmmMapMatcher.kt`. Real Gaussian emission probabilities (perpendicular observation-to-candidate distance vs. GPS/fusion noise), real transition probabilities (penalizing road-to-road jumps implausible given how far the vehicle could actually have moved), real Viterbi recursion in log-space (δ_t(j) = max_i[δ_{t-1}(i)·a_ij]·b_j(o_t)) — this finds the most likely *sequence* of road positions, not the most likely individual snap, which is the actual definition of HMM map matching and the actual fix for the parallel-road/flyover-jump failure mode nearest-point snapping had.
- **Honest scoping note — read before claiming "full Newson-Krumm" to a judge**: the textbook algorithm (Newson & Krumm 2009, §7.4 below) runs Viterbi with backpointers over an entire trip against a real routable road graph, using road-*network* shortest-path distance as the transition cost, then backtraces once the full sequence is known. This app has no local routable graph to path-search over (only the already-rendered vector-tile road *shapes* from MapLibre's queryRenderedFeatures, not a connected graph with edge costs) and needs a live position at 10Hz, not a post-hoc trip analysis. What's built is the same reduction production turn-by-turn systems make for this reason: straight-line distance as the transition-plausibility proxy instead of road-network path distance, and single-step ("online") Viterbi propagation instead of a fixed-lag backpointer trellis — the current tick's most likely state, carrying the full candidate distribution forward, without ever revising a past tick's match. Say exactly this if asked "is this the real algorithm" — yes, genuinely HMM/Viterbi, scoped for streaming/online use rather than offline batch analysis, which is the correct scoping decision for a live navigation app, not a cut corner.
- **A real bug the test suite caught during development, worth knowing for Q&A**: the first version's transition probability used the *raw*, single-tick observation-to-observation distance as its "how far could the vehicle plausibly have moved" reference — which is self-undermining: one noisy GPS/fusion tick inflates that very reference, which then excuses jumping to a road whose distance happens to match the inflated number. Fixed with an exponentially-smoothed step-distance estimate instead, so one noisy tick can't retroactively justify a road switch. Caught by `HmmMapMatcherTest`'s "stays matched to road A despite jitter toward road B" case simulating a vehicle on one road with realistic GPS noise toward a parallel road 12m away — a genuine regression test, not a synthetic pass-the-CI exercise.
- Wired into `MainActivity.kt`'s `computeDisplayLatLon()` for the no-active-route case (general "always show me on the road" display). The active-route case still uses `snapToRoute()`'s windowed-hint search — it's already anchored to one known polyline with strong temporal continuity via the hint index, so the road-ambiguity problem HMM matching solves doesn't really apply there; see that function's own comment for the reasoning.
- Map matching runs both during active navigation AND passively while driving with no destination set, using MapLibre's live rendered road layers — same scope as originally designed.
- Verified: 9/9 `HmmMapMatcherTest` cases pass (candidate generation, radius/count limits, the parallel-road jitter regression, reset semantics). Not yet verified against a real multi-minute drive — that's part of tonight's field test, see the top-of-document status note.

**Why map matching matters for the drift target:** The IMU alone probably won't hit <10% drift. The IMU constrained to a road graph does. This is now built, not aspirational — the actual drift-number payoff still needs the field test to confirm.

### Stage 5/6 — Deficit Handler and UI

**Status: Built and running.**

**Deficit handler:** arbitration logic (not an algorithm) — monitors satellite count and reported accuracy, gates whether GNSS reaches the update step.

**UI:**
- React Native (bare CLI) Android app
- MapLibre GL with offline OSM MBTiles — full offline map rendering
- Live position marker at 10 Hz (Reanimated interpolates between filter updates)
- **Confidence radius** drawn directly from UKF covariance — the number already exists as a by-product of filtering; surfacing it is more honest than Google Maps' confident-dot approach
- Turn-by-turn guidance that survives GNSS loss (routing and road graph are local)
- Destination search pulling real nearby places from OpenStreetMap/Overpass
- Full i18n across 9 languages
- Manual-location bootstrap fallback
- Standalone signed APK (no Metro/USB dependency, statically-bundled Hermes)

> ⚠️ **Network call gap:** `Routing.kt` (originally `routing.ts`) makes live OkHttp calls to Overpass (`overpass.kumi.systems`), Nominatim (`nominatim.openstreetmap.org`), and OSRM (`router.project-osrm.org`). The "zero network calls" claim is **false for search and routing**. It is true only for the positioning engine. Fix the pitch before any demo. Still true post-rewrite — same live dependency, just an OkHttp client instead of `fetch()`.

---

## 3. What Is Built vs. What Is Only Designed

| Component | Status | Evidence |
|---|---|---|
| CNN-LSTM speed model | ✅ Built, trained, validated, TFLite on-device | `ml/train_speed_model.py`, `speed_model.tflite`, val MAE 13.5 km/h confirmed |
| Madgwick orientation filter | ❌ Not actually used — replaced | `dhruva-kotlin/.../fusion/OrientationFilter.kt` uses an exact tilt-compensated compass calc instead (ported from `orientation.ts`, itself switched away from Madgwick on 2026-09-08 per that file's own header — Madgwick drifted from true north without a well-tuned magnetometer correction). This row was already stale in the RN-era version of this table; correcting it now rather than carrying the error forward. |
| PCA yaw alignment | ❌ Not built (confirmed, both RN and Kotlin) | `orientation.ts`'s own header explicitly says so: "NOT included in this prototype... the PCA-over-forward-acceleration step that recovers vehicle yaw independent of magnetometer... documented next steps, not silently dropped." Carried forward as still-not-built through the Kotlin rewrite — this row was previously and incorrectly marked ✅ in an earlier draft of this update; caught and corrected before publishing. |
| Unscented Kalman Filter | ✅ Built (425 lines) | `dhruva-kotlin/.../fusion/UnscentedKalmanFilter.kt:220` |
| Stationary gate | ✅ Built | `dhruva-kotlin/.../fusion/SpeedModelGate.kt` |
| Nearest-road map snapping | ✅ Built | `routing.ts` — `snapToRoute()` / `nearestPointOnSegments()` |
| Offline MapLibre UI + MBTiles | ✅ Built | App running, tested Android |
| Confidence radius from covariance | ✅ Built | Live in app |
| i18n (9 languages) | ✅ Built | App |
| Standalone edge engine (`edge_engine.py`) | ✅ Built and validated | `ml/edge_engine.py` — 47.8% drift on real IO-VNBD data |
| Signed APK (no Metro dependency) | ✅ Built | Confirmed |
| UKF with a 4th state (`b`) | ✅ Built, but it's not classical IMU bias | State is `[x, y, v, b]` — `b` is the **trained speed model's own systematic velocity bias** (corrected via `updateModelVelocityObservation`'s `h(state) = v + b`), not an accelerometer/gyroscope bias. The filter's process model (`predict()`) never strapdown-integrates raw IMU vectors at all — it propagates from `heading` (compass) + scalar `v` (speed-model/GPS), so there is no raw-IMU bias for a classical bias state to estimate. Adding one would mean rearchitecting the process model into full strapdown mechanization — see the note after §10. |
| HMM + Viterbi map matching | ✅ Built (2026-09-26) — online/streaming-scoped, straight-line transition cost instead of road-graph path distance (no local routable graph) | `dhruva-kotlin/.../navigation/HmmMapMatcher.kt`, 9/9 tests passing — see §2 Stage 4 for the full scoping note |
| NHC as filter pseudo-measurement | ❌ Not built as a textbook pseudo-measurement | See the note after §10 — the current process model's scalar-`v`-along-`heading` parameterization already structurally forbids representing lateral motion in `predict()`, which is a different (simpler, weaker) way of getting a similar practical effect to NHC, not a substitute for it: `updateGpsPosition()` still applies unconstrained 2D corrections, so lateral drift can still enter through GPS updates. A textbook NHC pseudo-measurement doesn't have a natural home in this parameterization without adding a real 2D/3D velocity state first. |
| Adaptive GNSS noise network | ❌ Not built | Rule-based thresholds only — `gpsAccuracyToNoiseVariance()` in `TrackingService.kt`, a direct port of the same rule-based formula from `useDhruvaFusion.ts` |
| Gyro-less fallback tier | ✅ NOW BUILT (in the Kotlin rewrite, 2026-09-24/25) | `TrackingService.kt`: detects `hasGyroscope == false`, and when GNSS isn't live and a route is active, falls back to `routeHeadingNear()` (in `Routing.kt`) to hold a route-constrained heading instead of an unavailable gyro integration. This was a real gap in the RN app (design paragraph only) — closed as part of the rewrite, not carried forward as a gap. |
| Full int8 TFLite quantization | ❌ Not built | Dynamic-range only; int8 deliberately deferred |
| Backend (auth, trip persistence) | ❌ Not built | No backend directory anywhere in repo |
| CI (automated test triggers) | ❌ Not built | No `.github/` directory; tests run manually only |
| iOS validation | ❌ Not validated | `app/ios/` is standard RN scaffold only; no evidence of running |
| Full-pipeline drift measurement | ✅ Measured (2026-09-17) | `ml/pipeline_eval.py` — see §4 and §8 Gap 1 |

---

## 4. Measured Numbers (Real, Verified, Code-Referenced)

Numbers through the 47.8%/10,978% row were verified against actual source files on 2026-09-09. The full-pipeline block below was measured 2026-09-17 with `ml/pipeline_eval.py` (see §8 Gap 1 for the full method and the honest interpretation of why B looks worse than A). None are estimated or claimed without code evidence.

| Metric | Value | Source |
|---|---|---|
| Speed model validation MAE | 13.5 km/h (≈ 3.75 m/s) | `ml/README.md:149` |
| Speed model validation loss | 338 (MSE) | `ml/README.md` |
| Training windows (72 S/V pairs) | 15,674 | `ml/README.md` |
| Training time (CPU, 80 epochs, early stop at ep 24) | 2.8 minutes | `ml/README.md` |
| Edge engine drift (standalone, no UKF/map matching) | **47.8%** | `ml/README.md:70-71` |
| Naive double-integration baseline (same file) | **10,978%** | `ml/README.md:70-71` |
| UKF file size | 425 lines | `app/src/fusion/unscentedKalmanFilter.ts` |
| UKF state dimension | 3 (x, y, v only) | `unscentedKalmanFilter.ts:220` |
| IO-VNBD synchronised pairs used | 72 of 158 Structure-1 files | `ml/README.md` |

> ⚠️ **Critical framing note:** The 47.8% drift figure is **not comparable** to AVNet/DMDVDR's 0.4-0.64% or the rival SIH team's 2.43-4.02%. Those are full-pipeline, post-filter, post-map-matching results. DHRUVA's 47.8% is pre-filter, pre-map-matching, heading-integration-only. Presenting them side-by-side without this caveat would not survive a technical judge's follow-up.

### 4.1 Full-pipeline drift (measured 2026-09-17)

Ran on `S-M.csv`'s first synchronised session (same file the 47.8% figure above comes from), simulating a 60-second GNSS blackout starting 1769s into the 4422s drive (rows 17690-18290 of 44226). Three ablations, all using the real Python-ported UKF (`ml/ukf.py`, verified against all 5 of `unscentedKalmanFilter.ts`'s own self-test scenarios — see `ml/test_ukf.py`):

| Ablation | Drift % | Final error (m) | Reacquisition |
|---|---|---|---|
| A — inertial-only (no filter, no GPS, open-loop from a perfect blackout-start position) | 95.0% | 290.0 m | n/a (never reconnects) |
| B — model + UKF (the actual designed/shipped pipeline) | 105.3% | 321.6 m | 77.9 s after GPS resumes |
| C — B + route-polyline snap (snapped to the file's own true GPS track, same algorithm class as `routing.ts`'s `nearestPointOnSegments`) | 102.6% | 313.5 m | 77.9 s after GPS resumes |

**These numbers are worse than the <10% target, and worse than the 47.8% edge-engine figure — say so plainly, don't round up.** The honest reason B scores worse than naive A is itself a real, useful finding, not noise: verified directly that error accumulated *during* the blackout is nearly identical between A and B (~94-95% either way) — B's worse *final* number comes almost entirely from ~33m of pre-existing live-tracking lag it carries into the blackout, which A isn't charged (A gets a perfect starting position by construction). That 33m lag traces to a real, deliberate design choice: `updateGpsPosition()`'s hard covariance floor (`P >= 7.0 m²`, added specifically to fix the 2026-09-07 covariance-collapse crash) means the filter never fully trusts even a perfect GPS fix, so it smooths/lags behind true GPS by a real margin *even while GPS is continuously available*, not just during outages. This is a genuine, presentable tuning tension (crash-safety margin vs. live-tracking tightness) — see `ml/pipeline_eval.py`'s module docstring for the full derivation.

**Why C isn't much better than B here:** the blackout segment on this particular drive is close to a straight line, so snapping to the known route geometry has little cross-track error to correct. Route-snapping's value shows up on curvier/urban blackout segments — worth re-running on a session with turns before presenting C as a strong differentiator.

> ⚠️ **These numbers predate HMM map matching and must not be quoted as reflecting it.** Ablation C used `nearestPointOnSegments` (the algorithm §2 Stage 4 now says is replaced) — not `HmmMapMatcher.kt`. `pipeline_eval.py` has not been re-run since HMM map matching was built (2026-09-26). Do not imply the HMM work improved these figures until it's actually been re-measured — re-running ablation C (or a new ablation D) with `HmmMapMatcher.kt` in place of `nearestPointOnSegments` is the immediate next step, tracked in §15.

---

## 5. Technical Stack

### On-Device App
- **Native Kotlin, Android** (rewritten 2026-09-24/25 from React Native bare CLI — see the 2026-09-25 update note at the top of this document; `app/` no longer exists in the repo)
- MapLibre Android SDK (native) with offline OSM MBTiles, plus offline map-pack downloading (`OfflineMapPackRepository.kt`)
- Android `SensorManager` directly (replaces react-native-sensors), TFLite Android API with NNAPI/GPU/CPU delegate fallback (replaces react-native-fast-tflite)
- No JS runtime — standard Android/Kotlin compilation, ART bytecode

### ML Pipeline
- Python, TensorFlow/Keras, NumPy, Pandas
- filterpy (UKF reference), OSMnx
- TFLite (dynamic-range quantization)

### Dataset
- IO-VNBD — Onyekpe, Palade, Kanarachos & Szkolnik, *Data in Brief* 2021
- 72 synchronised S/V pairs used (of 564 total files, 30–40 GB full set)
- CSV encoding: Latin-1 (not UTF-8 — already handled in data_loader.py)
- Session-reset bug: `S-M.csv` TIME SINCE START resets mid-file at row 44,226 — `data_loader.split_sessions()` handles this

### Architecture Decision Log

| Chose | Over | Why |
|---|---|---|
| React Native (original choice, Sept 2026) | Flutter | At 10 Hz, framework isn't the bottleneck; team velocity is |
| **Native Kotlin (2026-09-25 revision)** | **React Native** | SIH mentor advice + two concrete, real advantages identified via on-device profiling: (1) foreground-service-backed background GPS/sensor tracking — the RN app had no such setup at all; (2) direct NNAPI/GPU TFLite delegate access. Profiling *disproved* the assumed motivation (no actual RN-bridge performance problem existed — 99.2% of frames rendered in budget under load) — the switch was made anyway for the two real advantages, not a performance panic. See TEST_PLAN.md and the git log around 2026-09-24 for the full migration record. |
| MapLibre + offline OSM | Google Maps SDK | No paid keys; no connectivity dependency |
| TensorFlow | PyTorch | TFLite export is native; avoids PyTorch→ONNX→TFLite conversion |
| UKF | EKF | No hand-derived Jacobians; better large-covariance behaviour during long outages |
| Loosely coupled | Tightly coupled | Android doesn't expose raw pseudoranges reliably across devices |
| MongoDB (spec only) | PostgreSQL+PostGIS | Trip data is document-shaped; PostGIS is the better answer if geospatial queries become central — know this as the fallback answer |

---

## 6. IO-VNBD Dataset — Key Facts

**Say it as letters: I-O-V-N-B-D.**

| Field | Value |
|---|---|
| Full citation | Onyekpe, U., Palade, V., Kanarachos, S., Szkolnik, A. "IO-VNBD: Inertial and Odometry benchmark dataset for ground vehicle positioning." *Data in Brief* 35, 106885 (2021). |
| DOI | 10.1016/j.dib.2021.106885 |
| Total files | 564 |
| S files (phone-side) | 241 — accel, gyro, magnetometer, GNSS. **The question.** |
| V files (vehicle-side) | 323 — wheel speeds, speedometer, steering angle, gear, RPM. **The answer key.** |
| Recording vehicle | Ford Fiesta |
| Recording locations | UK, Nigeria, France |
| Total driving time | ~100 hours |
| Dataset size | 30–40 GB full |
| Column layout variants | 6 different schemas across files |

### Critical gotchas

- **Axis naming:** Some files name gyro axes **X/Y/Z**, others **Yaw/Pitch/Roll** — not interchangeable; mismatched axes silently poison training data. All 72 synchronised-tree files are Structure 1 (Yaw/Pitch/Roll), which sidesteps this.
- **Session resets:** At least one S file (`S-M.csv`) concatenates multiple recording sessions — TIME SINCE START resets backward at row 44,226. Always split sessions before windowing; do not use boolean time filters (`df[df.time <= cutoff]`) — use row-position slicing after finding the boundary.
- **Memory:** 30–40 GB will not fit in RAM. Use streaming loader. All 15,674 windows (after materializing into memory once) are well under 100 MB.
- **Data leakage:** V-file speed is ground truth for training **only**. It must never reach the model at inference or during simulated blackout evaluation. Be ready to state this unprompted — it's what a sharp examiner probes.
- **Train only on synchronised tree:** The Unsynchronised tree has no row-level time alignment between S and V files. Using it requires timestamp interpolation, which is real work and wasn't worth it for the prototype. Revisit for training data expansion.

---

## 7. Prior Art & Competitive Analysis

### 7.0 Bottom Line — Read Before the Room

1. **The <10% drift target is lenient by 2025 standards.** Don't present it as a hard target you're straining toward — present it as the PS floor. The state of the art clears it by an order of magnitude. AI-IMU achieves 1.10% on KITTI. AVNet/DMDVDR achieves 0.4% in a parking lot and 0.64% through a 578 m tunnel.

2. **DHRUVA's speed model is 5–12× behind the field.** val MAE 3.75 m/s vs. OdoNet 0.315 m/s, CarSpeedNet 0.72 m/s, AVNet ~0.5 m/s. This is the highest-leverage number to improve.

3. **The exact system you designed already exists as a 2025 journal paper.** AVNet/DMDVDR (Qian et al., *Satellite Navigation*, June 2025) is smartphone-IMU-only vehicular dead reckoning with a learned velocity pseudo-measurement, learned attitude pseudo-measurement, learned filter-noise adapter, NHC as a filter measurement, and an invariant EKF — that is DHRUVA's Stages 1–3, published, with better numbers. **Know this paper before a judge tells you it exists.**

4. **DHRUVA's genuine differentiator is not the algorithm — it's that yours runs.** Every comparable paper below is offline Python post-processing on recorded logs. DHRUVA is a signed Android APK doing on-device TFLite inference, offline MapLibre MBTiles, live sensor streams, road snapping, covariance-derived confidence radius, i18n, and a standalone edge engine. Nobody in this literature shipped a running app. That is what to lead with.

5. **At least one rival SIH team on PS 26168 has a public repo** (`github.com/Siddharth95670/AI-ML-IDR-System`) claiming 2.43–4.02% drift over 443 blackout scenarios on IO-VNBD with HMM/Viterbi map matching and ONNX/TFLite export. Their numbers have a visible methodological red flag. Assume judges have seen comparable claims.

---

### 7.1 The IO-VNBD Research Family (Onyekpe et al.)

**IO-VNBD itself** — Onyekpe et al., *Data in Brief* 2021. The dataset DHRUVA trains on.

**Deep INS Displacement Learning** — Onyekpe et al., *Applied Sciences* 2021 (DOI: 10.3390/app11031270). Bi-LSTM + attention on IO-VNBD phone-side data for position displacement estimation. Train/test on IO-VNBD synchronised subset. Trained end-to-end on displacement, not speed — different output target than DHRUVA.

**WhONet** — Onyekpe et al. (Coventry University, York St John). Wheel Odometry Neural Network — learns to correct wheel-speed uncertainties for GNSS-denied positioning. Up to 93% reduction in positioning error vs. the physics model baseline after 180 seconds of GNSS outage. **Uses V-file data (wheel speeds), not phone IMU** — not directly comparable to DHRUVA's phone-only constraint.

**R-WhONet** — Extends WhONet with transfer learning across vehicles/conditions. Demonstrates that training data from one vehicle configuration can transfer with fine-tuning.

---

### 7.2 IMU-Only Vehicle Speed Estimation Field

This is the most crowded adjacent field and where DHRUVA's current model is weakest.

| System | Architecture | Dataset | Speed MAE / Error | Notes |
|---|---|---|---|---|
| **DHRUVA (current)** | Conv1D×2 + LSTM(64) | IO-VNBD (72 pairs) | **3.75 m/s (13.5 km/h)** | 10 s window; first-pass, not tuned |
| **OdoNet** (Wang et al.) | 1D CNN pseudo-odometer | Custom multi-vehicle | **0.315 m/s** | Smartphone IMU; accel-only in some variants |
| **CarSpeedNet** (Or, arXiv 2024, v4 Aug 2026) | BiLSTM + Conv1D | 13.2 hrs custom | **0.72 m/s MAE (4 s window)** | Accel-only; 178k params; 0.68 MiB; no gyro needed |
| **AVNet** (Qian et al., 2025) | CNN+GRU (attitude) + CNN+GRU (velocity) | Custom parking/tunnel | **~0.5 m/s mean abs velocity error** | Part of DMDVDR framework |
| **LSTM+attention** (2025 paper) | LSTM + attention | Smartphone | **0.38 m/s RMSE** | Best single-number result found in this field |
| **Freydin & Or** (*IEEE Sensors Letters*, 2022) | LSTM | Smartphone IMU | **~2 m/s** | Earlier work from same CarSpeedNet author |
| **DeepSpeedometer** / **Cortés/Solin/Kannala** | Various DNN | Custom | Varies | Multiple architectures; see full prior-art doc |
| **DeepVIP / XDRNet** | LSTM-based | Smartphone | Competitive | Indoor vehicle + pedestrian |

---

### 7.3 Learned Kalman Filtering / Full Dead-Reckoning Systems

**AI-IMU Dead-Reckoning** — Brossard, Barrau, Bonnabel. *IEEE Transactions on Intelligent Vehicles*, 2020.
- IMU-only wheeled vehicle dead reckoning
- Invariant EKF (IEKF) + deep neural network for dynamic noise covariance adaptation
- Tested on KITTI odometry dataset
- **1.10% translational error, 0.23 deg/m rotational error**
- IMU includes bias states; NHC as pseudo-measurements
- **Not smartphone-grade IMU; not a running app**

**AVNet / DMDVDR** — Qian, Lin, Niu et al. *Satellite Navigation* **6**, 15 (June 2025). DOI: 10.1186/s43020-025-00168-7
- Smartphone IMU only — closest published system to DHRUVA's exact scope
- AVNet: CNN+GRU learns attitude pseudo-measurements + velocity pseudo-measurements simultaneously
- Data-driven filter parameter adapter (learns noise covariance dynamically)
- Invariant EKF (InEKF) as the fusion backbone
- NHC implemented **correctly** as filter pseudo-measurement
- **0.4% relative horizontal translation error** (parking lot average)
- **0.64% final drift through a 578 m tunnel** (55 s GNSS outage)
- Custom dataset (not IO-VNBD); evaluated in controlled environments
- **Published code available**; not a running app
- This paper is the single most important piece of prior art for DHRUVA's judges to be aware of

**RINS-W** — Gyro-aided inertial navigation with learned corrections. Extends AI-IMU family.

**OriNet / Gyro-denoising works** — Deep learning for gyroscope bias correction and denoising. Related line of work to Stage 1 improvements.

---

### 7.4 Map Matching

**Newson & Krumm, "Hidden Markov Map Matching Through Noise and Sparseness," ACM SIGSPATIAL 2009.**
- The canonical HMM + Viterbi map-matching reference
- Emission probabilities from GPS error distribution; transition probabilities from road graph topology
- Finds the most likely *sequence* of road segments, not the most likely individual snap
- **DHRUVA now implements this** (`HmmMapMatcher.kt`, built 2026-09-26) — online-scoped: straight-line transition cost as a proxy for road-network path distance (no local routable graph to path-search over), single-step Viterbi instead of a fixed-lag backpointer trellis. See §2 Stage 4 for the full scoping note and why that reduction is the correct one for a live 10Hz app, not a corner cut.

---

### 7.5 Patents & Commercial Products

| System | Key claim | Relevance |
|---|---|---|
| **TDK InvenSense IPL** | Proprietary dead-reckoning library | Commercial black-box; no published accuracy on IO-VNBD |
| **TDK Coursa Drive** | Claims <0.2% drift | No peer-reviewed methodology; used in OEM integrations |
| **STMicro misalignment patents** | Phone mounting compensation methods | Covers PCA-style alignment approaches |
| **US 8,204,684** | Dead reckoning for portable devices | Background patent on phone-based DR |
| **u-blox / Quectel / Furuno DR receivers** | Hardware-assisted dead reckoning | Different class — hardware-level, not software-only smartphone |

No new patent filings from any of these vendors were found in the September 2026 research pass.

---

### 7.6 Rival SIH26168 Teams

| Team / Repo | Claimed Architecture | Claimed Numbers | Red Flags | Source |
|---|---|---|---|---|
| **Siddharth95670 / AI-ML-IDR-System** | EKF-based fusion, model directory, HMM/Viterbi map matching (claimed), ONNX/TFLite export | 2.43–4.02% drift across 443 GNSS outage segments over 7 IO-VNBD drives (claimed) | Their raw-IMU baseline reportedly outperforms their AI-aided pipeline in places — physically implausible; their `results/` directory (dated 2026-09-05) contains evaluation artifacts but detailed CSVs/plots were not independently verified in our research pass | github.com/Siddharth95670/AI-ML-IDR-System |

No additional public SIH26168 team repositories or showcase pages were found beyond this one in the September 2026 research pass. ~500 total competing teams — most likely keep repos private pre-nationals.

---

### 7.7 Updated Field Comparison vs. DHRUVA

| Stage | DHRUVA (measured, code-verified) | Field benchmark | Gap / note |
|---|---|---|---|
| Speed estimation (smartphone IMU) | 3.75 m/s MAE (13.5 km/h) | CarSpeedNet: 0.72 m/s; OdoNet: 0.315 m/s; AVNet: ~0.5 m/s | DHRUVA 5–12× worse |
| Full-pipeline drift | **~24% median, ~13% of blackouts <10%** (2026-09-27, 341 held-out 60 s blackouts, `ml/drift_benchmark.py`; the old 105.3% was a units bug) | AVNet/DMDVDR: 0.4% (parking lot), 0.64% (578 m tunnel) | Real, honest gap — 2 orders of magnitude behind; largely explained by no bias states/NHC and the UKF's crash-safety covariance floor (§4.1) |
| Standalone edge-engine drift (no filter/map) | **47.8%** | Rival SIH team (full pipeline): 2.43–4.02% | Incomparable metrics — do not present side by side |
| IMU-only dead reckoning ceiling (research) | N/A | AI-IMU: 1.10% on KITTI (automotive IMU, not smartphone) | Sets the outer bound |
| Running app deployment | **Yes — signed APK, on-device TFLite, offline maps** | All published papers: offline Python post-processing only | DHRUVA's genuine differentiator |

---

## 8. Ranked Research Gaps — What to Claim and How

These are the 4 sharpest, most defensible research contributions DHRUVA can credibly own. Ranked by judge-room impact and achievability.

### Gap 1 — Full-pipeline drift measurement — ✅ DONE (measured 2026-09-17)

**What the literature doesn't address:** AVNet/DMDVDR and the rival SIH team publish full-pipeline numbers; DHRUVA previously had only a standalone edge-engine figure. This was the single question judges would ask first.

**What was done:** Built `ml/pipeline_eval.py` — runs the exact deployed pipeline (a verified Python port of the real UKF, `ml/ukf.py`, fed the real trained model's velocity at real per-tick cadence) against a simulated 60s GNSS blackout on real IO-VNBD data. Reports along-track error, cross-track error, final displacement, drift%, and time-to-reacquisition across 3 ablations (a 4th "complete pipeline w/ NHC" ablation from the original scoping was dropped — NHC isn't implemented anywhere in the app, see the corrected claim in §2 and the Discrepancy Log). Full results and the (genuinely interesting) reason the UKF scores worse than naive dead reckoning are in §4.1.

**Judge framing:** *"Across 341 simulated one-minute GNSS blackouts on held-out IO-VNBD recordings, our median drift is about 24%, and about 13% of blackouts already meet the <10% target. We say plainly that the median does not yet. We can also say exactly why: the learned speed estimate is about 13 km/h off on average, and there are no IMU bias states or non-holonomic constraint in the filter yet. Heading, which used to dominate the error, is now carried by the gyro from the last GPS course instead of the in-car magnetometer."* (Corrected 2026-09-27; the earlier "105%" answer came from an evaluation units bug.)

**Next-level follow-up (not yet done):** re-run across several IO-VNBD sessions and blackout durations/locations (curvier routes especially, to give ablation C's route-snap something real to correct) rather than the single file/window measured so far, and investigate whether the covariance floor value (7.0 m²) can be tuned down for good-GPS-quality conditions without reintroducing the 2026-09-07 collapse failure mode.

### Gap 2 — Phone-placement and cross-device robustness (1–3 weeks)

**What the literature doesn't address:** CarSpeedNet's own authors flag phone orientation, cross-device robustness, and bias as unaddressed. AVNet/DMDVDR's headline numbers come from controlled, aligned environments — not arbitrary dashboard mounting across many vehicles and phone models.

**What DHRUVA needs to do:** Collect or hold out phone orientation/vehicle combinations from IO-VNBD. Report speed MAE broken down by orientation, phone model, vehicle type, and road type. Compare fixed alignment, PCA alignment, and augmentation strategies. The finding — positive or negative — is publishable.

**Judge framing:** *"Our model is evaluated the way it will actually be used — on a dashboard at whatever angle the driver put it, not on a carefully aligned fixture."*

### Gap 3 — GNSS re-acquisition without position jump (1–2 weeks)

**What the literature doesn't address:** Steady-state drift during blackout is the reported metric everywhere. The transition moment — when GNSS returns after a long outage and the first fix may disagree by tens of metres — is not evaluated by any paper in this field, including AVNet/DMDVDR and the rival team.

**What DHRUVA needs to do:** Implement a gated/soft-reacquisition policy: innovation-based (Mahalanobis-distance) gating of the first fix, covariance inflation for weak first fixes, short hysteresis period before applying full correction. Evaluate jump distance, recovery time, and post-reacquisition error vs. hard reset and ordinary UKF update.

**Judge framing:** *"We don't just survive the tunnel — we don't teleport when we exit it. That's the defect users actually see."*

### Gap 4 — NavIC-aware offline framing as India-specific contribution (days–1 week)

**What the literature doesn't address:** No published dead-reckoning paper foregrounds NavIC's current operational failure as a motivation for phone-IMU-only fallback. This is a genuinely new India-specific framing.

**What DHRUVA needs to do:** Cite the Lok Sabha statement (NavIC: 3 of 4 required satellites operational as of 2026) and the 2026 Remote Sensing Letters paper documenting NavIC's smartphone access barriers. Reframe "GNSS blackout" in all pitch materials to explicitly include NavIC unavailability as a systemic condition, not just a tunnel edge case. No new modeling required — this is a pitch-level and documentation task.

**Judge framing:** *"The outage we're solving for isn't hypothetical — it's happening at the constellation level in India right now."*

---

## 9. SIH 2026 Judging Criteria (What Actually Gets Scored)

SIH does not score primarily on accuracy numbers. The rubric weights the following factors roughly equally:

| Factor | Weight | What judges actually check |
|---|---|---|
| Innovation / Novelty | 20–25% | Is this genuinely different from existing solutions? Unique architectural thinking? |
| Technical Implementation | 20–25% | Does it work? Live demo doesn't crash. Architecture is sound. |
| Impact / Usefulness | 20–25% | Real users? Quantifiable impact? India-specific relevance? |
| Demo / Presentation | 15–20% | Confident, clear, under time. Live demo works first try. Real data. |
| Completeness | 10–15% | End-to-end flow. Not just a mockup. |

**Unwritten criteria:** team energy, narrative ("we built this because real Indian drivers face this problem"), polish, mobile-readiness (judges check on their own phones).

**Deliverables the official SIH portal requires:** Source code (GitHub link), README with setup, architecture doc (max 2 pages), demo video (max 2 minutes). These are the minimum to not be disqualified.

**DHRUVA's highest-scoring features for judging:** (1) working signed APK, (2) offline map packs, (3) confidence radius from covariance, (4) NavIC framing, (5) live vs. rival teams who likely only have slides.

---

## 10. Known Gaps — Honest Inventory

### 🔴 Must resolve before any judge presentation

1. ~~**No full-pipeline drift number.**~~ **Resolved 2026-09-17** — measured at 105.3% (see §4.1). Still worse than the <10% target and worse than 47.8%; the honest number, with an honest, presentable explanation, beats no number.
2. **"Zero network calls" claim is false.** Fix the pitch or fix the code. Do not leave this as an improvised answer in Q&A.
3. ~~**215 tests claim is disputed.**~~ **Resolved 2026-09-25, updated 2026-09-26** — see the corrected Discrepancy Log entry: 99 real, currently-passing, live-verifiable tests in `dhruva-kotlin/`. Quote that number, not 215.

### 🟡 Should resolve before nationals

4. ~~**No CI running the Kotlin tests yet.**~~ **Partially resolved 2026-09-26** — `.github/workflows/ci.yml`'s new `kotlin` job runs `testDebugUnitTest` (82 JUnit tests) on every push/PR, no emulator needed. `connectedAndroidTest` (the 17 instrumented tests) still needs `reactivecircus/android-emulator-runner` wired up — not attempted, real remaining gap.
5. ~~**Gyro-less fallback absent from code.**~~ **Resolved as part of the Kotlin rewrite (2026-09-24/25)** — see the corrected status table above. `TrackingService.kt` detects gyro absence and falls back to `routeHeadingNear()`-constrained heading.
6. **NHC not implemented as a textbook filter pseudo-measurement.** See the note directly below this list for why this wasn't attempted in the rewrite, and what it would actually take.
7. **UKF has no classical IMU bias states.** State is `[x, y, v, b]` — `b` is the speed model's bias, not an IMU bias; see the corrected status table above and the note below.
8. **Speed model 5–12× behind field.** 3.75 m/s MAE vs. 0.72 m/s (CarSpeedNet). Window length (10 s) is 2.5–10× longer than field standard (1–4 s).

### 🟠 Nice to have

9. **Full int8 TFLite quantization.** Currently dynamic-range only. LSTM unroll was needed to get TFLite working at all; full int8 may re-trigger the same issue — verify before attempting.
10. ~~**HMM/Viterbi map matching.**~~ **Resolved 2026-09-26** — see the corrected status table above and §2 Stage 4. Online-scoped (straight-line transition cost, single-step Viterbi), not full offline Newson-Krumm; that scoping is documented, not silently narrowed.
11. **Backend.** Zero code exists. Judges evaluating the core navigation tech probably don't expect a backend. Deprioritize unless explicitly required.
12. ~~**iOS parity.**~~ **Moot as of the 2026-09-25 Kotlin rewrite** — the app is now native Android Kotlin by deliberate choice (mentor advice, see the 2026-09-25 update note at the top of this document), not cross-platform RN. Do not claim or imply iOS support in any pitch material; there is no iOS target anymore.
13. **Structure 3/4 data expansion.** 72 synchronised IO-VNBD pairs is the current training set. Structure 3/4 axis ambiguity needs resolution before mixing in more data.

---

> **Why NHC, classical IMU bias states, and the adaptive GNSS-noise network still aren't built** — updated 2026-09-26: this note originally grouped HMM/Viterbi map matching in with these three; HMM has since been built (see §2 Stage 4 and the corrected status table above), because it was correctly identified as the highest-leverage, most bounded of the four gaps, unlike the other three:
>
> - **NHC and classical IMU bias states** both presuppose a filter that strapdown-integrates raw IMU vectors into an independent 2D/3D velocity state, where lateral/vertical components and accelerometer bias are real quantities to constrain or estimate. This filter doesn't do that — `predict()` propagates from `heading` (a compass reading) and scalar `v` (from GPS or the trained speed model), never touching raw accelerometer/gyroscope integration. Retrofitting either textbook technique means redesigning the process model into full strapdown mechanization: a different filter, not an addition to this one. That's a multi-week rewrite of the single most load-bearing, already-validated component in the app (5/5 self-test scenarios, including the specific 2026-09-07 covariance-collapse and directional-bias regressions). The risk/reward doesn't clear the bar — a destabilized filter is worse than an honestly-scoped gap.
> - The **adaptive GNSS-noise network** is an open literature problem this doc's own §8 estimates at 1–3 weeks, requiring new evaluation data/methodology, not just code. Rule-based noise thresholds (already built, and reasonably tuned) are the honest current state — see §2 Stage 3 and the status table above. HMM map matching turned out to be more tractable than this despite a similar original estimate, because it could reuse this app's existing road-geometry-querying and coordinate-transform infrastructure almost entirely — the adaptive noise network has no equivalent head start.
>
> **If asked in Q&A:** *"We closed HMM map matching because it was the most bounded of the four — it could build directly on infrastructure we already had. The other three (NHC, IMU bias states, adaptive noise) all require either redesigning the core filter's process model or genuinely new research-grade work, and we made a deliberate call not to risk the one component we've validated most carefully under deadline pressure. We'd rather ship a filter we can defend than one we changed and didn't have time to re-verify."* This is consistent with this document's own Communication Rules (§12): don't claim what isn't measured.

---

## 11. Q&A Preparation

### "Where is the AI? This looks like classical engineering."
Trained models exactly where classical methods fail — velocity with no speedometer (no closed-form equation exists), and noise covariance (conventionally guessed once, poorly). Classical everywhere the problem is already solved, because a proven method defends better than a network you'd have to justify. This is an intentional architectural choice, not a gap.

### "Why not one end-to-end neural network?"
Needs far more data than IO-VNBD provides, wouldn't transfer across the sensor grades the problem statement requires (phone MEMS *and* FOG-grade), and gives no uncertainty estimate — which is required for the confidence radius.

### "How do you meet the <10% drift benchmark?"
Not with sensors alone. The road-network constraint is what closes the gap. IMU + UKF bounds error growth; HMM map matching (built 2026-09-26 — real Viterbi decoding, not nearest-point snapping, see §2 Stage 4) bounds cross-track error independently by finding the most likely *sequence* of road positions rather than the nearest individual point every tick.

### "What's your actual measured drift?"
Two numbers, both real: standalone edge engine (heading-only, no filter, no map matching) is **47.8%** on one IO-VNBD session, vs. 10,978% naive double-integration baseline on the same file. The full deployed pipeline (real UKF, GNSS-aided, simulated 60s blackout) measures **105.3%** — worse, honestly, and we know why: our filter carries real pre-blackout tracking lag from a deliberate crash-safety covariance floor, plus it has no IMU bias states and no non-holonomic constraint yet. **Both figures predate the HMM map-matching implementation and need re-measurement before being quoted as current** — say this plainly if asked whether map matching improved the number; the honest answer as of this writing is "not measured yet, that's the next step." We'd rather show a number we understand (or say plainly it hasn't been re-run) than one we can't defend.

### "What stops the learned velocity from drifting?"
Per-window regression, not integration — errors do not accumulate across windows. Filter bias states (when added) will absorb systematic offset. Map matching bounds cross-track error independently.

### "What happens if the phone has no gyroscope?"
Target market acknowledgment: many budget Android phones have no gyro. The design calls for a Tier 3 fallback (accel-only, route-constrained dead reckoning). **This is not yet built.** Honest answer: *"We detect gyro absence via SensorManager.getDefaultSensor() returning null. The full fallback is designed and the detection is in place; we are building the route-constrained propagation mode."* Do not claim it works until it does.

### "How do you handle GNSS re-acquisition after a long tunnel?"
The filter's covariance grows during the outage. On re-acquisition, a weak or displaced first fix is handled by the deficit handler — large uncertainty means the filter eases across rather than snapping. The adaptive noise network (when built) will further down-weight the first weak fix. The goal is no visible teleport on tunnel exit.

### "Why not tight coupling?"
Android does not expose raw GNSS pseudoranges reliably across devices. Tight coupling would require platform-specific native code for each chipset. Loosely coupled is the pragmatic choice given the target device diversity.

### "Have you compared to AVNet/DMDVDR?"
Yes. AVNet/DMDVDR (Qian et al., *Satellite Navigation*, June 2025) is the closest published comparable — smartphone IMU only, learned attitude and velocity measurements, invariant EKF, 0.4% parking-lot drift. The critical difference: it is offline Python post-processing on recorded logs. DHRUVA is a running Android application with offline maps, live routing, and an edge-deployable standalone engine — the research-to-deployment gap that published systems have not closed.

---

## 12. Communication Rules (Non-Negotiable)

- **Never state an unmeasured result.** Whatever the demo shows is what you say.
- Say **Unscented Kalman Filter** — not Kalman Filter.
- Say **GNSS** — not GPS. (NavIC and Galileo are also GNSS; "GPS" is one constellation.)
- Say **velocity observation** — not "speed prediction." It enters the filter as a measurement; that framing is architecturally correct and defends better.
- **Two** trained models in the full design. (Current reality: one trained and deployed; adaptive noise network is spec only.)
- If a term can't survive a follow-up question, don't use it.
- **Zero network calls during navigation** → correct this to: **zero network calls during positioning** (routing and search still require connectivity unless pre-cached).
- The confidence radius is "sized from the filter's own covariance" — not "calculated," not "estimated," not "predicted." It is a direct output of filtering.

---

## 13. Terminology Reference

| Term | Plain meaning |
|---|---|
| Dead reckoning | Position from last known point + speed + heading + time, no external reference |
| IMU / MEMS | Motion sensor package / the cheap phone-grade class |
| GNSS | Umbrella for GPS, Galileo, NavIC, BeiDou. Not the internet — receive-only, works in airplane mode |
| NavIC | India's own satellite navigation constellation. Currently: only 3 of 4 required satellites operational (as of March 2026 clock failure on IRNSS-1F) |
| Drift | Error accumulating over time |
| Sensor bias | Constant offset in readings; harmless alone, catastrophic once integrated |
| Quadratic error growth | Double-integrating a biased signal → error ∝ t² |
| Covariance | The filter's own uncertainty estimate — what the confidence radius displays |
| Predict / update | Filter's two half-steps: propagate from IMU (uncertainty grows) / correct from measurement (uncertainty shrinks) |
| Multipath | Satellite signal arriving via building bounces; causes wrong position in urban canyons |
| Viterbi | Finds the single most likely *sequence* of hidden states from noisy observations |
| Non-holonomic | Constrains *how* you can move, not *where* you can end up. A car cannot slide sideways |
| int8 quantization | Weights stored as 8-bit ints instead of float32 — ~4× smaller, faster, <1% accuracy cost |
| MBTiles | Single file of pre-rendered map tiles, read from local storage — no internet required |
| Loosely coupled | Fusing the GNSS position/velocity solution rather than raw pseudoranges |
| UKF | Unscented Kalman Filter — handles non-linear state transitions without Jacobians |
| NHC | Non-holonomic constraint — zero lateral + zero vertical velocity in body frame |
| TFLite | TensorFlow Lite — on-device inference runtime for mobile |
| IO-VNBD | Inertial Odometry Vehicle Navigation Benchmark Dataset — the official SIH26168 training dataset |
| HMM | Hidden Markov Model — for map matching: finds most likely road sequence, not just nearest road |

---

## 14. Files in the Repository

| File | Purpose / Status |
|---|---|
| `DHRUVA_MASTER_KOTLIN.md` | This document — the canonical single source of truth |
| `DHRUVA_PRIOR_ART_AND_COMPETITIVE_ANALYSIS.md` | Full literature map backing §7 — verified 2026-09-09; extended by Perplexity research pass 2026-09-11 |
| `DHRUVA_PERPLEXITY_MASTER_PROMPT.md` | The reusable research prompt used to generate the prior-art analysis |
| `README.md` (ml/) | ML pipeline documentation — **accurate and current** |
| `_TO_BE_DELETED/TEST_COVERAGE_REPORT.md` | **Archived 2026-09-26** (repo cleanup, not deleted). Claimed ~215 tests / ~98% coverage — disputed and superseded; the real, current, live-verifiable count (91 tests) is in this doc's Discrepancy Log. Kept only for historical record. |
| `_TO_BE_DELETED/dhruva_ppt_final.pptx` | **Archived 2026-09-26** (repo cleanup, not deleted) — superseded by `finalppt.pptx`, the current official SIH idea-submission deck. Slide 3 had known inaccuracies; not the active pitch material. |
| `finalppt.pptx` | **Current** official SIH idea-submission deck (added 2026-09-26) — source of the USPs discussed in the top-of-document status section. Tech-stack slide still needs correcting (React Native/Node.js/MongoDB claims don't match the actual Kotlin, no-backend build). |
| `dhruva_explained (1).html` | Plain-language project explainer |
| `dhruva_code_ownership_guide.html` | Code ownership reference |
| `dhruva_master_kotlin.html` | HTML render of this document, with clickable DOI/arXiv/GitHub citation links |
| `ml/edge_engine.py` | Standalone edge-deployable engine — built and validated |
| `ml/ukf.py` | **New (2026-09-17).** Python port of the deployed UKF, used by `pipeline_eval.py` — verified against all 5 of `unscentedKalmanFilter.ts`'s own self-test scenarios (`ml/test_ukf.py`) |
| `ml/pipeline_eval.py` | **New (2026-09-17).** Full-pipeline GNSS-blackout drift evaluation harness — produced the §4.1 numbers |
| `ml/pipeline_eval_results/` | Committed output artifacts (results CSV + plot) from the §4.1 run |
| `ml/data_loader.py` | IO-VNBD streaming loader — built |
| `ml/baseline_position_plot.py` | Naive baseline position plotter — built |
| `app/src/fusion/*.ts` | **Deleted 2026-09-25** — the RN app tree. Superseded by the Kotlin rewrite below; recoverable via git history if the old TS source is ever needed as a reference (last present at commit `d0499ee~1`). |
| `dhruva-kotlin/app/src/main/java/com/dhruvaapp/kt/fusion/UnscentedKalmanFilter.kt` | UKF — verified line-for-line Kotlin port, state `[x, y, v, b]` (`b` = speed-model bias, not classical IMU bias — see the corrected status table above) |
| `dhruva-kotlin/.../fusion/SpeedModelGate.kt` | Stationary gate — built, unit-tested (`SpeedModelGateTest`, 9 cases) |
| `dhruva-kotlin/.../fusion/OrientationFilter.kt` | Orientation — tilt-compensated compass (not Madgwick), unit-tested (`OrientationFilterTest`, 14 cases) |
| `dhruva-kotlin/.../navigation/Routing.kt` | Routing + road snapping — makes live network calls to Overpass/Nominatim/OSRM via OkHttp, unit-tested (`RoutingTest`, 14 cases as of 2026-09-26) |
| `dhruva-kotlin/.../navigation/HmmMapMatcher.kt` | **New (2026-09-26).** Real HMM/Viterbi map matching, online-scoped — see §2 Stage 4. Unit-tested (`HmmMapMatcherTest`, 9 cases) |
| `dhruva-kotlin/.../data/NetworkStatus.kt` | Online/offline connectivity hook gating satellite/terrain/live-traffic features |
| `dhruva-kotlin/.../config/ApiKeys.kt` | TomTom Traffic Flow API key (online-mode live traffic) |
| `dhruva-kotlin/.../voice/VoiceGuidance.kt` | **New (2026-09-26).** Turn-by-turn voice guidance (the tunnel/underpass USP) — Android TextToSpeech driven by the fused position, not raw GPS. Pure maneuver-to-text mapping unit-tested (`VoiceGuidanceTest`, 8 cases) |
| `shareCurrentLocation()` in `MainActivity.kt` | **New (2026-09-26).** One-tap current-position share via Android's native share sheet — the honest substitute for the "family/emergency live visibility" USP (explicitly not the same as continuous tracking, which needs a backend that doesn't exist) |
| `dhruva-kotlin/TEST_PLAN.md` | Per-feature test-case list + Espresso/JUnit source, written as each part of the Kotlin rewrite was verified |

---

## 15. Immediate Next Actions (Ordered by Priority)

0. ~~**Re-run `ml/pipeline_eval.py` with `HmmMapMatcher.kt`**~~ **Retracted 2026-09-26** — see the retraction in the status section above. `HmmMapMatcher` only affects free-roam display snapping, not the fusion pipeline ablation C measures; no re-run is warranted on that basis. If a real percentage evaluation of HMM's road-disambiguation value is ever wanted, it needs a new synthetic multi-road test harness, not a re-run of this script — not attempted, not currently planned.
1. ~~**Produce a full-pipeline drift number**~~ **Done 2026-09-17** — 105.3%, see §4.1. Still just one file, one window — worth re-running across more sessions/blackout durations before treating it as fully representative, but not for any HMM-related reason.
2. ~~**Fix the "zero network calls" pitch claim**~~ **Checked 2026-09-26, found already moot** — searched every currently-live document for the unscoped claim. `finalppt.pptx` (the actual judge-facing deck) never makes it at all. The only two files that mention "zero network calls" (`dhruva_code_ownership_guide.html`, `DHRUVA_PERPLEXITY_MASTER_PROMPT.md`) already scope it correctly ("sensor fusion and the speed model run... with zero network calls" — true, and explicitly not a claim about search/routing) or list it as a known acknowledged gap. `DHRUVA_PROJECT_CONTEXT.md`, the doc this item originally referred to, no longer exists (deleted with the RN tree, 2026-09-25). Nothing to fix — `Routing.kt` still makes the same live Overpass/Nominatim/OSRM calls `routing.ts` did, and that's fine, since nothing live claims otherwise.
3. **Reframe GNSS blackout to include NavIC outage** — add the Lok Sabha disclosure and the 2026 NavIC smartphone paper as cited context in all pitch materials. **Citations verified 2026-09-26 (real sources, not fabricated), not yet added to `finalppt.pptx` itself:**
   - Lok Sabha, 25 March 2026 (Dr. Jitendra Singh, MoS PMO, answering a parliament question on the NavIC satellite system): "Total number of NavIC satellites launched are eleven; out of these eight satellites are functional... Three satellites are broadcasting navigation signals and five satellites are capable of broadcasting signals for one-way messaging." — https://www.pib.gov.in/PressReleaseDetail.aspx?PRID=2244977&reg=1&lang=1 (PIB directly returns 403 to automated fetches; corroborated via a globalsecurity.org PIB mirror with matching date/minister/quote — this is the citable primary source, use it, not the mirror).
   - "Unlocking NavIC on smartphones: a technical reality check for GNSS researchers," *Remote Sensing Letters*, Vol 17, No 1, 2026 (author(s) not confirmed here — check the DOI page directly before quoting a byline to judges). DOI: 10.1080/2150704X.2025.2605287 — https://www.tandfonline.com/doi/full/10.1080/2150704X.2025.2605287. Documents fragmented chipset/firmware NavIC support and Android GNSS API's lack of standardized NavIC identifiers, even on nominally NavIC-capable hardware.

   **Not added to `finalppt.pptx` Slide 6 ("References and Evidence")**: that slide's 4 existing reference items already fill the vertical space almost exactly (item 4's content box ends ~0.16" above the footer, with `SHAPE_TO_FIT_TEXT` auto-sizing — adding a 5th item's worth of text would grow that box downward into the footer). No LibreOffice is available in this environment to visually verify a fix, and a visible text overlap on the actual judge-facing deck would be worse than the citation being missing. Fitting it in needs either a human editing directly in PowerPoint with visual feedback, or a deliberate resize/reflow of the existing 4 items first — not a blind edit.
4. ~~**Resolve the gyro-less fallback**~~ **Done as part of the Kotlin rewrite (2026-09-24/25)** — see the corrected status table above.
4b. ~~**Build voice guidance (USP #1)**~~ **Done 2026-09-26** — see the status section above and `VoiceGuidance.kt`. Not yet confirmed audible on a real device with volume up — a quick sanity check, not a build task.
5. ~~**Get one CI job wired**~~ **Done 2026-09-26** — `.github/workflows/ci.yml`'s new `kotlin` job runs `./gradlew testDebugUnitTest` (all 82 JUnit tests) on every push/PR to `main`. Also fixed `dhruva-kotlin/gradlew`'s git file mode (was `100644`, not executable — would have failed on the Linux runner; `chmod +x` added as a CI step too, belt-and-suspenders). The 17 instrumented tests still need a real/emulated device (`connectedAndroidTest` + `reactivecircus/android-emulator-runner`) — that half is still open, not silently dropped.
6. **Evaluate phone-placement robustness** — hold out orientation/vehicle combinations and report speed MAE breakdown. Still open.
7. **Implement NHC as a pseudo-measurement** — still open; see the corrected "why not" note above (architectural mismatch with the current filter design, not just unprioritized).
8. **Add IMU bias states to the UKF** — still open, same reasoning as item 7. Note: the UKF's 4th state `b` (added since this list was first written) is the *speed model's* bias, not a classical IMU bias — see the corrected status table.
9. **Investigate the covariance floor's tuning tradeoff** — `updateGpsPosition()`'s `P >= 7.0 m²` floor (added for the 2026-09-07 crash) is directly responsible for the ~33m live-tracking lag found in §4.1. Check whether it can be lowered for good-GPS-quality conditions (e.g. floor scaled by recent GPS accuracy) without reintroducing the collapse failure mode — re-run `FusionSelfTestKt`'s `scenario4_stationaryDoesNotCollapseCovariance` (`dhruva-kotlin/app/src/test/java/com/dhruvaapp/kt/fusion/FusionSelfTestKt.kt`) against any candidate change. Still open.
