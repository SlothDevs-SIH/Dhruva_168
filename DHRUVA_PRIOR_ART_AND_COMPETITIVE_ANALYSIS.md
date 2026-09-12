# DHRUVA — Prior Art & Competitive Analysis

**Problem statement:** SIH26168 (ISRO) — AI-ML based Intelligent Dead Reckoning system for seamless navigation
**Prepared:** 2026-09-09 · for the semi-final / district round and SIH final
**Scope:** every significant published line of work on this exact problem, what each achieved, and how DHRUVA compares — plus rival SIH teams on the same PS.

---

## 0. Bottom line up front

Read these five points before anything else. They change what you should say in the room.

1. **This problem is solved in the literature, repeatedly, and better than the benchmark asks.** The `<10%` drift target in the PS is *lenient* by 2025 standards. AI-IMU (KITTI, automotive IMU) reports **1.10%** translational error. AVNet/DMDVDR (2025) — **smartphone IMU only** — reports **0.4%** relative horizontal error in a parking lot and **0.64%** final drift through a 578 m tunnel with a 55 s GNSS outage. Do not present `<10%` as a hard target you're straining toward. Present it as the PS floor, and know that the state of the art clears it by an order of magnitude.

2. **Your Stage 2 (CNN-LSTM speed model) is the single most crowded area in this field, and your current number is well behind it.** DHRUVA's val MAE ≈ 13.5 km/h ≈ **3.75 m/s**. Published comparables on the same task: OdoNet **0.315 m/s** MAE, CarSpeedNet **0.72 m/s** MAE, AVNet **~0.5 m/s** mean absolute velocity error, an LSTM+attention smartphone model **0.38 m/s** RMSE, Freydin & Or **~2 m/s**. You are 5–12× off the field. This is the highest-leverage number in the whole project.

3. **The exact system you designed already exists as a 2025 journal paper.** AVNet / DMDVDR (Qian et al., *Satellite Navigation*, June 2025) is smartphone-IMU-only vehicular dead reckoning with a learned velocity pseudo-measurement, a learned attitude pseudo-measurement, a learned filter-noise adapter, NHC as a filter measurement, and an invariant EKF. That is your Stages 1–3, published, open-sourced, with better numbers. **You must know this paper exists before a judge tells you it does.**

4. **Your genuine, defensible differentiator is not the algorithm — it's that yours runs.** Every paper below is offline Python post-processing on recorded logs. DHRUVA is a signed Android APK doing on-device TFLite inference, offline MapLibre MBTiles, live sensor streams, road snapping, a covariance-derived confidence radius, i18n, and a standalone edge engine. **Nobody in this literature shipped a running app.** That is the thing to lead with, and it happens to be exactly what the PS asks for (mobile app + edge-deployable engine).

5. **At least one rival SIH team on PS 26168 has a public repo claiming 2.43–4.02% drift over 443 blackout scenarios on IO-VNBD, with HMM/Viterbi map matching and ONNX/TFLite export.** Their numbers have a visible methodological red flag you can use (§9). But assume the judging panel has seen comparable claims.

---

## 1. The dataset's own research family (Onyekpe et al.) — closest prior art

IO-VNBD was created *specifically* to benchmark deep learning for GNSS-denied vehicle positioning. Its authors published a series of papers on it. Judges from ISRO who picked this dataset are likely aware of them.

### 1.1 IO-VNBD itself
Onyekpe, Palade, Kanarachos & Szkolnik, *Data in Brief* 35:106885, 2021 (arXiv:2005.01701).

- Recorded in a **Ford Fiesta Titanium** (front-wheel drive) on public roads in the **UK, Nigeria and France**, using a **Racelogic VBOX Video HD2** on the CAN bus plus GPS.
- **~40 hours / 1,300 km** of vehicle (V) data; **~58 hours / 4,400 km** of smartphone (S) data.
- The authors explicitly note **vehicular vibration interference** of roughly **0.15 g** acceleration and **0.08 rad/s** yaw rate, worst on hard brakes and bumps — and note that GRAVITY X/Y/Z columns are supplied *precisely so you can correct the measured acceleration*. (Your `baseline_position_plot.py` already subtracts gravity — good, and now you can cite why.)
- The authors also state the smartphone **sensor axes were deliberately aligned with the vehicle** and that the phone recording only *approximates* the car's true motion.

> **Critical implication for DHRUVA.** Your speed model is trained on data where the phone was carefully aligned to the vehicle axes. Your pitch claims the phone can be mounted at any angle. Those two things are in tension. See §10, item 3 — this is the sharpest technical hole in the project.

### 1.2 Deep INS displacement learning on IO-VNBD
Onyekpe, Palade & Kanarachos, *Applied Sciences* 11(3):1270, 2021 (arXiv:2010.02363).

- Compared **IDNN, vanilla RNN, LSTM, GRU** for learning INS error drift.
- Evaluated on the same "challenging scenarios" framing you use: hard brake, roundabouts, sharp cornering, successive left/right turns, quick acceleration changes, motorway.
- Result: up to **89.55% improvement on INS displacement estimation** and **93.35% on orientation-rate estimation** versus dead-reckoned INS.
- Concrete: on the sharp-cornering/successive-turns scenario, INS max CRSE displacement **92.06 m** vs NN **12.71 m** and **8.49 m**.

> Note the framing carefully: these are *improvements over INS*, on short displacement windows, **not** an absolute end-to-end drift percentage. If a judge quotes "89%" at you, that is what it means.

### 1.3 WhONet — wheel odometry neural network
Onyekpe, Palade, Herath, Kanarachos & Fitzpatrick, *Engineering Applications of AI* 105:104421, 2021 (arXiv:2104.02581).

- Learns the **uncertainty in wheel-speed measurements** (slip, tyre pressure, tyre wear, wet roads) rather than the speed itself.
- Evaluated on roundabouts, sharp cornering, hard brake, wet-road drifts, then on **30 s / 60 s / 120 s / 180 s** GNSS outages over **493 km**.
- Result: **up to 93% reduction** in positioning error vs the physics model after any 180 s of travel.

