# DHRUVA — Frontend & UI/UX Revamp Plan

**Target Device:** Android 16 (Nothing Phone / Edge-to-Edge displays)  
**App Module:** `dhruva-kotlin/` (`com.dhruvaapp.kt`)  
**Design Philosophy:** Google Maps Aesthetic · Fluid Transitions · High-Contrast Legibility

---

## 📋 Comprehensive Overhaul Phases

### Phase 1: Edge-to-Edge System Bar Insets Fix (Touch Deadzones)
- **Implementation:** Apply `WindowInsetsCompat` to `topBarContainer` and bottom elements in `MainActivity.kt` so the UI floats safely below the status bar (battery/clock icons) and above the navigation pill, preventing users from accidentally opening the notification shade.

### Phase 2: Top Search Bar & Quick Suggestions (FloatingSearchBar)
- **Implementation:** 
  - Redesign the search bar to mimic Google Maps (elevated white/glass card, rounded corners, clean icons). Rename component concepts to `FloatingSearchBar`.
  - Add **Empty State Quick Suggestions**: When focused but empty, show top 10 relevant nearby places (e.g., Pune):
    - 2-3 Medical/Hospitals
    - 2-3 Engineering Colleges
    - 2-3 Famous Landmarks/Transit

### Phase 3: Traffic & Live Data Integration & Network UX Logic
- **Implementation:**
  - Activate the `dhruva-traffic-layer` when online.
  - Dual-mode architecture (Offline Base Mode vs Online Enhanced Mode).
  - **Connectivity Hook:** 
    - If offline: revert from Satellite/Terrain to "Default", hide Traffic, and grey out toggles.
    - Status Pill: Yellow/Amber with satellite dish icon (📡) and "Offline Mode" when offline. Globe icon (🌐) and "Online" when connected.

### Phase 4: Language Selection Grid (Flag Interface)
- **Implementation:**
  - Dedicated bottom sheet or grid interface for languages with regional flags (e.g., 🇬🇧/🇮🇳 English, 🚩 Marathi) and localized text.

### Phase 5: Automotive Digital Cockpit (Driver HUD)
- **Implementation:** 
  - Redesign the speed indicator and status badge (GNSS vs Dead-Reckoning).
  - Use pulsing animations for dead reckoning mode and clean navigation cards for maneuvers.

### Phase 6: Floating Map Controls & Animations
- **Implementation:**
  - Smooth spring-based animations for cards and bottom sheets.
  - Native MapLibre compass enabled and positioned above bottom UI sheets.

### Phase 7: "Course-Up" Navigation Camera & User Location Indicator
- **Implementation:**
  - **Map Rotation:** Map rotates dynamically opposite to heading using programmatic camera API (`camera.setCamera()`) in a high-frequency loop (150ms animation, 40-degree pitch).
  - **User Indicator:** Sharp Isosceles Triangle pointing straight up, fixed in position. Styled in brand cyan with a subtle, pulsing, semi-transparent glow/shadow.

### Phase 8: Light & Dark Mode Integration & Dual Offline Packs
- **Implementation:**
  - Default state: Light Mode.
  - Map Styles: `https://tiles.openfreemap.org/styles/positron` (Light) and `https://tiles.openfreemap.org/styles/dark` (Dark).
  - 2D Buildings Fix (Dark Mode): Inject `dhruva-2d-buildings-dark` FillLayer (`#334155`, opacity 0.9 at minzoom 13).
  - Explicit UI styling: Dark (#1E293B, cyan accents) vs Light (#FFFFFF, #E2E8F0 borders).
  - **Sidebar Toggles:** Add Mode Switcher (☀️/🌙) and Map Type selector (Default, Satellite, Terrain, Live Traffic).
  - **Dual Offline Pack Downloading:** Download both Light and Dark mode styles concurrently, showing a single combined progress bar.

---
*Note: Execution will happen in batches of 2-3 phases for review.*
