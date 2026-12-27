package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingLifecyclePolicyTest {

    @Test
    fun `idle hidden UI stops background tracking`() {
        val ctx = BackgroundTrackingContext(
            uiVisible = false,
            hasActiveRoute = false,
            isRecording = false,
            carAppSessionActive = false,
        )
        assertFalse(TrackingLifecyclePolicy.hasActiveBackgroundNeed(ctx))
        assertTrue(TrackingLifecyclePolicy.shouldStopWhenIdle(ctx))
    }

    @Test
    fun `visible UI never triggers idle stop`() {
        val ctx = BackgroundTrackingContext(
            uiVisible = true,
            hasActiveRoute = false,
            isRecording = false,
            carAppSessionActive = false,
        )
        assertFalse(TrackingLifecyclePolicy.shouldStopWhenIdle(ctx))
    }

    @Test
    fun `active route recording or Android Auto session keeps background tracking alive`() {
        assertFalse(
            TrackingLifecyclePolicy.shouldStopWhenIdle(
                BackgroundTrackingContext(uiVisible = false, hasActiveRoute = true, isRecording = false, carAppSessionActive = false),
            ),
        )
        assertFalse(
            TrackingLifecyclePolicy.shouldStopWhenIdle(
                BackgroundTrackingContext(uiVisible = false, hasActiveRoute = false, isRecording = true, carAppSessionActive = false),
            ),
        )
        assertFalse(
            TrackingLifecyclePolicy.shouldStopWhenIdle(
                BackgroundTrackingContext(uiVisible = false, hasActiveRoute = false, isRecording = false, carAppSessionActive = true),
            ),
        )
    }

    @Test
    fun `swiping app from recents stops service unless Android Auto session is active`() {
        assertTrue(TrackingLifecyclePolicy.shouldStopOnTaskRemoved(carAppSessionActive = false))
        assertFalse(TrackingLifecyclePolicy.shouldStopOnTaskRemoved(carAppSessionActive = true))
    }

    @Test
    fun `activity finish stops service unless changing configurations or Android Auto active`() {
        assertTrue(TrackingLifecyclePolicy.shouldStopOnActivityFinish(isFinishing = true, isChangingConfigurations = false, carAppSessionActive = false))
        assertFalse(TrackingLifecyclePolicy.shouldStopOnActivityFinish(isFinishing = false, isChangingConfigurations = false, carAppSessionActive = false))
        assertFalse(TrackingLifecyclePolicy.shouldStopOnActivityFinish(isFinishing = true, isChangingConfigurations = true, carAppSessionActive = false))
        assertFalse(TrackingLifecyclePolicy.shouldStopOnActivityFinish(isFinishing = true, isChangingConfigurations = false, carAppSessionActive = true))
    }
}
