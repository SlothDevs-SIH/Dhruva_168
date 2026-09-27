You are an expert Android Kotlin developer. Your task is to perform a comprehensive UI/UX and architecture revamp on an Android app (`dhruva-kotlin`) that relies heavily on MapLibre and offline routing. You must work completely independently, fixing any bugs you find along the way without asking for permission, and you should submit changes for review in batches of 2-3 steps. 

Please implement the following requirements to make the app feel as polished and precise as Google Maps:

### 1. The "Course-Up" Navigation Camera (Map Rotation)
- **Behavior:** The map must rotate dynamically in the opposite direction of the phone's heading, while the user location indicator remains completely static/locked in place pointing forward (up).
- **Implementation Detail:** Do not rely on standard declarative map properties (which cause stuttering at 10Hz updates). Instead, use the native MapLibre programmatic camera API (e.g., `camera.setCamera()`) inside a high-frequency loop or flow.
- **Settings:** Set the camera pitch to a tilted perspective (e.g., 40 degrees).
- **CORRECTION (2026-09-26, verified on-device):** Do NOT use `easeCamera`/`animateCamera` or any animation duration here. The camera is updated every ~100ms; an animation restarted every tick keeps the map perpetually mid-animation and MapLibre stops recognising taps/swipes entirely. Use a direct `map.cameraPosition = ...` set, fed by the display-smoothed heading (`MainActivity.smoothedDisplayHeading`).
- **Compass:** Ensure the native MapLibre compass is enabled and positioned above the bottom UI sheets so users can tap it to reset north.

### 2. The User Location Indicator (Isosceles Triangle)
- **Shape:** Remove the default dot/circle marker and replace it with a sharp Isosceles Triangle that points straight up.
- **Styling:** Style it using the brand cyan color (`#06b6d4`). Add a subtle, pulsing, semi-transparent glow/shadow underneath the triangle to give it a "live" feel.
- **Rotation — CORRECTION (2026-09-26, verified on-device):** Use `iconRotationAlignment = MAP` with `iconRotate(get("heading"))`. Do NOT switch to VIEWPORT with no rotate: that freezes the arrow pointing up regardless of real heading the moment the camera isn't course-up-following (manual pan, before first fix). With MAP alignment the arrow still appears pointing up while following, because MapLibre compensates for the map bearing automatically.

### 3. Light and Dark Mode Integration
- **Default State:** The app must default to Light Mode.
- **Map Styles:** You must swap the base map URL based on the mode:
  - **Light Mode:** `https://tiles.openfreemap.org/styles/positron`
  - **Dark Mode:** `https://tiles.openfreemap.org/styles/dark`
- **2D Buildings Fix (Dark Mode):** When in Dark Mode, manually inject a `FillLayer` (id: `dhruva-2d-buildings-dark`) using the openmaptiles source (layer: `building`). Set the `fill-color` to `#334155` and `fill-opacity` to `0.9` at minzoom: `13`. This prevents the map from looking completely flat.
- **Component Styling:** Every single UI panel (Sidebar, Bottom Sheets, Search Bar, Driver Status Card) needs explicit Light/Dark color palettes.
  - **Dark Mode:** Dark backgrounds (`#1E293B`, `rgba(17,24,39,0.85)`), cyan accents, light text.
  - **Light Mode:** White backgrounds (`#FFFFFF`), light grey borders (`#E2E8F0`), dark grey/black text (`#000000`, `#334155`).

### 4. Sidebar and Map Toggles
- **Mode Switcher:** Add a toggle switch at the top of the Sidebar to let users switch between Light (☀️) and Dark (🌙) mode manually.
- **Map Overlays:** Add a "Map Type" selector (Default, Satellite, Terrain) and a "Live Traffic" toggle switch to the Sidebar.
- **Raster Sources:**
  - Satellite: `https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}`
  - Terrain: `https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}`
  - Traffic: `https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.png?key={TOMTOM_API_KEY}`

