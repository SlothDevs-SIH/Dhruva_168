package com.dhruvaapp.kt.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class TomTomPoiParseTest {

    @Test
    fun `parses name, address and position and skips results without a poi name`() {
        val json = """
            {"results":[
              {"id":"A1","poi":{"name":"Joshi Hospital"},
               "address":{"freeformAddress":"Sinhagad Road, Pune 411041","municipality":"Pune"},
               "position":{"lat":18.4461,"lon":73.8049}},
              {"id":"A2","poi":{"name":""},"position":{"lat":1.0,"lon":2.0}},
              {"id":"A3","poi":{"name":"SBI ATM"},"address":{"municipality":"Pune"},
               "position":{"lat":18.45,"lon":73.81}}
            ]}
        """.trimIndent()
        val places = parseTomTomPois(json)
        assertEquals(listOf("Joshi Hospital", "SBI ATM"), places.map { it.name })
        assertEquals("Sinhagad Road, Pune 411041", places[0].address)
        assertEquals("Pune", places[1].address)
        assertEquals(18.4461, places[0].lat, 1e-9)
        assertEquals("tomtom-A1", places[0].id)
    }

    @Test
    fun `no results array is an empty list`() {
        assertEquals(emptyList<Destination>(), parseTomTomPois("{}"))
    }
}