> **Use this as your framing weapon.** WhONet needs the wheel encoder. DHRUVA's entire thesis is "no vehicle connection." WhONet is the strongest published result *on your dataset* and it is inaccessible to a phone on a dashboard. That's your niche, stated precisely.

### 1.4 R-WhONet — transfer learning for new vehicles
Onyekpe, Szkolnik, Palade, Kanarachos & Fitzpatrick, *Neural Computing and Applications* 37(9):6547–6565, 2025 (arXiv:2209.05877).

- Demonstrates that a **Generic WhONet trained on vehicle A does not generalise to vehicle B**. Different vehicle dynamics, tyre state, driving behaviour, size → different feature space → degraded model.
- Transfer-learning recalibration (using ~the first 50 s of target-vehicle data) recovers an **average 32% generalisation improvement**.

> **This is your single best citation for the generalisation Q&A.** When a judge says "your model was trained on one Ford Fiesta, how does it work on an Indian truck?" — the honest, informed answer is: *the dataset authors themselves published this exact failure mode and their fix was on-the-fly transfer-learning recalibration using the first ~50 seconds of GNSS-available driving. Our architecture supports the same recalibration hook because GNSS-available intervals already supply ground-truth velocity.* That answer is far stronger than "the model learns general vibration signatures."

### 1.5 Related from the same group
- Onyekpe et al., *Vehicular localisation at high and low estimation rates during GNSS outages: a deep learning approach*, Springer AISC 1232, 2020.
- Onyekpe et al., *Learning uncertainties in wheel odometry for vehicular localisation in GNSS deprived environments*, IEEE ICMLA 2020, pp. 741–746.
- Onyekpe et al., *A Quaternion Gated Recurrent Unit Neural Network for Sensor Fusion*, *Information* 12(3):117, 2021.
- Onyekpe et al., *Explainable Machine Learning for Autonomous Vehicle Positioning Using SHAP*, Springer 2022 — worth knowing: explainability of IMU-based positioning models is an active thread, and "which sensor channels does your model actually use?" is a fair judge question you currently cannot answer.

---

## 2. IMU-only vehicle speed estimation (your Stage 2) — the crowded field

This is where DHRUVA's load-bearing model sits, and where you have the most direct comparables.

| Work | Year | Sensors | Architecture | Window | Reported accuracy |
|---|---|---|---|---|---|
| DeepSpeedometer (Wang, Gu, Liu, Kamijo, IEEE ITSC) | 2017 | Smartphone accel + gyro | 2-layer LSTM | — | First smartphone LSTM speedometer |
| Cortés, Solin & Kannala (IEEE MLSP, arXiv:1808.03485) | 2018 | iPhone IMU | 2D CNN → speed, used as EKF pseudo-measurement | window of IMU samples | Proof-of-concept 3D inertial nav constraint |
| Freydin & Or, *IEEE Sensors Letters* 6(9) | 2022 | 6-axis IMU, 50 Hz, RTK ground truth, 3 h Ashdod | LSTM | — | **~2 m/s**; substantially improves position over a 4-min GNSS-free drive |
| **OdoNet** (Tang, Niu, Zhang, Li, Liu — *IEEE Sensors J.* 22(12), arXiv:2109.03091) | 2022 | Single MEMS IMU (ICM20602) @50 Hz | 4× 1D-CNN + 3 FC | **1 s (50 samples × 6ch)** | **MAE 0.315 m/s, RMSE 0.490 m/s** over 0–25 m/s |
| DeepVIP-L / XDRNet (Zhou et al., *IEEE TVT* 71(12) / IPIN 2022) | 2022 | Smartphone gyro, accel, mag, gravity | LSTM / MobileNetV3 1D-CNN | — | Velocity + heading; lightweight, indoor vehicle positioning |
| DeepOdo (Wang, Weng, Qu, Ding, Chen, *IEEE TIM* 72) | 2023 | Smartphone IMU (+barometer) | Hybrid CNN-RNN | — | Smartphone deep odometry, feeds InEKF |
| SdoNet (Wang et al., *IEEE IoT J.* 10(21)) | 2023 | IMU | Speed odometry net + noise adapter | — | Adds learned noise adapter to pseudo-odometry |
| **CarSpeedNet** (Or, arXiv:2401.07468) | 2024 | **Accelerometer only**, smartphone, 500 Hz, 13.2 h Israel | Bi-LSTM + Conv1D, 178k params | 4 s (80 samples) | **RMSE 1.8 m/s, MAE 0.72 m/s**; at 1 s window RMSE 2.9 / MAE 1.3 |
| LSTM + attention, GNSS-denied parking (*Applied Sciences* 15:8824) | 2025 | Smartphone accel + gyro, **no body→nav frame transform**, 41.8 km, 4 phones, OBD2 ground truth | Stacked LSTM + self-attention + statistical features | — | **Mean RMSE 0.38 m/s** |
| **DHRUVA speed model** | 2026 | IO-VNBD S-file accel + gravity + gyro (9 ch) | Conv1D×2 → MaxPool → LSTM(64, unrolled) → Dense | **10 s (100 samples @10 Hz)**, stride 50 | **val MAE ≈ 13.5 km/h ≈ 3.75 m/s**, val MSE 338 |

### What this table tells you

**a) Your accuracy gap is real and quantified.** 3.75 m/s MAE vs a field median around 0.4–0.7 m/s. At 3.75 m/s error, a 60-second GNSS outage at highway speed accumulates ~225 m of along-track error from the velocity channel alone — which is why your edge engine reports 47.8% drift.

**b) Your window is 10× longer than the field's.** OdoNet found **1 second** optimal and explicitly warns that too-large windows cause latency. CarSpeedNet peaks at 4 s. You use 10 s at 10 Hz. A 10 s window is a strong argument against your "10 Hz position updates" claim unless you explain the striding — and it smooths away exactly the transient vibration signature your pitch says the CNN is detecting.