### 5. Network/Offline UX Logic & 2-Tier Architecture
- **Architecture:** Implement a two-tier system: Part 1 is the basic offline-first dead-reckoning engine. Part 2 is the network-dependent layer (routing/search/traffic) layered on top.
- **Connectivity Hook:** Implement a listener that checks for actual internet reachability (not just GPS).
- **Automatic Fallback:** If the phone loses internet:
  - The map must immediately revert from Satellite/Terrain back to "Default" (vector map).
  - The Traffic layer must be hidden.
  - The Satellite, Terrain, and Traffic toggles in the Sidebar must be visually greyed out/disabled.
- **Status Pill:** The floating pill at the top of the screen should turn Yellow/Amber with a satellite dish icon (📡) and say "Offline Mode" when internet is lost. When online, it should revert to standard styling with a globe icon (🌐) and say "Online".

### 6. Floating Search Bar & Quick Suggestions
- **Component Name:** Rename the search bar to `FloatingSearchBar`. 
- **Styling:** Make it a floating, pill-shaped EditText/Input field sitting at the top of the screen next to the Hamburger menu (elevated white/glass card, rounded corners).
- **Touch Deadzones (Safe Area Fix):** Ensure the top container respects the Android System Status Bar (battery/clock icons) so users can tap buttons without hitting the system drop-down area.
- **Empty State Quick Suggestions:** When the search bar is focused but empty, show a grid/list of the top 10 closest locations (e.g. if in Pune):
  - 2-3 medical (e.g. Ruby Hall Clinic, Sassoon Hospital)
  - 2-3 engineering colleges (e.g. COEP, MIT)
  - 2-3 famous landmarks/transit (e.g. Pune Railway Station, Shaniwar Wada).

### 7. Language Selection Grid (Flag Interface)
- Replace the legacy scrolling dropdown list for languages with a clean grid or bottom sheet interface. 
- The options should feature flags and localized text (e.g. 🇬🇧/🇮🇳 English, 🚩 Marathi with Marathi text).

### 8. Dual Offline Pack Downloading
- **Caching Logic:** When the user clicks the "Download Offline Map" button, the background downloader must kick off two parallel pack downloads for the bounding box: one for the Light Mode style URL, and one for the Dark Mode style URL.
- **Progress UI:** The progress bar should calculate the average progress of both downloads combined, so the user only sees one smooth progress bar filling up.

---

## 9. Google Maps–style UI/UX + travel modes (added 2026-09-26)

**Baseline:** the real Google Maps app on the team's phone (home screen, search-focused screen, directions screen with mode chips) — screenshots taken 2026-09-26. The app is now two parts: (1) the core DHRUVA navigation engine (fusion, dead reckoning, map matching) — must keep working offline; (2) a Google-Maps-like online layer on top (search, routing per mode, traffic). Being fully offline is no longer a requirement for part 2.

**Process rule:** work through these in order. An item is only ticked after it compiles AND is checked on the physical phone (screenshot). Don't start the next item until the current one is ticked.

