package com.dhruvaapp.kt.data

import com.dhruvaapp.kt.navigation.Destination
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentSearchesTest {

    private fun dest(name: String, lat: Double = 18.5, lon: Double = 73.8) = Destination("id-$name", name, "addr $name", lat, lon)

    @Test
    fun `newest first and re-picking moves to top without duplicating`() {
        var list = emptyList<Destination>()
        list = withRecent(list, dest("A"))
        list = withRecent(list, dest("B"))
        list = withRecent(list, dest("A"))
        assertEquals(listOf("A", "B"), list.map { it.name })
    }

    @Test
    fun `capped at MAX_RECENTS`() {
        var list = emptyList<Destination>()
        (1..15).forEach { list = withRecent(list, dest("P$it", lat = it.toDouble())) }
        assertEquals(MAX_RECENTS, list.size)
        assertEquals("P15", list.first().name)
    }

    @Test
    fun `encode decode round trip and corrupt input is empty`() {
        val items = listOf(dest("Shaniwar Wada"), dest("COEP", 18.53, 73.85))
        assertEquals(items, decodeRecents(encodeRecents(items)))
        assertEquals(emptyList<Destination>(), decodeRecents("not json"))
        assertEquals(emptyList<Destination>(), decodeRecents(null))
    }
}
