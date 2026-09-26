# DHRUVA (Kotlin) — Test Plan

Per-part record: every time an app part is finished, this file gets a new
section with (a) the test cases that part needs and (b) the actual Espresso
test code implementing them. Espresso runs in-process against a real device
or emulator (real `MotionEvent`s through the real input pipeline — not
mocked), chosen over Appium for this project: see the discussion log — no
functional gap for a single-app map screen, much less infra overhead.

## Infra notes

- Test source root: `app/src/androidTest/java/com/dhruvaapp/kt/`
- Dependencies added in `app/build.gradle.kts`: `espresso-core`,
  `espresso-contrib` (needed for `DrawerActions`/`RecyclerViewActions`),
  `androidx.test:runner`, `androidx.test:rules`, `androidx.test.uiautomator`.
- Run all: `./gradlew :app:connectedDebugAndroidTest`
- Run one class: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.dhruvaapp.kt.MainActivityTest`
- Run one method: append `#methodName` to the class filter above.
- **Emulator choice**: use the `Pixel_7` AVD (API 34), not `Pixel_9a` /
  `Medium_Phone_API_36.1` (API 36.1). The API 36.1 image's "16KB page size"
  compatibility nag auto-launches Chrome on app start, stealing window focus
  mid-test (`RootViewWithoutFocusException`) — an OS/emulator-image quirk,
  not an app bug, but it makes that AVD unusable for unattended Espresso
  runs right now.