**c) OdoNet's data-cleaning finding is the most actionable thing in this entire document.** They showed:
- **IMU bias**, uncompensated, degraded speed RMSE by up to **45%** on one device.
- **Mounting angle:** pitch is brutal. If 0.4 m/s is your acceptance threshold, tolerable **pitch** mounting error is about **2°**; tolerable **heading** mounting error is about **12°**. Reason: pitch tilt changes the gravity projection onto the accelerometer axes, and acceleration is what carries the speed signal.
- IMU individuality, vehicle load (2/3/4 passengers), and road conditions had **negligible** impact.

> **Translate this to DHRUVA immediately.** Your training data comes from a phone deliberately aligned to the vehicle. Your product claims arbitrary mounting. Unless the input to `speedModel.ts` is rotated into the vehicle frame *before* inference using your Madgwick+PCA alignment output, your model is being fed a distribution it has never seen, and the 13.5 km/h figure is an optimistic upper bound on real-device performance. **Verify this in the code before the demo.** If it isn't done, it is a one-day fix with a large expected gain.

**d) CarSpeedNet proves the accelerometer-only tier is viable.** Your Tier-3 gyro-less fallback (currently a design paragraph only, confirmed absent from code) has published precedent: 0.72 m/s MAE from a 3-axis accelerometer alone. You can honestly say "accelerometer-only speed estimation is demonstrated in the literature at sub-1 m/s; our fallback tier is designed against that result but not yet built." That is a much better answer than either claiming it works or dropping it.

---

## 3. Learned Kalman noise / AI-assisted filtering (your Stage 3)

| Work | Contribution | Result |
|---|---|---|
| **AI-IMU Dead-Reckoning** — Brossard, Barrau & Bonnabel, *IEEE T-IV* 5:585–595, 2020 (arXiv:1904.06064) | CNN adapts the **measurement noise covariance** of an Invariant EKF from raw IMU; pseudo-measurements (ZUPT/NHC-style) instead of GNSS | **1.10% average translational error on KITTI**, IMU-only, competitive with LiDAR/stereo methods. Open source: `github.com/mbrossar/ai-imu-dr` |
| RINS-W — Brossard et al., IROS 2019 | LSTM detects zero velocity, zero angular velocity, zero lateral/vertical velocity states, fed as IEKF pseudo-measurements | Established the "learn *when* the constraint holds" pattern |
| Denoising IMU Gyroscopes with Deep Learning — Brossard, Bonnabel & Barrau, *IEEE RA-L* 5(3), 2020 | Dilated CNN denoises gyro; attitude by open-loop integration of clean signal | Strong attitude without a filter |
| OriNet — Esfahani et al., *IEEE RA-L* 5(2), 2020 | BiLSTM 3D attitude from gyro | Pseudo-attitude measurement precedent |
| Zhou et al., IROS 2022 | RNN-IEKF dead reckoning | Learned noise in an invariant filter |
| Guo et al., *IEEE TIE* 71(7), 2023 | Model-based deep learning for low-cost IMU DR on wheeled robots | — |
| Spiking Neural-InEKF (arXiv:2601.08248, 2026) | Spiking transformer adapts InEKF covariance | Latest iteration of the same idea, KITTI |

**Your Stage 3 as designed** — "a small network predicts measurement noise covariance from GNSS quality indicators (satellite count, reported accuracy, SNR)" — is a *variant*, not a copy, of AI-IMU. AI-IMU learns covariance **from raw IMU**; you propose learning it **from GNSS quality metadata**. That's a defensible distinction and arguably better suited to a loosely coupled GNSS-aided design. **Say the distinction out loud** — it converts "you copied AI-IMU" into "we adapted AI-IMU's idea to the GNSS-aiding channel."

**Your Stage 3 as built** is a UKF with state `[x, y, v]` and **no bias states** (`unscentedKalmanFilter.ts:220`). Every system in this table carries IMU bias states. Your own slide-3 script claims "The state carries position, velocity, attitude and IMU bias terms." **That claim is currently false.** Fix the script or fix the filter — do not walk into a Q&A with it as written.

---

## 4. The closest complete system: AVNet / DMDVDR (2025)

Qian, Lin, Niu, Huang, Li, Guo, Wang & Chen, *Satellite Navigation* 6:15, June 2025. Open access. Open source: `github.com/DragonEmperorG/QDeepOdo` and `.../QAIIMUDeadReckoning`.

**Read this paper end to end before the final.** It is the paper a knowledgeable judge will bring up.

What it does:
- **Smartphone IMU only** (Huawei Mate 30, STMicro LSM6DSM), downsampled to 200 Hz.
- **AVNet**: a CNN+GRU network with a 200-sample window, producing two learned pseudo-measurements — **data-driven attitude (DDATT)** and **data-driven forward velocity (DDODO)** at 1 Hz.
- **NHC as a data-driven filter measurement (DDNHC)** — zero lateral, zero vertical body-frame velocity, combined with DDODO into a 3D velocity observation. Exactly the placement your own `DHRUVA_PROJECT_CONTEXT.md` §7 flags as the textbook-correct one.
- **Learned filter-parameter adapter** (2-layer dilated CNN, AI-IMU style) producing both **Q** (process) and **N** (measurement) covariances at 200 Hz.
- **Invariant EKF** on SE₂(3) with 21-dimensional state: attitude, velocity, position, gyro bias, accel bias, **phone→vehicle rotation** and **lever arm**.

Results:
- Attitude: mean rotational error **~10°** (best sequence 3°, worst median 21°).
- Velocity: mean absolute error **~0.5 m/s**, medians within ±0.5 m/s.
- **Relative horizontal translation error < 1% in car park scenarios; 0.4% on average.**
- **Tunnel case study** (Google Smartphone Decimeter Challenge 2023-24, Pixel 5, LA, 578 m tunnel, ~55 s GNSS outage): **0.64% final translation drift**; final ENU error `[-2.5, 2.2, -1.5] m`.

