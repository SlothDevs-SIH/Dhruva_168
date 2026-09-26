package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveUploadTest {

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
