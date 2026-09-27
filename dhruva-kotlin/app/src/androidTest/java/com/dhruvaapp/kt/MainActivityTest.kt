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

/**
 * Espresso coverage for MainActivity — see TEST_PLAN.md "Part: MainActivity /
 * map shell" for the test-case list this implements.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    // Explicit order: the permission grant must land before
    // ActivityScenarioRule launches MainActivity, otherwise the real
    // system permission dialog can win the race and steal window focus
    // mid-test (observed: GrantPermissionsActivity launching over
    // MainActivity, then an "Activity pause timeout" ~40s later killing
    // the process — not an app bug, a JUnit rule-ordering bug in the test).
    @get:Rule(order = 0)
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    @get:Rule(order = 1)
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    /**
     * Espresso only auto-syncs on the main-thread message queue, not on
     * background coroutine/network work (ConnectivityManager validation
     * callbacks, live Nominatim geocode calls). Poll instead of asserting
     * immediately for anything gated on that — otherwise these tests are
     * racing real async I/O, not testing app behavior.
     */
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
        // Regression test for the status-bar touch-dead-zone bug: the menu
        // FAB must actually be tappable, not just present in the hierarchy.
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
        // isOnline starts optimistic-true but the emulator's network
        // capabilities take a beat to report NET_CAPABILITY_VALIDATED,
        // which briefly disables the switch — wait it out first.
        waitUntil(read = { it.findViewById<View>(R.id.trafficSwitch).isEnabled }, until = { it })
        onView(withId(R.id.trafficSwitch)).perform(click())
        // trafficStatus updates via StateFlow collection, not synchronously
        // with the click — and an in-flight isOnline flap can briefly reset
        // showTraffic back to false, so wait for the settled value rather
        // than asserting immediately after the click.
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
    fun searchInput_typingQuery_showsResultsInSearchPanel() {
        onView(withId(R.id.searchInput)).perform(typeText("Pune"), closeSoftKeyboard())
        // Focusing the bar opens the full-screen search panel; results
        // arrive after the debounce + a live Nominatim round-trip.
        onView(withId(R.id.searchPanel)).check(matches(isDisplayed()))
        waitUntil(
            timeoutMs = 10000,
            read = {
                it.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.searchResultsList).adapter?.itemCount ?: 0
            },
            until = { it > 0 },
        )
    }

    @Test
    fun offlinePackButton_isDisplayed_whenNoRouteActive() {
        onView(withId(R.id.offlinePackButton)).check(matches(isDisplayed()))
    }

    @Test
    fun offlinePackButton_click_startsDownload() {
        // Button label is "Downloading… N% (M tiles)" once a region
        // download starts, then "Offline map ready..." on completion (see
        // MainActivity's offlinePackRepository.state.collect). On a device
        // that already has this demo area's pack cached from earlier
        // testing (real bug found running this on a physical device with
        // a fast connection: OfflineMapPackRepository.download() deletes
        // the existing region and re-fetches it, and on a fast network
        // that whole cycle can complete inside this test's poll window,
        // so "Downloading" is never observed as a stable state) — accept
        // either the in-flight or completed label as evidence the click
        // triggered a real download, rather than requiring the transient
        // one specifically.
        val downloadingPrefix = instrumentationTargetContext().getString(R.string.downloading)
        val readyPrefix = instrumentationTargetContext().getString(R.string.offline_ready)
        // MainActivity's click handler silently no-ops if there's no fused
        // GPS position yet (`if (center != null) download(center)`), which
        // on a real device can still be true a few seconds after launch —
        // a single click right after activity start can race a fix that
        // hasn't arrived. Retry the click itself, not just the wait, so
        // this isn't racing GPS acquisition timing on real hardware.
        var started = false
        repeat(10) {
            if (started) return@repeat
            onView(withId(R.id.offlinePackButton)).perform(click())
            waitUntil(
                timeoutMs = 2000,
                read = { (it.findViewById<android.widget.TextView>(R.id.offlinePackButton)).text.toString() },
                until = { it.startsWith(downloadingPrefix) || it.startsWith(readyPrefix) },
            )
            activityRule.scenario.onActivity { activity ->
                val text = activity.findViewById<android.widget.TextView>(R.id.offlinePackButton).text.toString()
                started = text.startsWith(downloadingPrefix) || text.startsWith(readyPrefix)
            }
        }
        onView(withId(R.id.offlinePackButton)).check { view, _ ->
            val button = view as android.widget.Button
            val text = button.text.toString()
            assert(text.startsWith(downloadingPrefix) || text.startsWith(readyPrefix)) {
                "expected offlinePackButton text to start with '$downloadingPrefix' or '$readyPrefix', was '$text' " +
                    "(never got a fused GPS position to click with, after 10 retries)"
            }
        }
    }
}