Their stated findings you should absorb:
1. **AI-IMU applied directly to a smartphone fails.** Automotive-grade IMU assumptions don't carry over; NHC alone "cannot suppress sensor dispersion well" on phone-grade sensors. They needed both attitude *and* velocity learned constraints.
2. **Gyroscope error dominates accelerometer error** for dead-reckoning drift. Their DeepOri (attitude-constrained) generally beat DeepOdo (velocity-constrained). This directly contradicts an architecture that spends all its ML budget on velocity and none on attitude.
3. **ZUPT / ZIHR at standstill are essential** — without them, heading deviates badly when motion resumes. DHRUVA has a `stationaryGate.ts` but no ZUPT/ZIHR update in the filter.
4. Their stated limitations: phone was **rigidly fixed** during collection; dataset is small; generalisation across phones untested. These are honest gaps you share, and citing them shows you read the paper.

**How to position DHRUVA against AVNet, honestly:**
> "AVNet is the closest published system and it's better than ours on accuracy — 0.4% versus our current 47.8% standalone. Two differences matter. First, AVNet is offline Python post-processing on 11 recorded sequences in one parking lot with a rigidly mounted phone; DHRUVA runs live on a consumer Android handset with a real map, real routing and real re-acquisition. Second, AVNet has no map constraint. Our stage 4 addresses the error channel they leave open. Where we're behind, we're behind on things their paper tells us exactly how to fix — bias states, NHC as a pseudo-measurement, ZUPT, and a learned attitude channel."

Also relevant from the same lineage: **Gao et al., "Glow in the Dark: Smartphone Inertial Odometry for Vehicle Tracking in GPS Blocked Environments," *IEEE IoT Journal* 8:12955, 2021** — smartphone inertial odometry for GPS-blocked vehicle tracking.

---

## 5. Map matching (your Stage 4)

- **Newson & Krumm, "Hidden Markov Map Matching Through Noise and Sparseness," ACM SIGSPATIAL 2009** — the canonical HMM+Viterbi map matcher. Three insights: correct matches are nearby; successive matches are linked by simple routes; some points are junk and should be ignored. Emission probability from a Gaussian on great-circle distance (they measured GPS match error and fitted it); transition probability from the difference between route distance and straight-line distance. They also published ground-truth data for comparison and characterised degradation as sampling period increases and as noise is injected — which is precisely the regime you're in during a GNSS outage.
- Quddus, Ochieng & Noland, *Transportation Research Part C* 15(5):312–328, 2007 — the standard survey of map-matching algorithms.
- Later work: incremental HMM map matching, HMM+CRF hybrids (*Int. J. Digital Earth*, 2024), Fast Map Matching (FMM) with precomputed shortest-path tables for real-time use.
- **Industrial precedent:** US Patent 10,330,479 — "Vehicle navigation by dead reckoning and GNSS-aided map-matching" — a **handheld-device** map-match module feeding position/heading **plus their variances** back into a recursive Bayesian estimator. That is the architecture you should be building toward, and it is patented prior art. Worth knowing it exists.

**Where DHRUVA stands:** confirmed nearest-point-on-segment snapping (`snapToRoute` / `nearestPointOnSegments`), not HMM/Viterbi. Your slide-3 script says "Viterbi decoding over the OSM graph." **That claim is currently false.** This is the second script/code mismatch.

The upgrade is well-scoped: emission = Gaussian on distance from filtered position to candidate segment, sized by your UKF covariance (you already have it); transition = |route distance − straight-line distance| under an exponential; decode with Viterbi over a sliding window of ~10–20 fixes. Newson & Krumm give you the parameter values. **This is a 2–4 day implementation, not a research project**, and it is the difference between a true and a false claim on your most important slide.

---

## 6. The classical baseline you're implicitly competing with

Before invoking AI at all, know what plain constraint-based INS achieves — because a sharp judge will ask "why do you need ML for this?"

- **Dissanayake, Sukkarieh, Nebot & Durrant-Whyte, *IEEE T-RA* 17(5):731–747, 2001** — the origin of NHC for low-cost strapdown IMU in land vehicles.
- **Niu, Nassar & El-Sheimy, *Navigation* 54(3):177–188, 2007** — 3D auxiliary velocity updates (odometer + NHC) for MEMS IMU/GPS.
- **Niu et al., *JGPS* 11(1):80–88, 2012** — observability analysis of NHC.
- **Zhang, Hu & Niu, *IEEE TVT* 69(8), 2020** — required lever-arm accuracy for NHC.
- **Skog, Händel, Nilsson & Rantakokko, *IEEE TBME* 57(11), 2010** — zero-velocity detection algorithms.

**OdoNet's headline comparison is the number to memorise:** in a controlled 60 s simulated GNSS outage, horizontal position RMS was **12.31 m with NHC only**, **3.95 m with the learned pseudo-odometer**, **3.14 m with a real hardware wheel odometer**. So the learned speed observation buys **~68%** over NHC-only, and gets within ~25% of a physical encoder.

> **Your answer to "why AI here?" is now empirical, not rhetorical:** *classical NHC-only gives roughly 12 m over a 60-second outage; adding a learned forward-speed observation cuts that to roughly 4 m, which is 68% and within a quarter of what a hardware wheel encoder achieves. That is the measured value of the one model we insist on.*

Also memorise the ordering: **NHC-only < learned pseudo-odometer ≈ hardware odometer.** And OdoNet notes the pseudo-odometer keeps working during wheel slip, where a real encoder fails — a genuine advantage of the learned approach, not just a fallback.

---

## 7. The wider deep-inertial-navigation context (know the names)

You will be asked "how does this relate to X." One line each is enough.

