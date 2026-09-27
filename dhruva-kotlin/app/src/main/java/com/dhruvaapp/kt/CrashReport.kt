package com.dhruvaapp.kt

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lets a tester send the reason for a crash without a laptop or adb: found
 * 2026-09-27 when a tester's vivo phone crashed on every launch after
 * install and all we had was a screen recording.
 *
 * - Java crashes: the stack trace is written to a file before the app dies.
 * - Native crashes (vendor drivers, MapLibre, TFLite): Android's own exit
 *   record (API 30+) plus this app's recent log lines, which include the
 *   "Fatal signal" line and the last thing the app was doing.
 * - Two crashed launches in a row start the next launch in safe mode
 *   (tracking not started), so the report can actually be shared.
 */
object CrashReport {
    private const val PREFS = "crash_report"
    private const val KEY_UNCLEAN_LAUNCHES = "unclean_launches"
    private const val KEY_LAST_SEEN_EXIT_MS = "last_seen_exit_ms"
    private const val JAVA_CRASH_FILE = "last_crash.txt"

    /** Launches that crashed before this many ms don't count as clean. */
    const val CLEAN_AFTER_MS = 15_000L

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                File(app.filesDir, JAVA_CRASH_FILE).writeText(
                    "${header(app)}\nThread: ${thread.name}\n\n${e.stackTraceToString()}",
                )
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** Call at the start of every launch; true = start in safe mode. */
    fun onLaunch(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val unclean = prefs.getInt(KEY_UNCLEAN_LAUNCHES, 0)
        prefs.edit().putInt(KEY_UNCLEAN_LAUNCHES, unclean + 1).commit() // commit: must survive a crash
        return unclean >= 2
    }

    /** The app has run long enough: this launch did not crash on start. */
    fun markCleanLaunch(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_UNCLEAN_LAUNCHES, 0).apply()
    }

    private fun lastUnseenCrash(context: Context): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val lastSeen = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_SEEN_EXIT_MS, 0L)
        return runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 5) }
            .getOrDefault(emptyList())
            .firstOrNull {
                it.timestamp > lastSeen && it.reason in setOf(
                    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                    ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                )
            }
    }

    /** A report of the last crash the tester has not acknowledged yet, or
     * null. Reading it changes nothing (the screen may be recreated right
     * after start); acknowledge() does. */
    fun pendingReport(context: Context): String? {
        val javaCrash = File(context.filesDir, JAVA_CRASH_FILE).takeIf { it.exists() }?.readText()
        val exitText = lastUnseenCrash(context)?.let { crash ->
            "Exit: ${reasonName(crash.reason)} at ${stamp(crash.timestamp)}\n${crash.description ?: ""}"
        }
        if (javaCrash == null && exitText == null) return null
        return buildString {
            appendLine(header(context))
            exitText?.let { appendLine(it) }
            javaCrash?.let { appendLine("\n--- Java crash ---"); appendLine(it) }
            appendLine("\n--- Recent app log ---")
            append(recentLog())
        }
    }

    /** The tester has seen (shared or dismissed) the report. */
    fun acknowledge(context: Context) {
        File(context.filesDir, JAVA_CRASH_FILE).delete()
        lastUnseenCrash(context)?.let { crash ->
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_SEEN_EXIT_MS, crash.timestamp).apply()
        }
    }

    private fun header(context: Context): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "DHRUVA $version crash report\n${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.joinToString()}"
    }

    /** This app's own log lines (apps may read their own), newest last. */
    private fun recentLog(): String = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "250", "*:I"))
        p.inputStream.bufferedReader().readText().takeLast(20_000)
    }.getOrDefault("(log unavailable)")

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "Java crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        else -> "reason $reason"
    }

    private fun stamp(ms: Long) = SimpleDateFormat("d MMM HH:mm:ss", Locale.US).format(Date(ms))
}
