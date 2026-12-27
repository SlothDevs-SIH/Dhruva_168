package com.dhruvaapp.kt.tracking

import android.content.Context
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
    "gnss_age_s", "inertial", "blackout", "display_rot",
    "gps_lat", "gps_lon", "gps_acc", "gps_speed", "gps_bearing", "gps_course_usable",
    "bo_duration_s", "bo_true_path_m", "bo_error_m", "bo_drift_pct",
    // appended (older CSVs stop before this): raw speed-model output
    "model_kmh",
    // heading diagnostics (the 180 deg arrow reports)
    "compass_err_deg", "mag_acc", "has_gps_course", "heading_trusted",
    // GPS+ML outage speed: this phone's learned model offset
    "model_offset_kmh",
    // Android Auto vehicle-speed & navigation mode diagnostics
    "nav_mode", "aa_conn", "aa_session", "car_speed_perm", "car_speed_avail",
    "raw_car_speed_kmh", "gnss_speed_kmh", "phone_est_speed_kmh",
    "vel_source", "car_speed_age_ms", "heading_unc_deg", "ukf_pos_unc_m", "fallback_reason",
)

/** Drift of one blackout: position error at the end over the distance
 * actually travelled (the <10% target's definition). Null when the car
 * barely moved, where a percentage is meaningless. */
internal fun blackoutDriftPct(errorM: Double, truePathM: Double): Double? =
    if (truePathM < 50.0) null else 100.0 * errorM / truePathM

/** Android/data/<app>/files/drives: readable over USB (adb pull). */
fun recordingsDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "drives")

/** Default recording name, e.g. drive_20260927_1432. */
fun defaultRecordingName(now: Date = Date()): String =
    "drive_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(now)

/** A user-typed recording name made safe as a file name (and Drive name):
 * letters, digits, '-', '_' only; blank -> the default. */
fun sanitizeRecordingName(input: String?, fallback: String = defaultRecordingName()): String {
    val cleaned = (input ?: "").trim()
        .replace(Regex("[^A-Za-z0-9_-]+"), "_")
        .trim('_')
        .take(60)
    return cleaned.ifEmpty { fallback }
}

/** `<base>.<ext>`, or `<base>_2.<ext>`... if a recording already has it. */
fun uniqueRecordingBase(dir: File, base: String): String {
    fun taken(b: String) = File(dir, "$b.csv").exists() || File(dir, "$b.mp4").exists()
    if (!taken(base)) return base
    var n = 2
    while (taken("${base}_$n")) n++
    return "${base}_$n"
}

class DriveRecorder(dir: File, baseName: String) {
    val file: File
    private val writer: BufferedWriter
    private var rowsSinceFlush = 0

    init {
        dir.mkdirs()
        file = File(dir, "$baseName.csv")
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