- **IONet** (Chen et al., AAAI 2018) — first end-to-end DNN inertial odometry; Bi-LSTM regressing polar displacement. 2D, pedestrian.
- **OxIOD** (Chen et al., 2018) — the pedestrian deep-inertial dataset.
- **RIDI** (Yan, Shan & Furukawa, ECCV 2018) — SVM/SVR regress velocity to correct low-frequency accelerometer bias before double integration.
- **RoNIN** (Herath, Yan & Furukawa, ICRA 2020) — robust neural inertial navigation benchmark, pedestrian.
- **TLIO**, **AbolDeepIO**, **GALNet**, **milliEgo** — variants for other platforms.
- **Chen & Pan, "Deep Learning for Inertial Positioning: A Survey," *IEEE T-ITS* 25:10506–10523, 2024** — the survey to cite if asked for one reference.
- **Klein et al., "Inertial Navigation Meets Deep Learning: A Survey of Current Trends and Future Directions"** (arXiv:2307.00014) — the other survey; has the fullest taxonomy of vehicle-side work.

**The distinction that matters for you:** pedestrian deep inertial odometry (IONet/RoNIN/RIDI) is a *different problem* — low speed, quasi-periodic gait signal, arbitrary device carry mode. Vehicle work is a separate branch because the vehicle imposes NHC and a much larger dynamic range. If a judge cites RoNIN at you, that's the answer.

---

## 8. Commercial / industrial state of the art

Worth knowing so you don't claim novelty against a shipping product.

- **TDK InvenSense Positioning Library (IPL)**, from the acquisition of **Trusted Positioning Inc.** — sensor-assisted positioning shipping in commercial smartphones since 2015; explicitly solves **device-to-vehicle misalignment for any device orientation**; reportedly deployed on **50M+ devices**. This is the closest commercial analogue to DHRUVA and it predates it by a decade.
- **TDK Coursa Drive** — inertial-only vehicle positioning to **<0.2% of distance travelled**, 100 Hz, runs on Cortex-M4F-class MCUs. This is the number that makes `<10%` look modest.
- **u-blox / Quectel / Furuno GNSS+DR receivers** — hardware dead-reckoning modules that fuse gyro, accelerometer and a **wheel speed pulse** from the vehicle. Standard in automotive nav. Again: they need the vehicle tap; you don't.
- **Google Maps / Apple Maps** already do smartphone tunnel dead reckoning with a Kalman filter over IMU + Wi-Fi + cell, and have for years. Do **not** pitch "Google Maps freezes in tunnels" as a fact — it degrades, it doesn't freeze. Pitch the *honesty* angle instead: Google shows a confident dot while guessing; DHRUVA shows a covariance-derived confidence radius. That framing is already in your context doc and it is your strongest UX claim.
- **STMicroelectronics patents US 11,199,410 / US 12,516,938** — "Dead reckoning by determining misalignment angle between movement direction and sensor heading direction." Directly covers your Stage 1 problem.
- **US 8,204,684** (adaptive mobile device navigation) — includes a "lock on street" dead-reckoning mode that constrains movement to map streets. That is your Tier-3 route-constrained fallback, patented.

**Positioning line:** *"Everything comparable in the market either needs a vehicle data tap, or is closed proprietary firmware on flagship handsets. DHRUVA is an open, offline, budget-Android-first implementation for a market where neither of those is available."*

---

## 9. Rival SIH teams on PS 26168

**`github.com/Siddharth95670/AI-ML-IDR-System`** — public, SIH PS 26168, ISRO. Their claimed pipeline:

- IMU Denoise Net (1D-CNN) + Forward-Velocity Net (TCN/GRU) + Residual Drift Corrector
- EKF/UKF with NHC, **HMM/Viterbi** map matching on a bundled OSM GraphML
- ONNX + TFLite export, "<2 MB footprint", 10 Hz design target, fixed seed 42, track-based split
- Claimed benchmark over **443 GNSS blackout scenarios** across 7 IO-VNBD drives:

| Configuration | Outage dist | Final drift | Drift % | CEP50 |
|---|---|---|---|---|
| Raw IMU mechanization (baseline) | 1153 m | 27.97 m | **2.43%** | 5.97 m |
| EKF + AI-velocity + NHC | 1153 m | 46.32 m | **4.02%** | 13.15 m |
| EKF + AI-velocity + NHC + OSM snap | 1153 m | 29.19 m | **2.53%** | 12.78 m |

**Read that table again.** Their **raw IMU mechanization baseline is their best result** (2.43%), and adding their AI velocity model plus NHC makes it **worse** (4.02%). That is not a plausible outcome for a working system. Either the "raw IMU mechanization" is being fed something it shouldn't have (ground-truth-derived initialisation or velocity), the outage segments are short relative to the 1153 m distance denominator, or the filter is mistuned. Compare to your own honest baseline: **naive double integration on real IO-VNBD data drifts 10,978%.** A raw-mechanization baseline at 2.43% over 1153 m is off by three orders of magnitude from what unaided MEMS integration physically does.

**How to use this.** Do not attack another team. But if a judge says "another team reported 2.4% with raw IMU mechanization," the correct, disarming answer is:

> "Unaided double integration of a phone-grade accelerometer cannot be at 2% over a kilometre — the error grows with t². We measured our own naive baseline on the same dataset at over 10,000%, which matches the physics and matches the dataset authors' own reporting. Any pipeline where the unaided baseline beats the AI-aided version has a leakage or evaluation-protocol problem. Our numbers are lower-looking because our evaluation protocol has no reset and no ground-truth in the loop."

**That is a very strong position to be in.** Your 47.8% is embarrassing next to their 2.43%, but it is *real*, and you can explain exactly what it is: heading-only dead reckoning driven by the model's velocity, no Kalman filter, no map, over a 44,226-row continuous session. Honesty about a measured number beats an unexplainable good one — and ISRO judges will know the physics.

Expect more teams. The PS is popular; the dataset is public; the architecture (CNN/TCN speed net + EKF/UKF + NHC + HMM map matching) is now the obvious template. **Architectural novelty is not where you win this.**

---

## 10. Head-to-head: DHRUVA vs the field, component by component