- [x] **9.1 Voice guidance with TomTom routes (bug).** *Done 2026-09-27: `tomTomManeuverToStepType` in Routing.kt + `TomTomManeuverTest` (3 tests, pass). TTS engine confirmed loading on Start on the phone; hearing an actual turn announcement needs a real drive.* Since routing moved from OSRM to TomTom, every turn is spoken as "Continue towards …" — `VoiceGuidance.instructionForStep` expects OSRM `type`/`modifier` (`turn` + `left`), TomTom sends `TURN_LEFT` with no modifier. Map TomTom maneuvers to the OSRM-style type/modifier in `Routing.kt`, with a unit test.
- [x] **9.2 Travel modes in routing: Car, Two-wheeler, Walking** (no public transport). TomTom `travelMode=car | motorcycle | pedestrian`, verified with live API calls. Offline fallback route uses a per-mode average speed. *Done 2026-09-27. Note: for Pune routes TomTom returns the same ETA for two-wheeler as car — shown as-is, not faked.*
- [x] **9.3 Route preview before navigation (like Google Maps).** *Done 2026-09-27, verified on phone: search → pick → preview (car 26 min / two-wheeler 26 min / walk 2 hr 11 min to Shaniwar Wada), chip switch redraws route, Back clears everything, Start begins navigation.* Selecting a destination must NOT start navigation. Show: "Your location → Destination" header with back button, three mode chips (car / two-wheeler / walk) each with its own ETA, the selected mode's route drawn, and a bottom sheet with duration + distance + **Start**. Only **Start** begins navigation (voice guidance, route snapping). Back cancels the preview.
- [x] **9.4 Search bar home state.** *Done 2026-09-27: mic opens Android's speech recognizer (verified on phone, prompt + English (India)); spoken text → search still to be confirmed by a person speaking. Dark "glass pill" blobs behind menu/globe buttons on the light search bar removed (builds; re-check on phone).*  Spec: Google-Maps-style pill: menu on the left, search hint, **mic button** (voice search via Android's speech recognizer), elevated card. Status pill kept but compact.
- [x] **9.5 Search focused state.** *Done 2026-09-27, verified on phone: full-screen panel, back arrow, Recent (persisted, clock icon), live results with distance, Nearby when no history. Nearby switched from Overpass (both servers timing out from the phone) to TomTom Nearby Search.*  Spec: Tapping the bar opens a full-screen search panel: back arrow, text field, mic, **Recent** searches (persisted on device), live results list with name + address + distance. Hides the driver card / FABs while open.
- [x] **9.6 Category chips** *Done 2026-09-27, verified on phone: Petrol / Restaurants / Hospitals / ATMs chips under the search bar open the nearest places of that type (TomTom category IDs), e.g. Hospitals: Joshi Hospital 640 m, Anuja Hospital 1.0 km.* under the search bar (e.g. Petrol, Restaurants, Hospitals, ATMs) → nearby search for that category.
- [x] **9.7 Remove placeholder UI.** *Done 2026-09-27: hard-coded grid deleted; empty search now shows real Recent/Nearby.*  Spec: The hard-coded `quickSuggestionsGrid` ("Top Medical: Ruby Hall Clinic…") is static text with no wiring — replace with real content from 9.5/9.6 or remove.
- [x] **9.8 Directions FAB** *Done 2026-09-27, verified on phone: blue Directions button opens destination search, which leads to the route preview; hidden while navigating. Layers button got a real layers icon.* (bottom-right, like Google Maps) that opens the directions/mode picker from 9.3.
- [ ] **9.9 Problem-statement accuracy: dead-reckoning drift < 10% of distance.** **Current status: NOT met.** *2026-09-27 update:* every earlier drift number (105.3%, 49.8%) was invalid — the eval read the dataset's GPS speed (actually m/s) as km/h. With that fixed (`79fca64`), the shipped pipeline on S-M.csv's default window is 116.9%; the in-car magnetometer heading was the main error (~163° ± 56° off the GPS course). `pipeline_eval.py` now simulates the app's own heading logic (`--heading app`, default) and scores many windows (`--windows`). App as shipped before `098f8d5`: median **53.4%** over 14 moving 60-s windows. After fixing stale-GPS heading pulls in the first 14 s of a blackout (`098f8d5`): median **37.1%**, best 5.1%, worst 159.7%, **3/14 windows under 10%**. Remaining error in the worst windows is mostly along-track (speed), e.g. −491 m on a 313 m path.
  *2026-09-27, full dataset:* all 72 synchronised recordings are local. New benchmark `ml/drift_benchmark.py` on the held-out test split (`ml/splits.json`, 12 recordings, 341 blackouts of 60 s, all drivers): shipped app before today **25.8%** median; + no compass pull after the first GPS course (`8143652`) and speed model retrained on the stratified split with a 10 s window: **23.8% median** (mean of 3 training runs; deployed run 23.1%), p90 ~69%, **~13% of blackouts under 10%**. Speed-model error ≈13 km/h vs the car's own speed — that is now the main limit; architecture/window tweaks only give small gains. UI work does not change this. Needs fusion work (IMU bias states in the UKF, non-holonomic constraint, zero-velocity updates, vehicle-frame alignment for the speed model) plus a re-run of `ml/pipeline_eval.py`. Tracked here so it isn't forgotten; not to be claimed as met until re-measured.

**Google Maps API key:** not needed for 9.1–9.8 (TomTom handles routing incl. two-wheeler/walking; Nominatim handles search; voice search uses Android's built-in recognizer). Revisit only if Google Places search quality is wanted later (it requires billing).
