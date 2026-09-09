# DHRUVA Roadmap — Path to SIH Final

**Written:** 2026-09-09
**Updated:** 2026-09-09 — verified against actual code, reframed for research phase
**Horizon:** ~1–2 months to SIH final. District-level round date unconfirmed — plan is front-loaded so the project is demo-safe at any point, not just at a fixed deadline.
**Based on:** full codebase audit of `SlothDevs_DHRUVA` (docs, `app/`, `ml/`, git history) on 2026-09-09, cross-checked line-by-line against the actual source on the same date.

---

## Current phase: RESEARCH, not build

We are not implementing fixes yet. Every item below is a **research question to close out** — reading, verifying, designing, deciding — not a coding task. The reasoning: implementation for any one of these items is roughly a week of work or less once the approach is decided, but getting the research (what's actually true, what the right approach is, what the tradeoffs are) fully nailed down cannot be rushed into a week. Research depth now is what prevents wasted or wrong implementation later.

Nothing in this document should be read as "go build X." Read it as "go find out X, and write down the answer and the reasoning here."

---

## Verification log (2026-09-09)

Every claim below was checked directly against the repository, not assumed. Findings:

| Claim | Status | Evidence |
|---|---|---|
| "Zero network calls" claim is false for search/routing | ✅ Confirmed | `DHRUVA_PROJECT_CONTEXT.md:132` states "Zero network calls during navigation." `app/src/navigation/routing.ts` makes live `fetch()` calls to Overpass (`overpass.kumi.systems`, line 75), Nominatim (`nominatim.openstreetmap.org`, line 239), and OSRM (`router.project-osrm.org`, line 283). |
| No CI exists | ✅ Confirmed | No `.github/` directory anywhere in the repo. `app/package.json` has `"test": "jest"` as a manual-run script only — nothing triggers it automatically. |
| Gyro-less fallback is designed but not implemented | ✅ Confirmed | `DHRUVA_PROJECT_CONTEXT.md` (§7) describes a "Tier 3 fallback (accel only)" detected via `SensorManager.getDefaultSensor()` returning null. Zero matches for this logic anywhere in `app/src` — it exists only as a design paragraph. |
| UKF has no IMU bias states, state vector is `[x, y, v]` only | ✅ Confirmed | `app/src/fusion/unscentedKalmanFilter.ts:220` — `this.state = [x, y, 0]`. Line 27 comment: "full design would add attitude + IMU bias to the state" — explicitly acknowledged as not done. File is exactly 425 lines, matching the original claim. |
| NHC is a post-filter check, not a pseudo-measurement | ✅ Confirmed | `app/src/fusion/README.md:94` — "it's a post-check on the fused output, not a filter pseudo-measurement." |
| Map matching is nearest-snap, not HMM/Viterbi | ✅ Confirmed | `routing.ts` implements `snapToRoute()` / `nearestPointOnSegments()` — plain nearest-point-on-segment geometry. No HMM, Viterbi, or hidden-Markov code anywhere in `app/src`. |
| Backend is zero code, pure spec | ✅ Confirmed | No backend/server directory exists anywhere in the repo. |
| iOS is scaffolded but unvalidated | ✅ Confirmed | `app/ios/` contains only the standard React Native Xcode scaffold (Podfile, `.xcodeproj`) — no evidence of it having been run or tested. |
| Drift figures: 47.8% vs 10,978% naive baseline | ✅ Confirmed | `ml/README.md:70-71` — exact match. |
| Speed model val MAE ≈ 13.5 km/h | ✅ Confirmed | `ml/README.md:149` — "val_MAE ≈ 13.5 km/h." |

**Nothing in the original audit was found to be exaggerated or wrong.** Every specific, checkable claim held up against the real code as of this verification pass.

---

## Where things actually stand (not what the docs say)

`DHRUVA_PROJECT_CONTEXT.md` and `PROTOTYPE_PLAN.md` are stale — they describe a 3-day prototype scope from early September. The real implementation has moved past that:

- Speed-inference model (CNN-LSTM) is **trained and running on-device** via TFLite — val MAE ≈13.5 km/h
- Fusion has already been upgraded from a simple Kalman filter to a full **Unscented Kalman Filter** (425 lines, `app/src/fusion/unscentedKalmanFilter.ts`), after root-causing a real on-device crash
- Edge engine validated on real IO-VNBD data: 47.8% drift standalone vs 10,978% naive baseline
- Real driver UI exists and works: live marker, confidence circle sized from actual filter covariance, offline map packs, search, routing, i18n, road-snapping

**Known gaps** (verified, details below by phase): no backend, "zero network calls" claim is false for search/routing, no CI, ~1 real automated test, UKF has no IMU bias states, map matching is nearest-snap not HMM/Viterbi, no full pipeline drift number yet, gyro-less fallback unconfirmed (now confirmed absent), iOS unvalidated.

---

## Guiding principle

Since the district-level date isn't locked in yet, **treat every phase boundary as a possible demo date.** Phase 0 items are things that would embarrass the project in front of judges if asked about directly — research and resolve the honest answer for those first, regardless of how much runway is left. Everything after that is depth, in priority order. **Research now, build later, once each answer is actually known.**

---

## Phase 0 — Demo-safety research (do this first, ~week 1)

These are the items most likely to come up as a direct judge question. The task right now is to research and decide the answer, not to write the fix.

1. **Research: how to honestly frame the "zero network calls" claim.** Confirmed: `routing.ts` hits Overpass, Nominatim, and OSRM live for search/routing. The *positioning* engine is genuinely offline; routing/search isn't. Research the options — cache routing responses locally per-region vs. explicitly scoping the offline claim to positioning only — and decide which is more defensible before touching the pitch script or slides. **This is the single most likely thing to trip you up in Q&A**, so the answer needs to be decided, not improvised.
2. **Research: what's the real end-to-end drift on the full fused pipeline.** The 47.8% figure in `ml/README.md` is confirmed to be the standalone edge engine only — no fusion, no map-matching applied. Investigate what it would take to produce an actual on-device pipeline (UKF + road snapping) number against a recorded GNSS-outage route, and what the likely result looks like against the <10% target, before committing to running it. Judges will ask "what's your actual drift" — right now there's no defensible answer for the real pipeline, and none should be claimed until it's actually measured.
3. **Research: does a gyro-less fallback tier need to exist, and what's the minimal honest version.** Confirmed absent in code — it's a design paragraph only (`DHRUVA_PROJECT_CONTEXT.md` §7, "Tier 3 fallback"). DHRUVA's target market is budget phones; research whether this needs to become real before a demo, or whether the claim should simply be dropped from the pitch until it exists. Don't leave it as an unverified assertion either way.
4. **Research: what's the minimal CI/self-test wiring that actually protects against regressions.** `selfTest.ts` and `speedModelGateSelfTest.ts` already exist and catch real regressions (they caught the covariance-collapse crash), but they're run manually today (confirmed: no `.github/` directory, no automated trigger) and can silently rot. Research the lightest-weight CI setup (lint + jest + tsc) that would close this gap before deciding to implement it.

---

## Phase 1 — Correctness hardening research (weeks 2–3)

5. **Research: what test coverage the load-bearing math actually needs.** `unscentedKalmanFilter.ts`'s predict/update and `stationaryGate.ts`'s gating logic have zero dedicated tests beyond the self-test scripts (confirmed). These are the components most likely to break silently — research what a meaningful unit-test suite for them would look like before writing one.
6. **Research: how to move the non-holonomic constraint (NHC) into the filter properly.** Confirmed (`fusion/README.md:94`) that NHC is currently a post-filter heading-delta check, not a pseudo-measurement inside the filter. Your own architecture doc (`DHRUVA_PROJECT_CONTEXT.md` §7) already flags this as needed. Research what the pseudo-measurement formulation (zero lateral/vertical body-frame velocity) would actually require in the UKF's measurement model before attempting it.
7. **Research: offline map/routing caching strategy.** Following from item 1 — research region-bounded pre-fetch vs. an explicit "search needs connectivity, driving doesn't" framing, and what each would cost to build and explain, before picking one.

---

## Phase 2 — Depth for the SIH final judging round (weeks 3–5, research only for now)

8. **Research: IMU bias states in the UKF.** Confirmed: state vector is currently `[x, y, v]` only (`unscentedKalmanFilter.ts:220`); the file's own comments (line 27) acknowledge the full design calls for `[position, velocity, attitude, bias]`. Research what adding bias states would actually require — state dimension change, process/measurement model updates, tuning implications — as a real accuracy lever, not cosmetic.
9. **Research: map matching upgrade path.** Confirmed current implementation is nearest-road snapping (`snapToRoute`/`nearestPointOnSegments`), not HMM + Viterbi. Research what an HMM + Viterbi decoder would need (transition model, emission probabilities, road graph representation) — this bounds drift much better in dense urban road networks, which is exactly the demo scenario (tunnels, underground parking, urban canyons).
10. **Research: adaptive GNSS-noise covariance network.** Currently rule-based thresholds. Research what training this would require (data, labels, integration point in the UKF) as a "we went beyond the prototype" talking point, contingent on Phase 0/1 being solid first.

---

## Phase 3 — Polish & completeness research (weeks 5–7, if runway allows)

11. **Research: backend scope, if any.** Confirmed zero code exists (auth, trip history/persistence, model distribution — all spec only). Research whether judges are expected to evaluate a "product" or just the core navigation tech before deciding this is worth any time at all. Likely deprioritize.
12. **Research: full int8 TFLite quantization path.** Currently dynamic-range only, deliberately, to dodge an LSTM conversion risk. Research whether int8 conversion is actually feasible for this model architecture before attempting it. Nice-to-have, not judging-critical.
13. **Research: training data expansion.** Currently 72 synchronized IO-VNBD pairs. Research the Structure 3/4 axis-mapping ambiguity and/or timestamp interpolation options — matters if generalization gets questioned, since that's the model's known weak point.

---

## Phase 4 — If there's time left before SIH final (weeks 7–8)

14. **Research: iOS parity scope.** Confirmed: `app/ios/` is the standard React Native scaffold only, with the TFLite bridge, sensor patches, and offline-pack workaround all validated on Android exclusively. Research what iOS parity would actually require before committing time, and only if the competition explicitly evaluates cross-platform reach.

---

## District-level round checklist

Since the date isn't fixed, this is the bar to clear *before any public demo* — meaning the honest answer must be known, whether or not the underlying fix is built yet:

- [ ] Know whether the offline claim is true or how it's being scoped in the pitch (item 1)
- [ ] Know the real end-to-end drift number for the full pipeline, not just the edge engine (item 2)
- [ ] Know whether the gyro-less fallback works, exists in any form, or isn't being claimed (item 3)
- [ ] Know what it would take to get self-tests running in CI (item 4)
- [ ] Have a cold, confident answer to "what happens if the phone has no gyroscope" and "what's your actual measured drift" — these are the two questions most likely to expose gaps

## What to explicitly deprioritize if time is short

Backend (11), full int8 quantization (12), and iOS parity (14) don't affect the core dead-reckoning thesis judges are evaluating. Research these last, if at all, if the timeline compresses.

---

## Next action

Start the research pass with Phase 0 items 1–4, in order — each is a "find the honest answer" task, not a build task. Item 1 (offline claim) and item 3 (gyro-less fallback) are the fastest to research since the code has already been checked; item 2 (real drift number) and item 4 (CI approach) need a bit more investigation into what's actually feasible before a decision can be written down here.
