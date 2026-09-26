package com.dhruvaapp.kt.voice

import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceGuidanceTest {

    private fun step(type: String, modifier: String? = null, name: String = "") =
        RouteStep(type = type, modifier = modifier, streetName = name, location = LatLon(0.0, 0.0))

    @Test
    fun `turn with modifier and street name`() {
        assertEquals("Turn left onto MG Road.", instructionForStep(step("turn", "left", "MG Road")))
    }

    @Test
    fun `turn with no street name still speaks the modifier`() {
        assertEquals("Turn right.", instructionForStep(step("turn", "right", "")))
    }

    @Test
    fun `slight and sharp modifiers get spoken out, not left as OSRM jargon`() {
        assertEquals("Turn slightly left onto Ring Road.", instructionForStep(step("turn", "slight left", "Ring Road")))
        assertEquals("Turn sharply right onto Ring Road.", instructionForStep(step("turn", "sharp right", "Ring Road")))
    }

    @Test
    fun `arrive always says the same thing regardless of street name`() {
        assertEquals("You have arrived at your destination.", instructionForStep(step("arrive", name = "Anything")))
    }

    @Test
    fun `depart with a street name`() {
        assertEquals("Head onto NH48.", instructionForStep(step("depart", name = "NH48")))
    }

    @Test
    fun `roundabout mentions the exit street when known`() {
        assertEquals(
            "Enter the roundabout, then head onto Outer Ring Road.",
            instructionForStep(step("roundabout", name = "Outer Ring Road")),
        )
    }

    @Test
    fun `unknown maneuver type falls back to a generic continue instruction`() {
        val text = instructionForStep(step("some-new-osrm-type", name = "Random Street"))
        assertTrue(text.contains("Random Street"))
    }

    @Test
    fun `blank street name is treated the same as no name, not spoken as empty`() {
        val text = instructionForStep(step("turn", "left", "   "))
        assertEquals("Turn left.", text)
    }

    @Test
    fun `advanceInstructionForStep formats advance warning with distance phrase`() {
        val s = step("turn", "right", "FC Road")
        assertEquals("In 250 meters, turn right onto FC Road.", advanceInstructionForStep(s, 248.0))
        assertEquals("In 1.2 kilometers, turn right onto FC Road.", advanceInstructionForStep(s, 1200.0))
    }

    @Test
    fun `advanceInstructionForStep handles arrival gracefully`() {
        val s = step("arrive")
        assertEquals("In 300 meters, you will arrive at your destination.", advanceInstructionForStep(s, 302.0))
    }

    @Test
    fun `formatManeuverDistance formats meters and kilometers accurately`() {
        assertEquals("In 250 m", formatManeuverDistance(252.0))
        assertEquals("In 50 m", formatManeuverDistance(48.0))
        assertEquals("In 1.5 km", formatManeuverDistance(1520.0))
    }

    @Test
    fun `maneuverIconForStep resolves correct direction arrows`() {
        assertEquals(com.dhruvaapp.kt.R.drawable.ic_turn_right, maneuverIconForStep(step("turn", "right")))
        assertEquals(com.dhruvaapp.kt.R.drawable.ic_turn_left, maneuverIconForStep(step("turn", "left")))
        assertEquals(com.dhruvaapp.kt.R.drawable.ic_turn_u, maneuverIconForStep(step("turn", "uturn")))
        assertEquals(com.dhruvaapp.kt.R.drawable.ic_place, maneuverIconForStep(step("arrive")))
        assertEquals(com.dhruvaapp.kt.R.drawable.ic_straight, maneuverIconForStep(step("continue", "straight")))
    }
}
