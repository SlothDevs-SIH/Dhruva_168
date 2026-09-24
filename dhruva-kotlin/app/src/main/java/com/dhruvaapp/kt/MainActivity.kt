package com.dhruvaapp.kt

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.dhruvaapp.kt.databinding.ActivityMainBinding

/**
 * Day 1: just proves the project builds/installs/launches side-by-side
 * with the RN app. Real map/marker/sidebar/bottom-sheet wiring against
 * MainViewModel + FakeLocationRepository lands here starting Day 1 PM per
 * the migration plan's Track B.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
    }
}
