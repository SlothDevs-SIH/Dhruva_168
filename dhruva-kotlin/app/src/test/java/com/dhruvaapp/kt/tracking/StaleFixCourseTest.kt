package com.dhruvaapp.kt.tracking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StaleFixCourseTest {

    @Test
    fun `fresh fix keeps speed and bearing`() {
        assertTrue(courseFieldsUsable(0))
        assertTrue(courseFieldsUsable(900))
        assertTrue(courseFieldsUsable(MAX_COURSE_FIX_AGE_MS))
    }

    @Test
    fun `cached fix from earlier drops speed and bearing`() {
        assertFalse(courseFieldsUsable(MAX_COURSE_FIX_AGE_MS + 1))
        assertFalse(courseFieldsUsable(45_000)) // a minute-old cached location
    }

    @Test
    fun `clock oddities are not trusted`() {
        assertFalse(courseFieldsUsable(-5))
    }
}
