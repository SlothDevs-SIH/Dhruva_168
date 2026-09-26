package com.dhruvaapp.kt.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import com.dhruvaapp.kt.R
import com.dhruvaapp.kt.navigation.LatLon
import com.dhruvaapp.kt.navigation.RouteStep
import com.dhruvaapp.kt.navigation.haversineM
import java.util.Locale

private const val TAG = "VoiceGuidance"

/**
 * Real-time navigation guidance model consumed by both the Google Maps-style
 * top banner and the bottom sheet instruction view.
 */
data class ManeuverGuidance(
    val step: RouteStep,
    val distanceM: Double,
    val instruction: String,
    val distanceText: String,
    val iconRes: Int,
)

/** Formats remaining distance to maneuver for display (e.g. "In 250 m" or "In 1.2 km"). */
internal fun formatManeuverDistance(distanceM: Double): String {
    return if (distanceM < 1000) {
        val rounded = (Math.round(distanceM / 10.0) * 10).toInt()
        "In $rounded m"
    } else {
        "In %.1f km".format(distanceM / 1000.0)
    }
}

/** Resolves appropriate turn arrow drawable for a maneuver step. */
internal fun maneuverIconForStep(step: RouteStep): Int {
    val mod = step.modifier?.lowercase().orEmpty()
    val type = step.type.lowercase()
    return when {
        mod.contains("sharp left") || (type == "turn" && mod == "left") || mod == "left" -> R.drawable.ic_turn_left
        mod.contains("slight left") -> R.drawable.ic_turn_left
        mod.contains("sharp right") || (type == "turn" && mod == "right") || mod == "right" -> R.drawable.ic_turn_right
        mod.contains("slight right") -> R.drawable.ic_turn_right
        mod.contains("uturn") || mod.contains("u-turn") -> R.drawable.ic_turn_u
        type == "arrive" -> R.drawable.ic_place
        else -> R.drawable.ic_straight
    }
}