| Component | Field standard | DHRUVA designed | DHRUVA **built** (verified 2026-09-09) | Gap |
|---|---|---|---|---|
| Attitude / alignment | Learned attitude (AVNet DDATT, OriNet, gyro denoising) or full INS mechanization; mounting-angle estimation is mandatory (OdoNet) | Madgwick + PCA yaw recovery | Madgwick + PCA (`orientation.ts`) | No learned attitude channel. AVNet says gyro error dominates — this is the biggest missing accuracy lever |
| Speed observation | 0.3–0.7 m/s MAE, 1–4 s windows | CNN-LSTM velocity | CNN-LSTM, **3.75 m/s MAE**, 10 s window | **5–12× behind; window 2.5–10× too long** |
| Fusion filter | (In)EKF/UKF with 15–21 states incl. **gyro + accel bias**, phone→vehicle rotation, lever arm | UKF with position, velocity, attitude, bias | UKF, state = `[x, y, v]` only | **No bias states.** Slide 3 claims otherwise |
| NHC | Pseudo-measurement inside filter (universal) | Stage 4, "safe answer" acknowledges pseudo-measurement | Post-filter heading-delta check | Wrong placement; ~68% of the published gain is unrealised |
| ZUPT / ZARU / ZIHR | Standard; AVNet says essential at standstill | Not in architecture | `stationaryGate.ts` gates, but no zero-velocity *update* into the filter | Missing, and cheap to add |
| Learned noise covariance | AI-IMU CNN from raw IMU; AVNet adapter for Q and N | Small net from GNSS quality indicators | Rule-based thresholds | Not built; defensible as scoped-out |
| Map matching | HMM + Viterbi (Newson & Krumm) | HMM + Viterbi | Nearest-point snap | **Slide 3 claims Viterbi. Currently false** |
| Quantization | — | int8 PTQ | Dynamic-range only (LSTM conversion risk) | Slide 3 says int8. Currently false |
| **Runs on a real phone, live** | **Nobody** | Yes | **Yes — signed APK, on-device TFLite, offline MBTiles, 10 Hz UI, routing, i18n** | **Your genuine advantage** |
| Edge-deployable engine | Not applicable | Yes | Yes — `edge_engine.py`, tflite-runtime fallback, tested on real data | Satisfies PS deliverable 2; nobody else needs this |
| Uncertainty surfaced to user | Papers report covariance; no product shows it | Confidence radius from covariance | Built | Real UX contribution |
| Test coverage | Not applicable | — | 98% app / 95% ml, 215 tests | Unusual rigour for a hackathon; mention it |

### Three claims on your slides that are currently false
Fix these before any public demo. Each is a one-line script edit or a code change, and each is exactly what a technical judge probes.

1. **"IMU bias terms in the state vector"** — state is `[x, y, v]`.
2. **"Viterbi decoding over the OSM graph"** — nearest-segment snap.
3. **"int8 post-training quantization"** — dynamic-range quantization.

And a fourth, already flagged in your own roadmap: **"No network calls during navigation"** — `routing.ts` calls Overpass, Nominatim and OSRM live. Scope the claim to *positioning* and it becomes true and still strong.

---

## 11. What is genuinely novel in DHRUVA

After all of the above, this is what survives as defensible. Lead with these; do not overclaim beyond them.

1. **A working, offline, on-device implementation.** Every system in §1–§4 is post-processed Python. AVNet argues real-time feasibility; it does not demonstrate it. You have a release APK with TFLite inference, offline vector tiles, a live map marker and route guidance. **That is the contribution.**
2. **The dual deliverable actually satisfied.** The same trained artefact runs in the app and standalone in `edge_engine.py` on a laptop with no Android runtime, falling back to `tflite-runtime` on a constrained target. The PS asks for exactly this; no paper has a reason to build it.
3. **Covariance-derived confidence radius as a user-facing feature.** The number is a free by-product of filtering. Surfacing it is a product decision nobody in the literature made, and it is the honest counter to Google's confident-dot-while-guessing behaviour.
4. **Budget-Android / Indian-market framing with an explicit sensor-degradation tier design.** The literature assumes a Pixel 5 or Mate 30 rigidly mounted. Your Tier-1/2/3 sensor-availability design (accel universal, magnetometer optional, gyro the real dependency) is a deployment concern the papers ignore. It is currently *design only* — but the design itself is a contribution if presented as such.
5. **Reproducibility and honesty artefacts.** A verification log that checks every claim against source; a measured naive baseline at 10,978% instead of a suspiciously good one; 95%+ test coverage on both stacks; a documented data-quality find (session resets in `S-M.csv` at row 44226, Latin-1 encoding, six column structures). ISRO evaluators respond to this. Most hackathon submissions have none of it.
6. **A learned-noise design keyed to GNSS quality indicators** rather than raw IMU (AI-IMU) — a small but real architectural variation, worth one sentence.

---

## 12. Highest-leverage actions, ranked by expected gain per day

Derived from the gaps above, not from general ambition.

1. **Verify the speed model gets vehicle-frame input at inference.** If `useDhruvaFusion.ts` feeds raw device-frame accel/gravity/gyro into TFLite while training data came from a vehicle-aligned phone, you have a train/serve skew that dominates every other error. OdoNet: >2° pitch misalignment breaks the model. *(≤1 day to check, potentially the largest single gain.)*
2. **Shorten the window to 1–2 s and retrain.** OdoNet found 1 s optimal at 50 Hz; you're at 10 s at 10 Hz. Also fixes the credibility of your 10 Hz claim. *(1 day, expected large MAE reduction.)*
3. **Move NHC into the UKF as a pseudo-measurement** (zero lateral, zero vertical body-frame velocity, small noise). Published gain over NHC-as-nothing is the difference between 12 m and 4 m at 60 s. *(2 days.)*
4. **Add gyro and accel bias states to the UKF.** Universal in the field; your slides already claim it. *(2–3 days.)*
5. **Add ZUPT + ZARU/ZIHR at standstill**, gated by your existing stationary gate plus a near-zero model velocity threshold (OdoNet's trick: use the model's own output as the zero-velocity detector — precision 95.3%, recall 99.1%). *(1–2 days.)*
6. **Measure the real end-to-end pipeline drift** on a recorded GNSS-outage route. You currently have no defensible answer to the most likely judge question. *(2 days including a field run.)*
7. **Replace nearest-snap with HMM + Viterbi** over a sliding window, emission variance from your UKF covariance. Newson & Krumm gives you the formulation and parameters. *(2–4 days.)*
8. **Add a transfer-learning recalibration hook** — fine-tune the last layers on the first ~50 s of GNSS-available driving per vehicle, per R-WhONet. Even as a demonstrated capability rather than a shipped feature, it converts your worst Q&A (generalisation) into a strength. *(3 days.)*
9. **Fix the three false slide claims and scope the offline claim.** *(1 hour. Do it today.)*

