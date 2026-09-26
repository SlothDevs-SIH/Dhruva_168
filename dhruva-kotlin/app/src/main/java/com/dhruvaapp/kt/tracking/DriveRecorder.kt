package com.dhruvaapp.kt.tracking

import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One CSV per drive; every row has every column so pandas reads it as-is.
 * type: tick (10 Hz, raw sensors + app output), gps (every real fix, logged
 * even while the app is told to ignore it) or blackout (one summary row per
 * simulated GPS blackout). */
internal val DRIVE_CSV_COLUMNS = listOf(
    "t_ms", "type",
    "ax", "ay", "az", "gx", "gy", "gz", "mx", "my", "mz", "grx", "gry", "grz",
    "rv_heading", "app_heading", "app_speed_kmh", "ukf_v", "ukf_b", "app_lat", "app_lon",
    "gnss_age_s", "inertial", "blackout",
    "gps_lat", "gps_lon", "gps_acc", "gps_speed", "gps_bearing", "gps_course_usable",
    "bo_duration_s", "bo_true_path_m", "bo_error_m", "bo_drift_pct",
)

/** Drift of one blackout: position error at the end over the distance
 * actually travelled (the <10% target's definition). Null when the car
 * barely moved, where a percentage is meaningless. */
internal fun blackoutDriftPct(errorM: Double, truePathM: Double): Double? =
    if (truePathM < 50.0) null else 100.0 * errorM / truePathM

class DriveRecorder(dir: File) {
    val file: File
    private val writer: BufferedWriter
    private var rowsSinceFlush = 0

    init {
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        file = File(dir, "drive_$stamp.csv")
        writer = file.bufferedWriter()
        writer.write(DRIVE_CSV_COLUMNS.joinToString(","))
        writer.newLine()
    }

    /** values: column name -> value; missing columns are left empty. */
    @Synchronized
    fun row(values: Map<String, Any?>) {
        writer.write(
            DRIVE_CSV_COLUMNS.joinToString(",") { col ->
                when (val v = values[col]) {
                    null -> ""
                    is Double -> if (v.isFinite()) v.toString() else ""
                    is Boolean -> if (v) "1" else "0"
                    else -> v.toString()
                }
            },
        )
        writer.newLine()
        // ~1 s of ticks: a crash or kill loses at most that much.
        if (++rowsSinceFlush >= 10) {
            writer.flush()
            rowsSinceFlush = 0
        }
    }

    @Synchronized
    fun close() {
        runCatching { writer.flush(); writer.close() }
    }
}