- **Emulator launch flags**: default `-gpu auto` + default memory caused a
  full `system_server` crash mid-run on this machine (cascading
  `DeadSystemException` across every process, confirmed via
  `adb logcat -d -b crash` — the crash predates any of our app's PIDs, so
  it's host resource exhaustion, not our app). Launch with:
  `emulator -avd Pixel_7 -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -memory 3072`
- **Rule ordering matters**: `GrantPermissionRule` must be `@get:Rule(order = 0)`
  and `ActivityScenarioRule` `@get:Rule(order = 1)`. Without explicit
  ordering, JUnit doesn't guarantee the permission grant lands before the
  activity launches — when it loses the race, the real system permission
  dialog (`GrantPermissionsActivity`) opens over the app mid-test, steals
  focus, and the backgrounded activity eventually gets killed
  (`NoActivityResumedException`, then "app died, no saved state").
- **Async-wait pattern**: Espresso only auto-syncs on the main-thread
  message queue, not on background coroutine/network work (connectivity
  validation callbacks, live Nominatim/OSRM calls, `StateFlow` collection
  that isn't on `Dispatchers.Main.immediate`). Tests that depend on those
  poll via the `waitUntil` helper in `MainActivityTest.kt` instead of
  asserting immediately.

---

## Part: MainActivity / map shell (drawer, theme, map mode, traffic, search, offline pack button)

Covers: status-bar-insets regression, drawer open + sidebar controls,
theme toggle, map-mode toggle, traffic switch (incl. online-gating),
search debounce + live geocode results, offline pack button state.

### Real bug found by writing this test (not by manual inspection)

`trafficSwitch` (the `MaterialSwitch` in `nav_drawer_content.xml`, live
traffic toggle) had `isClickable == false` at runtime despite being
`isEnabled == true` and visually rendered normally — so a real tap
(dispatched as an actual `MotionEvent`, same as a finger on glass) never
reached it; `performClick()` (the accessibility-service / TalkBack path)
worked fine, which is why this was invisible without touch-level testing.
Confirmed with a throwaway diagnostic test that logged `isClickable` over
a 10-second window: stayed `false` the whole time, on every run, until the
layout attribute was added. Root cause was almost certainly the switch's
declaration lacking explicit `android:clickable`/`android:focusable` —
`MaterialSwitch` 1.12.0 doesn't reliably self-set those the way a
`MaterialButton` does. Fixed in `nav_drawer_content.xml`:

```xml
<com.google.android.material.materialswitch.MaterialSwitch
    android:id="@+id/trafficSwitch"
    android:layout_width="wrap_content"
    android:layout_height="wrap_content"
    android:clickable="true"
    android:focusable="true"
    app:showText="false" />
```

This is the same class of bug as the status-bar touch-dead-zone found
earlier this session — a control that looks correct in the view hierarchy
and passes an `isDisplayed()` check, but is silently untappable by a real
user. Worth grepping the rest of the sidebar/bottom-sheet for other
interactive views missing explicit `clickable`/`focusable` before Day 6.

### Test cases

1. Menu FAB is displayed and is actually tappable (regression test for the
   status-bar touch-dead-zone bug fixed earlier this session).
2. Tapping the menu FAB opens the drawer and all three sidebar controls
   (theme toggle, map-mode toggle, traffic switch) are visible.
3. Tapping the dark-theme segment checks it (single-selection group).
4. Tapping the satellite map-mode segment checks it (single-selection
   group).
5. Tapping the traffic switch (once online-gating clears) flips
   `trafficStatus` text between "On"/"Off" in both directions — this is
   the test that caught the `isClickable=false` bug above.
6. Typing a destination into the search box shows the results card once
   the debounced live geocode call resolves.
7. The offline-pack button is visible when no route is active.
8. Tapping the offline-pack button transitions its label to start with
   "Downloading…" (full label includes live percentage/tile-count).

### Espresso test code

`app/src/androidTest/java/com/dhruvaapp/kt/MainActivityTest.kt`:

```kotlin
package com.dhruvaapp.kt

import android.Manifest
import android.view.View
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.DrawerActions
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.google.android.material.button.MaterialButton
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @get:Rule(order = 0)
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    @get:Rule(order = 1)
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    private fun instrumentationTargetContext() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun <T> waitUntil(timeoutMs: Long = 5000, intervalMs: Long = 150, read: (MainActivity) -> T, until: (T) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: T? = null
        while (System.currentTimeMillis() < deadline) {
            activityRule.scenario.onActivity { activity -> last = read(activity) }
            if (last?.let(until) == true) return
            Thread.sleep(intervalMs)
        }
    }

    @Test
    fun menuButton_isDisplayed_and_notObscuredByStatusBar() {
        onView(withId(R.id.menuButton)).check(matches(isDisplayed()))
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
    }

    @Test
    fun menuButton_opensDrawer_withSidebarControlsVisible() {
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.themeToggleGroup)).check(matches(isDisplayed()))
        onView(withId(R.id.mapModeToggleGroup)).check(matches(isDisplayed()))
        onView(withId(R.id.trafficSwitch)).check(matches(isDisplayed()))
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
    }

    @Test
    fun themeToggle_darkButton_click_checksItSelected() {
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.themeDarkButton)).perform(click())
        onView(withId(R.id.themeDarkButton)).check { view, _ ->
            val button = view as MaterialButton
            assert(button.isChecked) { "expected themeDarkButton to be checked after click" }
        }
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
    }

    @Test
    fun mapModeToggle_satelliteButton_click_checksItSelected() {
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.mapModeSatelliteButton)).perform(click())
        onView(withId(R.id.mapModeSatelliteButton)).check { view, _ ->
            val button = view as MaterialButton
            assert(button.isChecked) { "expected mapModeSatelliteButton to be checked after click" }
        }
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
    }

    @Test
    fun trafficSwitch_click_togglesTrafficStatusText() {
        onView(withId(R.id.menuButton)).perform(click())
        waitUntil(read = { it.findViewById<View>(R.id.trafficSwitch).isEnabled }, until = { it })
        onView(withId(R.id.trafficSwitch)).perform(click())
        val onText = instrumentationTargetContext().getString(R.string.on)
        val offText = instrumentationTargetContext().getString(R.string.off)
        waitUntil(
            read = { (it.findViewById<android.widget.TextView>(R.id.trafficStatus)).text.toString() },
            until = { it == onText },
        )
        onView(withId(R.id.trafficStatus)).check(matches(withText(R.string.on)))
        onView(withId(R.id.trafficSwitch)).perform(click())
        waitUntil(
            read = { (it.findViewById<android.widget.TextView>(R.id.trafficStatus)).text.toString() },
            until = { it == offText },
        )
        onView(withId(R.id.trafficStatus)).check(matches(withText(R.string.off)))
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
    }

    @Test
    fun searchInput_typingQuery_showsResultsCard() {
        onView(withId(R.id.searchInput)).perform(typeText("Pune"), closeSoftKeyboard())
        waitUntil(
            timeoutMs = 10000,
            read = { it.findViewById<View>(R.id.searchResultsCard).visibility },
            until = { it == View.VISIBLE },
        )
        onView(withId(R.id.searchResultsCard)).check(matches(isDisplayed()))
    }

    @Test
    fun offlinePackButton_isDisplayed_whenNoRouteActive() {
        onView(withId(R.id.offlinePackButton)).check(matches(isDisplayed()))
    }

    @Test
    fun offlinePackButton_click_startsDownload() {
        val downloadingPrefix = instrumentationTargetContext().getString(R.string.downloading)
        onView(withId(R.id.offlinePackButton)).perform(click())
        waitUntil(
            read = { (it.findViewById<android.widget.Button>(R.id.offlinePackButton)).text.toString() },
            until = { it.startsWith(downloadingPrefix) },
        )
        onView(withId(R.id.offlinePackButton)).check { view, _ ->
            val button = view as android.widget.Button
            assert(button.text.toString().startsWith(downloadingPrefix)) {
                "expected offlinePackButton text to start with '$downloadingPrefix', was '${button.text}'"
            }
        }
    }
}
```

**Status**: 8/8 passing, verified live against the Pixel_7 (API 34)
emulator (`./gradlew :app:connectedDebugAndroidTest`, run 2026-09-25).

---

## Part: Persistence (theme + language, DataStore-backed)

Covers `PrefsRepository` (Day 4-5 item, a deliberate improvement over the
RN app which has no local persistence at all) actually surviving a real
app restart, not just an in-memory `ViewModel` recreate.

### Real bug found by writing this test

`themeToggleGroup`'s checked button was never synced from `UiState` in
`MainActivity`'s `uiState.collect` block — unlike `mapModeToggleGroup`,
which has explicit sync code for exactly this reason (documented in its
own comment: "keep the toggle group's checked button in sync... not just
when the user taps it directly"). Practical effect: pick Light mode, force-
close and reopen the app — the applied theme *is* correctly light
(`AppCompatDelegate.setDefaultNightMode` reads state fine), but the
sidebar's segmented control shows neither button highlighted, since
nothing tells it "light is currently selected." A judge or user toggling
theme, closing the app, and reopening it during a demo would see a visibly
broken-looking control.

**Caught the trap while writing this test**: the first version used
`ActivityScenario.recreate()` (config-change-style) to simulate an app
restart, and it passed — Android's own view-state saving restores
`MaterialButtonToggleGroup`'s checked id independently of app state on a
`recreate()`, which silently masked the real gap. Rewrote to close the
scenario and launch a genuinely fresh `ActivityScenario` instead (no
saved-instance-state bundle carried over, only whatever `PrefsRepository`
persisted to disk) — that version failed as expected, confirming the bug.
Fixed in `MainActivity.kt`'s `uiState.collect` block, mirroring the
existing `mapModeToggleGroup` pattern:

```kotlin
val expectedThemeButtonId = if (state.isDarkMode) drawer.themeDarkButton.id else drawer.themeLightButton.id
if (drawer.themeToggleGroup.checkedButtonId != expectedThemeButtonId) {
    drawer.themeToggleGroup.check(expectedThemeButtonId)
}
```

The existing `addOnButtonCheckedListener`'s `if (wantsDark != viewModel.uiState.value.isDarkMode)`
guard prevents this programmatic `.check()` call from re-triggering
`toggleDarkMode()` and looping.

### Test cases

1. Selecting Light theme, then cold-restarting the app (not just
   recreating the activity), shows Light still selected in the sidebar.
2. Selecting a language (Hindi) updates `languageValue` to "HI"
   immediately, and a cold restart still shows "HI".

### Espresso test code

`app/src/androidTest/java/com/dhruvaapp/kt/PersistenceTest.kt`:

```kotlin
package com.dhruvaapp.kt

import android.Manifest
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.DrawerActions
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersistenceTest {

    @get:Rule(order = 0)
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    @get:Rule(order = 1)
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun themeToggle_lightSelection_survivesColdRestart() {
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.themeLightButton)).perform(click())
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())

        Thread.sleep(500)
        activityRule.scenario.close()
        val freshScenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            onView(withId(R.id.menuButton)).perform(click())
            onView(withId(R.id.themeLightButton)).check { view, _ ->
                val button = view as com.google.android.material.button.MaterialButton
                assert(button.isChecked) {
                    "expected themeLightButton to be checked on a fresh launch after the " +
                        "dark-mode preference was persisted as light"
                }
            }
            onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
        } finally {
            freshScenario.close()
        }
    }

    @Test
    fun languagePicker_hindiSelection_updatesLabelAndSurvivesColdRestart() {
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.languageRow)).perform(click())
        onView(withText("हिन्दी")).perform(click())
        onView(withId(R.id.languageValue)).check(matches(withText("HI")))
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())

        Thread.sleep(500)
        activityRule.scenario.close()
        val freshScenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            onView(withId(R.id.menuButton)).perform(click())
            onView(withId(R.id.languageValue)).check(matches(withText("HI")))
            onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())
        } finally {
            freshScenario.close()
        }
    }
}
```

**Status**: 2/2 passing (verified failing before the fix, passing after),
run against Pixel_7 (API 34), 2026-09-25.

---

---

## Part: fusion unit tests (orientation, stationary gate, speed model window)

Closes a coverage gap flagged by an audit comparing this rewrite against
the original RN app: RN has 13 Jest test files (~184 cases) including
dedicated unit tests for `orientation.ts`, `stationaryGate.ts`, and
`speedModel.ts`; the Kotlin port only had `FusionSelfTestKt.kt`'s 5
end-to-end scenarios and no per-module unit tests for these three at all.
Ported from the Jest sources line-for-line where the Kotlin API allows a
1:1 call shape.

### Test cases

**`OrientationFilterTest`** (14 cases, port of `orientation.test.ts`):
`computeAndroidCompassAzimuth` returns a finite azimuth in [0,360) for a
normal reading / wraps a negative raw azimuth into range / returns NaN for
near-parallel accel+mag (degenerate case); `OrientationFilter` constructs
with heading 0 / accepts a custom sample rate / `update()` with mag
returns finite Euler angles / without mag falls back to gyro integration /
rejects non-finite gyro, accel, and mag inputs (3 cases, each holding the
last good reading) / rejects a near-vertical reading and holds last good
heading / adapts smoothing alpha across small/medium/large heading jumps /
falls back to a 9.8 gravity assumption near zero accel magnitude /
`getHeadingRad()` converts the last good heading to radians.

**`SpeedModelGateTest`** (9 cases, port of `stationaryGate.test.ts`): too
few samples defaults to stationary (warm-up safety) / exactly
`STATIONARY_CHECK_SAMPLES` rows runs the real computation / a phone resting
at an angle in a hand is classified stationary (real field-test case) /
real driving vibration is NOT classified stationary / rotating in place
with no linear acceleration IS classified stationary (gyro deliberately
not a gate signal) / only the most recent `STATIONARY_CHECK_SAMPLES` rows
matter, ignoring older garbage / dynamic acceleration above threshold
flips to moving / accel std dev at/above the vibration threshold flips to
moving even with ~zero dynamic accel / missing gravity/gyro columns fall
back to default gravity (0,0,9.8).

**`SpeedModelTest`** (7 cases, port of the `SpeedModel` describe block in
`speedModel.test.ts`, **instrumented, not plain JUnit** — see note below):
`isReady()` false until the window fills to `SPEED_MODEL_WINDOW_SIZE`,
then true / `predictVelocityMs()` returns null before the window is full /
`pushSample()` drops non-finite samples rather than poisoning the window /
the rolling window slides once it exceeds window size (oldest dropped) /
`isLikelyStationary()` delegates to the stationary gate on current rows /
`predictVelocityMs()` returns exactly 0 while stationary / runs real
inference and returns a finite, non-negative speed when not stationary.

**Known gap, documented not silently dropped**: `speedModel.test.ts` also
covers "falls back to the last known-good velocity on a non-finite model
output" — untestable in Kotlin as written, because `SpeedModel.kt`
constructs its own `Interpreter` directly from the bundled asset (no
injectable model parameter the way the TS `SpeedModel` constructor takes
a fake one), so there's no seam to force a NaN output from a real trained
model. Would need refactoring `SpeedModel` to accept an injectable
prediction function to close — not done this session, flagged here instead.

`loadSpeedModel()`'s own describe block (async model loading) has no
Kotlin equivalent either — the Kotlin port loads the model synchronously
inside `SpeedModel`'s constructor via `createInterpreter()`, which is
already exercised by every `SpeedModelTest` case above (a real interpreter
is constructed on every `newSpeedModel()` call), so there's no separate
"does loading work" case to write.

### Test code

`app/src/test/java/com/dhruvaapp/kt/fusion/OrientationFilterTest.kt` and
`SpeedModelGateTest.kt` (plain JUnit4, pure Kotlin math — run via
`./gradlew :app:testDebugUnitTest`), and
`app/src/androidTest/java/com/dhruvaapp/kt/tracking/SpeedModelTest.kt`
(instrumented — `SpeedModel` needs a real `Context` and asset manager to
load `speed_model.tflite`, plus a real TFLite `Interpreter`, neither of
which exist in a plain JVM unit test; run via
`./gradlew :app:connectedDebugAndroidTest`). Full source in those files —
not reproduced here since they're straightforward ports; see each file's
header comment for the porting notes.

**Status**: 14/14, 9/9, and 7/7 passing respectively (verified
2026-09-25). Combined with the pre-existing `FusionSelfTestKt` (5/5) and
`RoutingTest` (6/6), the Kotlin JUnit/instrumented fusion+routing test
count is now 41, versus RN's ~184 Jest cases across a broader surface
(routing/i18n/network/UI-hook tests RN has that Kotlin covers differently,
via Espresso, or not yet at all — see the still-open gaps below).

---

## Part: position marker — heading arrow + pulse ring (parity with DhruvaMarker.tsx)

Closes the other gap the audit flagged: RN's `DhruvaMarker.tsx` renders a
looping pulse ring (`Animated.loop`, 2s cycle, scale 1→2.5 / opacity
0.6→0.1→0) plus a heading-rotated directional arrow; the Kotlin position
marker was a static, non-rotating blue `CircleLayer` with neither.

### What changed

`MainActivity.kt`'s `setUpPositionLayer()`: added a `POSITION_PULSE_LAYER_ID`
`CircleLayer` (rendered under the existing solid dot) whose radius/opacity
are driven by a `ValueAnimator` (`startPulsingPositionRing()`, 2000ms,
`INFINITE` repeat) reproducing the same scale/opacity keyframes as the RN
`Animated.timing` sequence; and a `POSITION_ARROW_LAYER_ID` `SymbolLayer`
using a new `ic_direction_arrow.xml` vector drawable, `iconRotationAlignment`
set to `MAP` and `iconRotate` bound to a `heading` GeoJSON feature property
(`Expression.get("heading")`) that `renderMapPosition()` now sets from
`DhruvaFusionState.headingDeg` on every fused-position update. Using
`icon-rotation-alignment: map` is simpler than the RN source's manual
`headingDeg - mapBearing` subtraction — MapLibre keeps the icon
compass-oriented as the camera rotates automatically.

### Verification

No Espresso test written for this (MapLibre layer rendering isn't
Espresso-inspectable — there's no `View` per marker to assert against, and
the RN source itself has no test for `DhruvaMarker` either, animation
components generally aren't unit/UI-tested in either codebase). Verified
instead by installing the debug APK, force-stopping and relaunching fresh
(so the permission + location wiring re-runs cleanly), issuing a mock GPS
fix (`adb emu geo fix 73.8567 18.5204`), and screenshotting the running
app: the blue dot, cyan pulse glow, and white heading arrow (pointing
toward `headingDeg: 358.0`, matching the debug overlay) all render
correctly with no crash. Screenshots were working artifacts, not saved.

**Status**: builds clean, verified live on-emulator with a real mock GPS
fix, 2026-09-25. No automated regression test exists for this part — flag
if it visually regresses, since nothing will catch it automatically.

---

## Part: driver-UI parity (theme, driver card, road-snapping, recenter, diagnostics)

Closes the visual/UX parity gap an audit flagged: the Kotlin app only
carried the sidebar's dark styling over from RN, not `App.tsx`'s actual
"Google Maps-style driver UI" (top status bar, `DriverTopCard`
speed/status/heading chip, toggleable diagnostics panel, recenter
button) or its color palette everywhere else. Also closes two dead-code
gaps found the same way: `snapToRoute`/`snapToNearestRoad` already
existed in `Routing.kt` but were never called from `MainActivity`, and
the manual-GPS-bootstrap UI (`TrackingService` already had the 15s
timeout + `setManualOrigin()`, just no map-tap listener or prompt card).

No new Espresso tests were written for this part — most of it (driver
card colors, theme toggle visuals, recenter button, road-snapping
display) has no clean Espresso assertion surface (colors/drawables
aren't queryable the way text is, and road-snapping only visibly
differs with a real or mocked GPS track in motion). Verified instead by
live testing on a physical device (Nothing Phone, Android 16) —
screenshots not saved, but the process caught 3 real bugs no emulator
run had surfaced:

1. **Invisible hamburger button** — `applyStatusBarInsets()` was still
   applying its own `topMargin` directly to `menuButton` from when it
   was a standalone FAB; now nested inside `topBarContainer`'s header
   row (which already gets the correct inset), the double margin pushed
   it below its own 44dp row, off-screen. Fixed by removing the
   redundant per-view inset.
2. **Diagnostics toggle showed literal `"@string/info"`** — Android
   doesn't resolve `@string/` refs embedded inline within other text in
   a layout attribute (`android:text="⚙ @string/info"`). Fixed by
   setting the label programmatically instead.
3. **Light-mode toggle changed nothing visually** — the sidebar's
   Light/Dark switch updated its own checked state and
   `AppCompatDelegate`'s night mode (which nothing read), but the whole
   header/driver card stayed dark regardless. Fixed with
   `applyThemeColors()`, a programmatic light/dark branch for every
   custom-styled view, since these aren't standard Material widgets
   that'd pick up day/night resource qualifiers automatically.

**Status**: builds clean, all 3 bugs above fixed and re-verified live on
the physical device, 2026-09-26. Full regression pass (51 tests at the
time) green on the same device afterward.

---

## Part: fusion/routing test-coverage expansion (JUnit)

Closes most of a coverage gap an audit found versus RN's Jest suite —
added 40 bounded (pure math, zero Android/network dependency) JUnit
tests:

- **`UnscentedFusionFilterTest`** (23 cases) — per-method UKF coverage,
  port of `unscentedKalmanFilter.test.ts`. Previously the UKF only had
  `FusionSelfTestKt`'s 5 scenario-level self-tests; this adds
  input-validation guards, the non-finite-state rollback, the
  model-velocity bias-state calibration scenarios (6-9), and more.
- **`RoutingTest` +8 cases** — `snapToRoute`/`snapToNearestRoad`
  windowed-hint-search and `maxSnapDistance` rejection cases. The
  display-only road-snapping wired into `MainActivity`'s
  `computeDisplayLatLon()` (see the driver-UI part above) had no
  dedicated test coverage until now — only `routeHeadingNear` did.
- **`TrackingGeoHelpersTest`** (9 cases) — `localXYToLatLon`,
  `haversineDistanceM`, `calculateBearing`, `angleDiffDeg`. The only
  part of `useDhruvaFusion.test.tsx`'s 37 cases portable without RN's
  full `jest.mock()` harness (`react-native-sensors`,
  `@react-native-community/geolocation`, `react-native-nitro-modules`).

**Explicitly not attempted**: the other ~28 cases in
`useDhruvaFusion.test.tsx` test the tick loop's behavior against mocked
sensor/GPS streams via `renderHook()`. `TrackingService.kt` has no
equivalent seam — it constructs `FusedLocationProviderClient`/
`SensorManager`/`SpeedModel` directly rather than through injectable
interfaces, so there's no way to substitute fakes without a real
architectural refactor (extract `LocationRepository`/
`SensorRepository`/`SpeedModel` interfaces, inject them). Not attempted:
`TrackingService` is the single most safety-critical, already
field-validated code path in the app — refactoring it for testability
under deadline pressure risks the thing it's supposed to protect more
than the missing coverage costs. Same reasoning as the NHC/bias-state/
map-matching deferrals in `DHRUVA_MASTER_KOTLIN.md`. Network-mocked routing
tests (`searchDestinations`/`fetchRoute`/`fetchNearbyPlaces` — would
need MockWebServer) are also still open.

**Status**: 74 JUnit + 17 instrumented = 91 tests, all green, verified
on the physical device, 2026-09-26.

---

## Known gap: route flow (search → select → route sheet) not yet covered

`onDestinationSelected()` requires `trackingService.state.value.fusedLatLon`
to be non-null (a real fused GPS position from the UKF pipeline) before it
will fetch a route — it silently no-ops otherwise, with no error shown to
the user. Testing this via Espresso needs a mocked/injected location fix
reaching `FusedLocationProviderClient` (`adb emu geo fix` alone isn't
enough — confirmed it doesn't push a new fix without an app already
registered as the current location listener at the time it's issued;
proper mocking needs the app set as the system's test-provider via
`adb shell appops set com.dhruvaapp.kt android:mock_location allow` plus
`LocationManager.setTestProviderLocation`). Not chased further this
session to avoid a deep infra detour — tracked here instead of silently
skipped. Manual on-device test remains the fallback per the original
migration plan's checklist until this is wired up.
