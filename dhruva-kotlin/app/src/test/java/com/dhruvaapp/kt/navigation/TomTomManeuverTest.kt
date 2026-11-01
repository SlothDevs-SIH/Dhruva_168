package com.dhruvaapp.kt.navigation

import com.dhruvaapp.kt.voice.instructionForStep
import org.junit.Assert.assertEquals
import org.junit.Test

class TomTomManeuverTest {

    private fun spoken(maneuver: String, street: String = ""): String {
        val (type, modifier) = tomTomManeuverToStepType(maneuver)
        return instructionForStep(RouteStep(type, modifier, street, LatLon(0.0, 0.0)))
    }

    @Test
    fun `turns are spoken as turns, not continue`() {
        assertEquals("Turn left onto MG Road.", spoken("TURN_LEFT", "MG Road"))
        assertEquals("Turn right onto MG Road.", spoken("TURN_RIGHT", "MG Road"))
        assertEquals("Turn sharply left.", spoken("SHARP_LEFT"))
        assertEquals("Turn slightly right onto Ring Road.", spoken("BEAR_RIGHT", "Ring Road"))
    }

    @Test
    fun `depart, arrive, roundabout, uturn and keep`() {
        assertEquals("Head onto Kasba Peth.", spoken("DEPART", "Kasba Peth"))
        assertEquals("You have arrived at your destination.", spoken("ARRIVE_LEFT"))
        assertEquals("Enter the roundabout.", spoken("ROUNDABOUT_RIGHT"))
        assertEquals("Turn around, making a U-turn.", spoken("MAKE_UTURN"))
        assertEquals("Keep slightly left at the fork onto NH48.", spoken("KEEP_LEFT", "NH48"))
    }

    @Test
    fun `straight and unknown codes continue`() {
        assertEquals("Continue onto FC Road.", spoken("STRAIGHT", "FC Road"))
        assertEquals("Continue straight.", spoken("SOME_NEW_CODE"))
    }
}