/** Advance spoken cue spoken ahead of the turn (e.g. "In 250 meters, turn right onto FC Road."). */
internal fun advanceInstructionForStep(step: RouteStep, distanceM: Double): String {
    val roundedM = (Math.round(distanceM / 10.0) * 10).toInt()
    val distPhrase = if (roundedM >= 1000) {
        "%.1f kilometers".format(roundedM / 1000.0)
    } else {
        "$roundedM meters"
    }
    if (step.type == "arrive") {
        return "In $distPhrase, you will arrive at your destination."
    }
    val immediate = instructionForStep(step)
    val lowerImmediate = immediate.replaceFirstChar { it.lowercase(Locale.getDefault()) }
    return "In $distPhrase, $lowerImmediate"
}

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
 * Turn-by-turn voice guidance & real-time visual maneuver engine.
 * Deliberately driven by whatever position MainActivity's tick loop is already displaying —
 * TrackingService's fused (dead-reckoned) position, not a fresh raw GPS
 * read — which is the actual point: a normal nav app's voice guidance
 * goes silent or jumps when GPS drops in a tunnel because its position
 * does; DHRUVA's dead reckoning keeps producing a position every tick
 * regardless, so guidance keeps announcing turns right through the blackout.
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
    private val advanceAnnouncedStepIndices = mutableSetOf<Int>()
    private val imminentAnnouncedStepIndices = mutableSetOf<Int>()
    private var lastDistToStepM: Double = Double.MAX_VALUE

    /** Updates TextToSpeech language to match active user locale. */
    fun setLanguage(languageCode: String) {
        if (!ttsReady) return
        val locale = when (languageCode) {
            "hi" -> Locale("hi", "IN")
            "mr" -> Locale("mr", "IN")
            "ta" -> Locale("ta", "IN")
            "te" -> Locale("te", "IN")
            "kn" -> Locale("kn", "IN")
            "bn" -> Locale("bn", "IN")
            "gu" -> Locale("gu", "IN")
            "pa" -> Locale("pa", "IN")
            else -> Locale("en", "IN")
        }
        val result = tts.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.ENGLISH)
        }
    }

    /** Call when a route is selected — resets per-route announcement
     * state and speaks a start-of-route cue. */
    fun startRoute(routeSteps: List<RouteStep>, destinationName: String) {
        steps = routeSteps
        this.destinationName = destinationName
        arrivalAnnounced = false
        advanceAnnouncedStepIndices.clear()
        imminentAnnouncedStepIndices.clear()
        lastDistToStepM = Double.MAX_VALUE

        if (steps.isEmpty()) {
            nextStepIndex = 0
            speak("Navigation started. Follow the route towards $destinationName.")
        } else {
            // When departing, immediately prime the upcoming turn (step 1)
            if (steps.size > 1 && steps[0].type == "depart") {
                nextStepIndex = 1
                speak("Navigation started towards $destinationName. " + instructionForStep(steps[0]))
            } else {
                nextStepIndex = 0
                speak("Navigation started towards $destinationName.")
            }
        }
    }

    /** Call when the user exits route mode — stops further announcements
     * without touching TTS init state. */
    fun stopRoute() {
        steps = emptyList()
        nextStepIndex = 0
        destinationName = null
        advanceAnnouncedStepIndices.clear()
        imminentAnnouncedStepIndices.clear()
        lastDistToStepM = Double.MAX_VALUE
        if (ttsReady) tts.stop()
    }

    /** Call once per fused-position tick while a route is active. Speaks
     * advance and imminent maneuver announcements, and returns the current
     * ManeuverGuidance state for the UI banner. */
    fun onPositionUpdate(fusedLatLon: LatLon, distanceToDestinationM: Double? = null): ManeuverGuidance? {
        if (nextStepIndex < steps.size) {
            val step = steps[nextStepIndex]
            val distM = haversineM(fusedLatLon.lat, fusedLatLon.lon, step.location.lat, step.location.lon)

            // Step completion detection: within 25m, or passed the turn point
            if (distM <= 25.0 || (distM <= 45.0 && distM > lastDistToStepM && lastDistToStepM < 35.0)) {
                nextStepIndex++
                lastDistToStepM = Double.MAX_VALUE
                if (nextStepIndex < steps.size) {
                    val nextStep = steps[nextStepIndex]
                    val nextDist = haversineM(fusedLatLon.lat, fusedLatLon.lon, nextStep.location.lat, nextStep.location.lon)
                    return ManeuverGuidance(
                        step = nextStep,
                        distanceM = nextDist,
                        instruction = instructionForStep(nextStep),
                        distanceText = formatManeuverDistance(nextDist),
                        iconRes = maneuverIconForStep(nextStep),
                    )
                }
            } else {
                lastDistToStepM = distM

                // 1. Advance warning ahead of the turn (e.g. 80m - 300m)
                if (distM in 80.0..300.0 && !advanceAnnouncedStepIndices.contains(nextStepIndex)) {
                    advanceAnnouncedStepIndices.add(nextStepIndex)
                    speak(advanceInstructionForStep(step, distM))
                }

                // 2. Imminent turn warning (<= 50m)
                if (distM <= 50.0 && !imminentAnnouncedStepIndices.contains(nextStepIndex)) {
                    imminentAnnouncedStepIndices.add(nextStepIndex)
                    speak(instructionForStep(step))
                }

                return ManeuverGuidance(
                    step = step,
                    distanceM = distM,
                    instruction = instructionForStep(step),
                    distanceText = formatManeuverDistance(distM),
                    iconRes = maneuverIconForStep(step),
                )
            }
        }

        // Destination reached / arrival check
        if (!arrivalAnnounced && distanceToDestinationM != null && distanceToDestinationM <= 40.0) {
            arrivalAnnounced = true
            speak("You have arrived at your destination.")
        }

        if (distanceToDestinationM != null) {
            val isArrived = distanceToDestinationM <= 40.0
            return ManeuverGuidance(
                step = RouteStep("arrive", null, destinationName ?: "", fusedLatLon),
                distanceM = distanceToDestinationM,
                instruction = if (isArrived) "You have arrived at your destination." else "Follow route towards ${destinationName ?: "destination"}",
                distanceText = if (isArrived) "Arrived" else formatManeuverDistance(distanceToDestinationM),
                iconRes = if (isArrived) R.drawable.ic_place else R.drawable.ic_straight,
            )
        }

        return null
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }
}