---

## 13. Q&A the literature invites — with answers

**"Isn't this just AI-IMU / OdoNet / AVNet?"**
> Architecturally we're in the same family, and we cite all three. AI-IMU learns filter covariance from raw IMU on automotive-grade sensors; OdoNet is a CNN pseudo-odometer feeding an EKF with a hardware-calibrated IMU; AVNet is the closest — smartphone IMU with learned attitude and velocity into an invariant EKF. What none of them did is ship it. They are offline Python on recorded logs. Ours is a release APK doing on-device inference against offline maps, plus a standalone engine for external IMU input, which is the second deliverable this problem statement asks for.

**"WhONet gets 93% error reduction on your dataset. Why is yours worse?"**
> WhONet consumes wheel-encoder speed from the vehicle CAN bus. Our constraint is a phone on a dashboard with no vehicle connection — that's the actual gap in the Indian fleet. WhONet is the upper bound we'd hit if we had the tap; we're solving the case where you don't.

**"Your model was trained on one Ford Fiesta. Indian trucks?"**
> That's the correct question, and the dataset's own authors answered it: their R-WhONet paper shows a model trained on vehicle A does not transfer to vehicle B, and their fix was transfer-learning recalibration on roughly the first 50 seconds of target-vehicle data, recovering about 32%. Our architecture supports the same hook, because GNSS-available driving already supplies ground-truth velocity to recalibrate against. Free driving in open sky calibrates the model for the next tunnel.

**"What's your actual measured drift?"**
> Standalone edge engine on real IO-VNBD data, heading-only integration of the model's velocity with no filter and no map: 47.8%, against a naive double-integration baseline of 10,978% on the same file. The full fused pipeline number is not measured yet, and we won't quote one we haven't run. What we can say is where the remaining error goes and what closes it — bias states, NHC as a pseudo-measurement, ZUPT, and the road constraint.
> *(Replace this the moment you have a real number. It is the weakest answer in the set.)*

**"Why AI at all? NHC and a Kalman filter are 25 years old."**
> Measured, from OdoNet: 60-second GNSS outage, horizontal RMS was 12.3 m with NHC alone, 4.0 m with a learned speed observation, 3.1 m with a physical wheel encoder. The learned observation buys 68% over classical constraints and gets within a quarter of hardware odometry — and unlike the encoder it keeps working during wheel slip. That's the measured value of the one model we insist on. Everything else in our stack is classical on purpose.

**"How do you handle arbitrary phone mounting?"**
> Gravity constrains pitch and roll through the Madgwick filter; PCA over longitudinal acceleration recovers the yaw offset, since a car only accelerates along one axis. This matters more than it sounds: OdoNet measured that a pitch mounting error beyond about 2° materially degrades a learned speed model, because pitch changes the gravity projection onto the accelerometer. So alignment isn't cosmetic — it's a precondition for the speed model being in-distribution.

**"Why 10 Hz? Why not 200 Hz like the problem statement's edge target?"**
> 10 Hz is the mobile figure; the PS separately specifies ~200 Hz for the edge engine with a FOG-grade IMU. The filter propagation is cheap; the constraint is the network inference rate, which is why the model runs on a strided window rather than per-sample.

**"What stops the learned velocity from drifting?"**
> It's per-window regression, not integration, so errors don't accumulate across windows — this is the standard argument and it's why the whole field moved from learning position to learning velocity. Bias states absorb systematic offset. Map matching bounds cross-track error independently.

**"Is your dataset split leaking?"**
> Split by file, not by window, so no driving session appears in both train and validation. Normalisation statistics are computed on the training set only. V-side speed is the label and never reaches the model at inference — we check that explicitly, because it's the one thing that would make every number meaningless.
> *(This is a genuinely strong answer. Volunteer it — most teams cannot say it.)*

---

## 14. Reference list

**Dataset & its research family**
1. Onyekpe, Palade, Kanarachos & Szkolnik. IO-VNBD: Inertial and Odometry benchmark dataset for ground vehicle positioning. *Data in Brief* 35:106885, 2021. arXiv:2005.01701. `github.com/onyekpeu/IO-VNBD`
2. Onyekpe, Palade & Kanarachos. Learning to Localise Automated Vehicles in Challenging Environments Using INS. *Applied Sciences* 11(3):1270, 2021. arXiv:2010.02363
3. Onyekpe, Palade, Herath, Kanarachos & Fitzpatrick. WhONet. *Eng. Appl. of AI* 105:104421, 2021. arXiv:2104.02581. `github.com/onyekpeu/WhONet`
4. Onyekpe, Szkolnik, Palade, Kanarachos & Fitzpatrick. R-WhONet. *Neural Computing and Applications* 37(9):6547–6565, 2025. arXiv:2209.05877
5. Onyekpe et al. Vehicular localisation at high and low estimation rates during GNSS outages. Springer AISC 1232:229–248, 2020.
6. Onyekpe et al. Learning uncertainties in wheel odometry. IEEE ICMLA 2020:741–746.
7. Onyekpe et al. A Quaternion GRU Neural Network for Sensor Fusion. *Information* 12(3):117, 2021.
8. Onyekpe et al. Explainable Machine Learning for Autonomous Vehicle Positioning Using SHAP. Springer, 2022.

