package com.dhruvaapp.kt

import android.app.Application
import org.maplibre.android.MapLibre

class DhruvaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        // Must run before any MapView is created.
        MapLibre.getInstance(this)
    }
}
