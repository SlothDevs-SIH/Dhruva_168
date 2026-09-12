# DHRUVA — Master Deep-Research Prompt for Perplexity

*Paste everything below into Perplexity (Deep Research mode, with the project files/repo attached or accessible). Written 2026-09-11 for the SIH26168 national-round push — DHRUVA competes against ~500 other submissions on the same problem statement, so the ask is precision and differentiation, not a general survey.*

---

## 0. Instructions to you (Perplexity)

You are doing pre-nationals competitive research for a Smart India Hackathon team. Treat this like an investor/judge due-diligence pass, not a student literature review. Rules:

1. **Cite everything** — real paper titles, authors, venues, years, arXiv/DOI links, GitHub repos, patent numbers. If you cannot verify a claim with a real source, say so explicitly instead of inventing one. A fabricated citation is worse than no citation.
2. **Prioritize recency.** We already have a solid literature map dated 2026-09-09 (summarized in §2 below). Your highest-value job is finding what is **new since then** — new papers, new public repos from rival SIH teams, new patents, anything published in the last few weeks. Explicitly flag what's new vs. what confirms what we already have.
3. **Prioritize primary sources** (arXiv, IEEE Xplore, journal pages, USPTO, official GitHub repos) over blogs or summaries.
4. **Where our existing analysis (§2) already has an answer, don't re-derive it from scratch — verify it, extend it, or correct it if wrong.** Don't waste effort re-explaining things we already know cold.
5. Give me a structured report with headers and tables, not a wall of prose. End with a ranked, one-paragraph-each "these are your sharpest differentiators against 500 other teams" section — that's the single most important output.

---

## 1. Project overview (so you have full context)

**Problem statement:** SIH26168, sponsored by ISRO — "AI-ML based Intelligent Dead Reckoning system for seamless navigation." Task: keep a vehicle's position accurate when GNSS (GPS/NavIC/Galileo) is lost (tunnels, underground parking, urban canyons, dense foliage), using only a smartphone's onboard sensors — no OBD-II, no wheel-speed tap, no vehicle connection. Target market is explicitly budget/older Indian vehicles that have nothing but a driver's phone.

**Mandated benchmarks:** dead-reckoning drift under 10% of distance travelled; 10 Hz position updates on mobile; ~200 Hz on a separate edge-deployable engine target (FOG-grade IMU). **Two required deliverables:** (1) a mobile app, (2) a standalone edge-deployable software engine (same trained models, no phone required, for external IMU input).

**Team:** Slothdevs, Team ID F2BC5B. Solution name: DHRUVA.

