package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveRecorderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `drift is error over true path`() {
        assertEquals(10.0, blackoutDriftPct(50.0, 500.0)!!, 1e-9)
    }

    @Test
    fun `no drift percentage when the car barely moved`() {
        assertNull(blackoutDriftPct(5.0, 20.0))
    }

    @Test
    fun `typed names become safe file names`() {
        assertEquals("Baner_road_test_1", sanitizeRecordingName("  Baner road / test #1 "))
        assertEquals("fallback", sanitizeRecordingName("   ", "fallback"))
        assertEquals("fallback", sanitizeRecordingName("???", "fallback"))
        assertEquals(60, sanitizeRecordingName("a".repeat(100)).length)
    }

    @Test
    fun `an existing recording name gets a suffix`() {
        val dir = tmp.newFolder("d")
        assertEquals("run", uniqueRecordingBase(dir, "run"))
        java.io.File(dir, "run.csv").writeText("x")
        assertEquals("run_2", uniqueRecordingBase(dir, "run"))
        java.io.File(dir, "run_2.mp4").writeText("x")
        assertEquals("run_3", uniqueRecordingBase(dir, "run"))
    }

    @Test
    fun `every row has every column`() {
        val rec = DriveRecorder(tmp.newFolder("drives"), "test")
        rec.row(mapOf("t_ms" to 1L, "type" to "gps", "gps_lat" to 18.520430512, "blackout" to true))
        rec.row(mapOf("t_ms" to 2L, "type" to "tick", "ax" to Double.NaN))
        rec.close()
        val lines = rec.file.readLines()
        assertEquals(DRIVE_CSV_COLUMNS.joinToString(","), lines[0])
        lines.drop(1).forEach { assertEquals(DRIVE_CSV_COLUMNS.size, it.split(",").size) }
        val gps = lines[1].split(",")
        assertEquals("18.520430512", gps[DRIVE_CSV_COLUMNS.indexOf("gps_lat")])
        assertEquals("1", gps[DRIVE_CSV_COLUMNS.indexOf("blackout")])
        assertEquals("", lines[2].split(",")[DRIVE_CSV_COLUMNS.indexOf("ax")])
    }
}
