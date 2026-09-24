package com.dhruvaapp.kt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dhruvaapp.kt.databinding.ActivityMainBinding
import com.dhruvaapp.kt.tracking.TrackingService
import kotlinx.coroutines.launch

/**
 * Day 2-3: minimal debug host for TrackingService — requests permissions,
 * starts + binds the foreground service, and renders its fused state as
 * plain text. This is what verifies the tick loop actually runs on real
 * sensors/GPS, before investing in the real MapLibre UI (Track B).
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var trackingService: TrackingService? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as TrackingService.LocalBinder
            trackingService = binder.getService()
            bound = true
            observeState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            trackingService = null
            bound = false
        }
    }

    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val fineOrCoarseGranted = results[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineOrCoarseGranted) {
            startAndBindTrackingService()
        } else {
            binding.statusText.text = "location permission denied"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        requestLocationPermissionsAndStart()
    }

    private fun requestLocationPermissionsAndStart() {
        val fineGranted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (fineGranted) {
            startAndBindTrackingService()
        } else {
            val permissions = mutableListOf(
                android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            requestPermissions.launch(permissions.toTypedArray())
        }
    }

    private fun startAndBindTrackingService() {
        val intent = Intent(this, TrackingService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun observeState() {
        lifecycleScope.launch {
            trackingService?.state?.collect { s ->
                val fused = s.fused
                binding.statusText.text = buildString {
                    appendLine("gpsStatus: ${s.gpsStatus}")
                    appendLine("hasGyroscope: ${s.hasGyroscope}")
                    appendLine("headingDeg: ${s.headingDeg?.let { "%.1f".format(it) }}")
                    appendLine("uncertaintyM: ${s.uncertaintyM?.let { "%.1f".format(it) }}")
                    appendLine("gnssAgeSec: ${s.gnssAgeSec?.let { "%.1f".format(it) }}")
                    appendLine("isInertialOnly: ${s.isInertialOnly}")
                    appendLine("modelStatus: ${s.modelStatus}")
                    appendLine("modelVelocityKmh: ${s.modelVelocityKmh?.let { "%.1f".format(it) }}")
                    appendLine("fusedLatLon: ${s.fusedLatLon?.let { "%.6f, %.6f".format(it.lat, it.lon) }}")
                    appendLine("fused(x,y,v,b): ${fused?.let { "%.1f, %.1f, %.1f, %.1f".format(it.x, it.y, it.v, it.b) }}")
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (bound) {
            unbindService(connection)
            bound = false
        }
    }
}