**Architecture (what's actually built and verified, not just designed):**
- **Stage 1 — Alignment:** Madgwick filter (accel+gyro+mag → orientation quaternion) + PCA over forward acceleration to recover yaw offset (a car only accelerates along one dominant horizontal axis). Classical, not learned.
- **Stage 2 — Speed model (the one trained, load-bearing ML component):** Conv1D ×2 → MaxPool → LSTM(64) → Dense, windowed IMU input (accel + gravity + gyro, 9 channels), 10 s window @ 10 Hz, stride 50. Trained on IO-VNBD (15,674 windows from 72 synchronized phone+vehicle sessions). **Validation MAE ≈ 13.5 km/h (≈3.75 m/s).** Runs on-device via TensorFlow Lite (dynamic-range quantization, not int8).
- **Stage 3 — Fusion:** Unscented Kalman Filter, state vector currently `[x, y, v]` only — **no IMU bias states, no attitude in the state** (a known, acknowledged gap vs. the field standard). Loosely coupled (consumes GNSS position/velocity solution, not raw pseudoranges).
- **Stage 4 — Map matching:** nearest-point-on-route-segment snapping (not HMM/Viterbi — that's designed but not built). Runs both during active navigation and passively while driving with no destination set, using MapLibre's live rendered road layers.
- **NHC (non-holonomic constraints):** implemented as a post-filter heading-delta check, not as a pseudo-measurement inside the filter (the textbook-correct placement, per the literature — known gap).
- **ZUPT-style stationary gate** (`stationaryGate.ts`) prevents false speed reports while parked, but there's no true zero-velocity *update* fed into the filter.
- **UI/product layer:** React Native (bare CLI) Android app, MapLibre GL with offline OSM MBTiles, live position marker at 10 Hz, a confidence radius drawn directly from the UKF's covariance (an honest alternative to a confidently-wrong dot), turn-by-turn guidance that survives GNSS loss because routing/map data is local, destination search pulling real nearby places from OpenStreetMap/Overpass, full i18n across 9 languages, manual-location bootstrap fallback, standalone signed APK (no Metro/USB dependency, statically-bundled Hermes).
- **No backend/database exists in the built prototype** — verified zero hits for mongodb/express/firebase/sqlite in the repo. Positioning is deliberately server-free by design (must work with zero connectivity).
- **Measured numbers that exist today:** standalone edge engine (heading-only integration of the model's velocity, no filter, no map) on real IO-VNBD data: **47.8% drift**, vs. a naive raw double-integration baseline on the same file at **10,978% drift**. **No full-pipeline (UKF + map-matching) drift number has been measured yet** — this is an open item.
- **Test coverage:** 215 tests, ~98% on the app/fusion pipeline, ~95% on the ML pipeline (self-tests catch real regressions, e.g. a covariance-collapse crash that was found and fixed).

**Dataset:** IO-VNBD (Onyekpe, Palade, Kanarachos & Szkolnik, *Data in Brief* 2021) — 564 files, phone-side (S) and vehicle-side (V, ground truth) sensor logs, recorded in a Ford Fiesta across UK/Nigeria/France.

**Known, acknowledged gaps (already identified internally, not blind spots):** speed-model MAE is 5–12× behind published comparables (OdoNet 0.315 m/s, CarSpeedNet 0.72 m/s, AVNet ~0.5 m/s); 10 s inference window is 2.5–10× longer than the field's typical 1–4 s; UKF has no bias states; NHC is misplaced; map matching isn't HMM/Viterbi yet; gyro-less fallback tier is designed on paper only, not built; "zero network calls" claim is false for search/routing (Overpass/Nominatim/OSRM are live-fetched); no CI, tests run manually only; iOS is scaffolded but never run.

**What's believed to be the genuine differentiator (needs stress-testing by you):** DHRUVA is claimed to be the only system in this space that actually *ships as a running app* — every comparable published system (AI-IMU, OdoNet, AVNet/DMDVDR, WhONet, etc.) is offline Python post-processing on recorded logs, not a live on-device implementation with real maps, real routing, and a covariance-derived confidence UI.

---

## 2. What we already know (verify, extend, don't re-derive)

We already have a detailed literature map covering: the IO-VNBD dataset's own research family (Onyekpe et al. — IO-VNBD itself, deep INS displacement learning, WhONet, R-WhONet transfer learning); the crowded IMU-only vehicle speed estimation field (DeepSpeedometer, Cortés/Solin/Kannala, Freydin & Or, OdoNet, DeepVIP/XDRNet, DeepOdo, SdoNet, CarSpeedNet, an LSTM+attention 2025 paper); learned Kalman filtering (AI-IMU Dead-Reckoning, RINS-W, gyro denoising, OriNet); the closest complete system, **AVNet/DMDVDR (Qian et al., *Satellite Navigation*, June 2025)** — smartphone-IMU-only, learned attitude + velocity pseudo-measurements into an invariant EKF, 0.4% drift in parking-lot tests, 0.64% through a 578m tunnel; map-matching classics (Newson & Krumm HMM/Viterbi); commercial/patent prior art (TDK InvenSense IPL, TDK Coursa Drive <0.2%, STMicro misalignment patents, US 8,204,684); and one identified rival SIH26168 team's public repo (`github.com/Siddharth95670/AI-ML-IDR-System`) claiming 2.43–4.02% drift over 443 blackout scenarios, with a flagged methodological red flag (their raw-IMU baseline beats their AI-aided pipeline, which is physically implausible).

**Your job on top of this:**

1. Search for anything published or updated **after 2026-09-09** relevant to any of the above threads — new arXiv preprints, new versions of the Onyekpe/WhONet lineage, new AVNet/DMDVDR follow-ups, new IO-VNBD-based benchmarks.
2. Search specifically for **more public repos, LinkedIn posts, X posts, or hackathon showcase pages from other SIH26168 teams** (search terms: "SIH26168", "SIH 2026 dead reckoning", "AI-ML Intelligent Dead Reckoning ISRO", team names, GitHub topic searches). We need to know who else is at or near the national round on this exact problem statement, and what they're claiming.
3. Verify the AVNet/DMDVDR numbers and the rival team's 2.43–4.02% numbers are still the best public figures on record for this problem, or find anything that beats them.
4. Search for **India-specific or NavIC-specific** dead-reckoning / GNSS-denied navigation research — this PS is ISRO-sponsored and uses "GNSS" (not just "GPS") deliberately; is there any NavIC-specific literature, dataset, or constraint we're missing that would be a strong, India-relevant differentiator?
5. Check whether any of the patents/commercial products cited (TDK, STMicro, u-blox/Quectel/Furuno DR receivers) have newer generations or newer patent filings since the original research pass.
6. Look for any **published national-round or grand-finale SIH judging criteria/rubric** (official SIH website, past years' judging sheets) that would tell us exactly what judges weight — accuracy claims, feasibility, novelty, demo quality, etc. — so the research-gap framing below can be pointed at what's actually scored.

---

## 3. The core ask: sharpen the research gap

Given everything above — what is built (verified, working, with real measured numbers, even where those numbers are currently weak) vs. what is only designed — identify and rank **the 2–4 sharpest, most defensible research gaps DHRUVA can credibly claim to be closing**, specifically ones that:

- Are not already claimed/solved by AVNet/DMDVDR, AI-IMU, OdoNet, WhONet/R-WhONet, or the identified rival SIH team.
- Are achievable as an incremental research contribution in the remaining pre-nationals timeframe (weeks, not months) — not a full re-architecture.
- Would survive a sharp technical judge's follow-up question, i.e. are backed by something real (code, a measured number, a documented design decision), not just a slide claim.
- Ideally combine **novelty in the literature** with **DHRUVA's one clear structural advantage** — that it's a real running on-device system rather than offline post-processing — so the gap being closed is framed as "closing the sim-to-real / research-to-deployment gap for [specific technique]," not "we invented a new algorithm."

For each ranked gap, give: what the literature currently does NOT address (with citation), what DHRUVA would need to do to close it, and one sentence of how to phrase it to a judge without overclaiming.

---

## 4. Output format

1. **Executive summary** (5–8 bullets, judge-room-ready).
2. **What's new since 2026-09-09** — table of any new papers/repos/patents found, each with citation + one-line relevance.
3. **Rival SIH26168 teams found** — table: team/repo, claimed architecture, claimed numbers, red flags if any, source link.
4. **Updated/verified comparison table** of DHRUVA's stage-by-stage numbers vs. field standards (extend the existing one if you have better/newer data).
5. **Ranked research-gap recommendations** (per §3 above) — this is the section to spend the most effort on.
6. **Open questions / things you could not verify** — be explicit about anything you're not confident in.
7. **Full reference list** with links, separated into "confirms existing knowledge" vs. "new finding."