**Learned speed / pseudo-odometry**
9. Tang, Niu, Zhang, Li & Liu. OdoNet. *IEEE Sensors J.* 22(12):12197–12208, 2022. arXiv:2109.03091
10. Or. CarSpeedNet. arXiv:2401.07468, 2024.
11. Freydin & Or. Learning Car Speed Using Inertial Sensors for Dead Reckoning Navigation. *IEEE Sensors Letters* 6(9):1–4, 2022. arXiv:2205.07883
12. Cortés, Solin & Kannala. Deep Learning Based Speed Estimation for Constraining Strapdown Inertial Navigation on Smartphones. IEEE MLSP 2018. arXiv:1808.03485
13. Wang, Gu, Liu & Kamijo. DeepSpeedometer. IEEE ITSC 2017.
14. Wang, Weng, Qu, Ding & Chen. DeepOdo. *IEEE TIM* 72:1–12, 2023.
15. Wang, Zhuang, Cao, Li, Wang, Cao & Chen. SdoNet. *IEEE IoT J.* 10(21):19328–19343, 2023.
16. Zhou et al. DeepVIP. *IEEE TVT* 71(12):13299–13309, 2022. · XDRNet. IPIN 2022.
17. Deep Learning-Based Vehicle Speed Estimation Using Smartphone Sensors in GNSS-Denied Environment. *Applied Sciences* 15:8824, 2025.
18. Or & Klein. Learning Position From Vehicle Vibration Using an IMU. *IEEE T-ITS*, 2024. arXiv:2303.03942

**Learned filtering / complete smartphone systems**
19. Brossard, Barrau & Bonnabel. AI-IMU Dead-Reckoning. *IEEE T-IV* 5:585–595, 2020. arXiv:1904.06064. `github.com/mbrossar/ai-imu-dr`
20. Brossard, Barrau & Bonnabel. RINS-W. IROS 2019:2068–2075.
21. Brossard, Bonnabel & Barrau. Denoising IMU Gyroscopes with Deep Learning. *IEEE RA-L* 5(3):4796–4803, 2020.
22. **Qian, Lin, Niu, Huang, Li, Guo, Wang & Chen. AVNet / DMDVDR. *Satellite Navigation* 6:15, 2025.** `github.com/DragonEmperorG/QDeepOdo` — *read this one*
23. Esfahani et al. OriNet. *IEEE RA-L* 5(2):399–406, 2020.
24. Gao et al. Glow in the Dark: Smartphone Inertial Odometry for Vehicle Tracking in GPS Blocked Environments. *IEEE IoT J.* 8:12955, 2021.
25. Barrau & Bonnabel. The Invariant Extended Kalman Filter as a Stable Observer. *IEEE TAC* 62:1797–1812, 2017.

**Classical constraints**
26. Dissanayake, Sukkarieh, Nebot & Durrant-Whyte. *IEEE T-RA* 17(5):731–747, 2001. (NHC origin)
27. Niu, Nassar & El-Sheimy. 3D Auxiliary Velocity Updates. *Navigation* 54(3):177–188, 2007.
28. Niu, Li, Zhang, Cheng & Shi. Observability Analysis of NHC. *JGPS* 11(1):80–88, 2012.
29. Skog, Händel, Nilsson & Rantakokko. Zero-Velocity Detection — An Algorithm Evaluation. *IEEE TBME* 57(11):2657–2666, 2010.
30. Groves. *Principles of GNSS, Inertial and Multisensor Navigation Systems*. Artech House.

**Map matching**
31. Newson & Krumm. Hidden Markov Map Matching Through Noise and Sparseness. ACM SIGSPATIAL 2009:336–343.
32. Quddus, Ochieng & Noland. Current Map-matching Algorithms for Transport Applications. *Transportation Research Part C* 15(5):312–328, 2007.
33. US Patent 10,330,479 — Vehicle navigation by dead reckoning and GNSS-aided map-matching.

**Surveys**
34. Chen & Pan. Deep Learning for Inertial Positioning: A Survey. *IEEE T-ITS* 25:10506–10523, 2024. arXiv:2303.03757
35. Inertial Navigation Meets Deep Learning: A Survey of Current Trends and Future Directions. arXiv:2307.00014
36. Li, Chen, Niu, Zhuang, Gao, Hu & El-Sheimy. Inertial Sensing Meets Machine Learning: Opportunity or Challenge? *IEEE T-ITS*, 2021.

**Pedestrian branch (context only)**
37. Chen et al. IONet. AAAI 2018. · OxIOD. arXiv:1809.07491
38. Yan, Shan & Furukawa. RIDI. ECCV 2018:641–656.
39. Herath, Yan & Furukawa. RoNIN. ICRA 2020:3146–3152.

**Commercial / patents**
40. TDK InvenSense Positioning Library (ex-Trusted Positioning Inc., acquired 2014); Coursa Drive (<0.2% of distance travelled, 100 Hz).
41. STMicroelectronics US 11,199,410 / US 12,516,938 — misalignment-angle dead reckoning.
42. US 8,204,684 — adaptive mobile device navigation, "lock on street" DR mode.

**Rival SIH entry**
43. `github.com/Siddharth95670/AI-ML-IDR-System` — SIH PS 26168, claims 2.43–4.02% drift over 443 blackout scenarios. See §9 for the methodological caveat.

---

## 15. One paragraph to memorise

> Dead reckoning for GNSS-denied vehicles is a mature field. The state of the art on smartphone IMU alone is under 1% drift — AVNet reports 0.4% in a car park and 0.64% through a 578-metre tunnel — and automotive-grade systems reach 1.1% on KITTI and 0.2% commercially. The standard recipe is now settled: learn a forward-velocity pseudo-measurement from the IMU, feed it into an invariant or unscented Kalman filter alongside non-holonomic constraints and zero-velocity updates, carry IMU bias states, adapt the filter covariance with a small network, and bound the residual cross-track error with HMM map matching on a road graph. DHRUVA implements that recipe. What DHRUVA adds is not a new algorithm — it is the first version of this recipe that actually runs on a consumer Android handset, offline, with a real map, real routing, a covariance-derived confidence radius the user can see, and a standalone edge engine that runs the same trained model with no phone at all. The research is done; the deployment is not. That gap is the project.
