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
        // Activity.recreate() (a config-change-style recreate) is NOT a
        // valid stand-in here: Android's built-in view-state saving
        // restores MaterialButtonToggleGroup's checked id on its own,
        // independent of app state, which would mask the real gap this
        // test exists to catch. Close the scenario and launch a genuinely
        // fresh one instead, to simulate an actual cold restart where only
        // DataStore-backed ViewModel state survives.
        onView(withId(R.id.menuButton)).perform(click())
        onView(withId(R.id.themeLightButton)).perform(click())
        onView(withId(R.id.drawerLayout)).perform(DrawerActions.close())

        // DataStore write is async (viewModelScope.launch) -- give it a beat
        // to land before the cold restart re-reads it back.
        Thread.sleep(500)
        activityRule.scenario.close()
        val freshScenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            onView(withId(R.id.menuButton)).perform(click())
            onView(withId(R.id.themeLightButton)).check { view, _ ->
                val button = view as com.google.android.material.button.MaterialButton
                assert(button.isChecked) {
                    "expected themeLightButton to be checked on a fresh launch after the " +
                        "dark-mode preference was persisted as light — MainActivity's " +
                        "uiState collector never calls themeToggleGroup.check(), unlike " +
                        "mapModeToggleGroup which does sync from state"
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
