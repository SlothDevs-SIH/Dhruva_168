package com.dhruvaapp.kt.tracking

/** Idle grace period after the UI leaves the foreground with no active navigation,
 * recording, or Android Auto session. Long enough to survive brief dialogs
 * (Share, Voice Search, MediaProjection consent) without cold-starting GPS, short
 * enough to stop all background GPS/sensor/ML drain promptly. */
const val IDLE_BACKGROUND_STOP_DELAY_MS = 30_000L

/** Input state describing whether Dhruva currently needs background tracking alive. */
data class BackgroundTrackingContext(
    val uiVisible: Boolean,
    val hasActiveRoute: Boolean,
    val isRecording: Boolean,
    val carAppSessionActive: Boolean,
)

/**
 * Pure lifecycle policy deciding when [TrackingService] may stay alive vs stop
 * to prevent continuous background GPS/sensor/ML battery drain.
 */
object TrackingLifecyclePolicy {
    /** True when tracking has a real reason to keep running with the UI hidden. */
    fun hasActiveBackgroundNeed(ctx: BackgroundTrackingContext): Boolean =
        ctx.hasActiveRoute || ctx.isRecording || ctx.carAppSessionActive

    /** Whether the service should stop after the UI has been hidden for the idle grace window. */
    fun shouldStopWhenIdle(ctx: BackgroundTrackingContext): Boolean =
        !ctx.uiVisible && !hasActiveBackgroundNeed(ctx)

    /**
     * Whether swiping the app away from Recents (`onTaskRemoved`) should stop the service.
     * Always stops unless an active projected Android Auto session is still connected to a car.
     */
    fun shouldStopOnTaskRemoved(carAppSessionActive: Boolean): Boolean = !carAppSessionActive

    /**
     * Whether `MainActivity.onDestroy()` should stop the service.
     * Stops only when truly finishing (not configuration/theme recreation) and no
     * Android Auto session is active.
     */
    fun shouldStopOnActivityFinish(
        isFinishing: Boolean,
        isChangingConfigurations: Boolean,
        carAppSessionActive: Boolean,
    ): Boolean = isFinishing && !isChangingConfigurations && !carAppSessionActive
}
