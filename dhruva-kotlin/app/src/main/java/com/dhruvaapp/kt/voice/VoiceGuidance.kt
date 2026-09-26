package com.dhruvaapp.kt.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteStep
import com.dhruvaapp.kt.navigation.haversineM
import java.util.Locale

private const val TAG = "VoiceGuidance"

/** Distance from a maneuver's point at which it gets spoken. Generous on
 * purpose: OSRM's `steps=true` maneuver locations are exact map-matched
 * points, but DHRUVA's own fused position can be several metres off
 * (typical GPS-live confidence radius, worse mid-blackout) — too tight a
 * radius risks the position stepping over it between ticks and never
 * triggering at all. */
private const val ANNOUNCE_DISTANCE_M = 60.0

/** Pure maneuver-to-spoken-text mapping — factored out of VoiceGuidance
 * so it's directly unit-testable without an Android TextToSpeech/Context
 * (see VoiceGuidanceTest.kt), matching the pattern used for the rest of
 * this codebase's fusion/navigation math. */
internal fun instructionForStep(step: RouteStep): String {
    val name = step.streetName.takeIf { it.isNotBlank() }
    val modifierPhrase = when (step.modifier) {
        "slight left" -> "slightly left"
        "slight right" -> "slightly right"
        "sharp left" -> "sharply left"
        "sharp right" -> "sharply right"
        "uturn" -> "around, making a U-turn"
        "left", "right", "straight" -> step.modifier
        else -> null
    }
    return when (step.type) {
        "depart" -> if (name != null) "Head onto $name." else "Head towards your destination."
        "arrive" -> "You have arrived at your destination."
        "roundabout", "rotary" -> if (name != null) "Enter the roundabout, then head onto $name." else "Enter the roundabout."
        "merge" -> if (name != null) "Merge onto $name." else "Merge."
        "fork" -> "Keep ${modifierPhrase ?: "straight"} at the fork" + (name?.let { " onto $it." } ?: ".")
        "end of road" -> "Turn ${modifierPhrase ?: ""}" + (name?.let { " onto $it." } ?: ".")
        "continue", "new name" -> if (name != null) "Continue onto $name." else "Continue straight."
        "turn" -> "Turn ${modifierPhrase ?: ""}" + (name?.let { " onto $it." } ?: ".")
        else -> if (name != null) "Continue towards $name." else "Continue on route."
    }
}

/**
 * Turn-by-turn voice guidance — the "uninterrupted tunnel/underpass
 * voice guidance" USP from finalppt.pptx (DHRUVA_MASTER_KOTLIN.md's
 * §"Where the project stands" flagged this as unbuilt and realistically
 * buildable before a demo; this is that build). Deliberately driven by
 * whatever position MainActivity's tick loop is already displaying —
 * TrackingService's fused (dead-reckoned) position, not a fresh raw GPS
 * read — which is the actual point: a normal nav app's voice guidance
 * goes silent or jumps when GPS drops in a tunnel because its position
 * does; DHRUVA's dead reckoning keeps producing a position every tick
 * regardless, so guidance keeps announcing turns right through the
 * blackout. No extra fusion code needed for this — it's a direct
 * consequence of the existing pipeline, not a new claim to defend.
 *
 * Not thread-safe; owned by MainActivity's lifecycle, same as the other
 * per-route tracking state (HmmMapMatcher, lastRouteSegmentHint).
 */
class VoiceGuidance(context: Context) {
    private var ttsReady = false
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts.language = Locale.getDefault()
        } else {
            Log.w(TAG, "TextToSpeech init failed, status=$status — voice guidance silently disabled")
        }
    }

    private var steps: List<RouteStep> = emptyList()
    private var nextStepIndex = 0
    private var destinationName: String? = null
    private var arrivalAnnounced = false

    /** Call when a route is selected — resets per-route announcement
     * state and speaks a start-of-route cue. `destination` is used only
     * for the fallback (no-steps) arrival announcement. */
    fun startRoute(routeSteps: List<RouteStep>, destinationName: String) {
        steps = routeSteps
        nextStepIndex = 0
        this.destinationName = destinationName
        arrivalAnnounced = false
        if (steps.isEmpty()) {
            // OSRM was unreachable and routing.ts's fallback interpolated
            // route kicked in — no maneuver data exists to announce, but
            // saying nothing at all would look broken, not degraded.
            speak("Navigation started. Follow the route towards $destinationName.")
        } else {
            speak("Navigation started towards $destinationName.")
        }
    }

    /** Call when the user exits route mode — stops further announcements
     * without touching TTS init state (the engine stays warm for the next
     * route). */
    fun stopRoute() {
        steps = emptyList()
        nextStepIndex = 0
        destinationName = null
    }

    /** Call once per fused-position tick while a route is active. Speaks
     * the next unspoken maneuver once the (fused, not raw-GPS) position
     * comes within ANNOUNCE_DISTANCE_M of it. Steps are announced strictly
     * in order — always checks only the single next pending step, never
     * scans ahead — so a brief HMM/snap wobble can't skip or reorder
     * announcements. */
    fun onPositionUpdate(fusedLatLon: LatLon, distanceToDestinationM: Double? = null) {
        if (nextStepIndex < steps.size) {
            val step = steps[nextStepIndex]
            val distM = haversineM(fusedLatLon.lat, fusedLatLon.lon, step.location.lat, step.location.lon)
            if (distM <= ANNOUNCE_DISTANCE_M) {
                speak(instructionForStep(step))
                nextStepIndex++
            }
            return
        }
        // Fallback route (no steps parsed) — announce arrival purely by
        // closing distance to the destination, once.
        if (!arrivalAnnounced && steps.isEmpty() && distanceToDestinationM != null && distanceToDestinationM <= ANNOUNCE_DISTANCE_M) {
            arrivalAnnounced = true
            speak("You have arrived at your destination.")
        }
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, null)
    }
}
