package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveUploadTest {

    @get:org.junit.Rule
    val tmp = org.junit.rules.TemporaryFolder()

    @Test
    fun `catch-up sends finished recordings that never reached the team Drive`() {
        val dir = tmp.newFolder("drives")
        val now = System.currentTimeMillis()
        fun file(name: String, ageMs: Long) = java.io.File(dir, name).apply { writeText("data"); setLastModified(now - ageMs) }
        val old = file("shreyas_1.csv", 3_600_000)
        val video = file("shreyas_1.mp4", 3_600_000)
        val sent = file("katraj.csv", 3_600_000)
        val recording = file("live_now.csv", 5_000) // still being written
        file("notes.txt", 3_600_000)
        val uploaded = mapOf(sent.absolutePath to sent.length())
        val pending = DriveUpload.pendingRecordings(dir.listFiles()!!.toList(), { uploaded[it] }, now)
        assertEquals(setOf(old, video), pending.toSet())
        assertEquals(false, pending.contains(recording))
    }

    @Test
    fun `resume offset follows Drive's Range header`() {
        assertEquals(0L, nextUploadOffset(null))
        assertEquals(1235L, nextUploadOffset("bytes=0-1234"))
        assertEquals(8L * 1024 * 1024, nextUploadOffset("bytes=0-${8L * 1024 * 1024 - 1}"))
    }

    @Test
    fun `chunks are whole multiples of 256 KiB`() {
        assertEquals(0, UPLOAD_CHUNK_BYTES % (256 * 1024))
    }

    @Test
    fun `video keeps the screen's aspect at 720 short side, even sizes`() {
        assertEquals(720 to 1594, videoSizeFor(1080, 2392))
        assertEquals(1594 to 720, videoSizeFor(2392, 1080)) // landscape
        val (w, h) = videoSizeFor(1081, 2401)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }
}
