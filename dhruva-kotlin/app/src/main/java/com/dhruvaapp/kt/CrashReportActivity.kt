package com.dhruvaapp.kt

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Safe-mode screen after repeated crashes: no map, no tracking — just the
 * crash report and a Share button, so a tester can WhatsApp it to the team.
 */
class CrashReportActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = intent.getStringExtra(EXTRA_REPORT) ?: "No crash details were recorded."
        val pad = (16 * resources.displayMetrics.density).toInt()

        val title = TextView(this).apply {
            text = getString(R.string.crash_title)
            textSize = 20f
            setPadding(0, 0, 0, pad / 2)
        }
        val info = TextView(this).apply {
            text = getString(R.string.crash_info)
            setPadding(0, 0, 0, pad)
        }
        val share = Button(this).apply {
            text = getString(R.string.crash_share)
            setOnClickListener {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "DHRUVA crash report")
                    putExtra(Intent.EXTRA_TEXT, report.take(60_000))
                }
                startActivity(Intent.createChooser(send, getString(R.string.crash_share)))
            }
        }
        val retry = Button(this).apply {
            text = getString(R.string.crash_retry)
            setOnClickListener {
                CrashReport.markCleanLaunch(this@CrashReportActivity)
                CrashReport.acknowledge(this@CrashReportActivity)
                startActivity(Intent(this@CrashReportActivity, MainActivity::class.java))
                finish()
            }
        }
        val body = TextView(this).apply {
            text = report
            textSize = 11f
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(title)
            addView(info)
            addView(share)
            addView(retry)
            addView(body)
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    companion object {
        const val EXTRA_REPORT = "report"
    }
}
