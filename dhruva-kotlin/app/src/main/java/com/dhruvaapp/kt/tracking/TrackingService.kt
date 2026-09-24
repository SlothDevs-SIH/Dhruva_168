package com.dhruvaapp.kt.tracking

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Day 1 skeleton only. Real implementation lands Day 2-3 per the migration
 * plan: foreground Service owning UnscentedKalmanFilter + OrientationFilter
 * + SpeedModel, running the 10Hz tick loop, exposing fused state via
 * StateFlow<FusionState>. This is "real advantage #1" from the RN-vs-Kotlin
 * decision (background-tracking robustness) — implementing it as a Service
 * rather than Activity-scoped listeners is the whole point, not incidental.
 */
class TrackingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
